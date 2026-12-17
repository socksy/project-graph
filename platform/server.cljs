;; The server: keeps the log of shared facts, runs the components' server sources and observers,
;; sends new facts to every page, and accepts the facts and secrets pages share.
(ns server
  (:require ["node:http" :as http]
            ["node:fs" :as fs]
            ["node:path" :as path]
            ["node:os" :as os]
            ["node:url" :as url]
            ["squint-cljs/src/squint/edn.js" :as edn]
            ["./datalog.mjs" :as d]
            ["./system.mjs" :as system]
            ["./default_config.mjs" :refer [config]]))

(def here (path/dirname (url/fileURLToPath (.-url js/import.meta))))
(def build (path/dirname here))

;; Config and secrets, from the working directory

(defn- read-edn [file]
  (when (fs/existsSync file) (edn/read_string (fs/readFileSync file "utf8"))))

(defn- ^:async load-config []
  (let [mine (path/join build "mine" "config.mjs")]
    (merge config (when (fs/existsSync mine) (:config (js-await (js/import mine)))))))

;; Secrets: API keys from an environment variable, else saved from the app's settings, else
;; secrets.edn. The ones saved from the app are kept apart from the facts, readable only by you.

(def state-dir
  (path/join (or (.-XDG_STATE_HOME js/process.env) (path/join (os/homedir) ".local" "state")) "project-graph"))

(def secrets-file (path/join state-dir "secrets.json"))

(defn- read-app-secrets []
  (if (fs/existsSync secrets-file) (js/JSON.parse (fs/readFileSync secrets-file "utf8")) {}))

(defn- write-app-secrets! [m]
  (let [owner-only (js/parseInt "600" 8)]
    (fs/mkdirSync state-dir #js {:recursive true})
    (fs/writeFileSync secrets-file (js/JSON.stringify m) #js {:mode owner-only})
    (fs/chmodSync secrets-file owner-only)))

(defn secret-of
  "A secret's :value and :from, where it was set: env, app or file, the first of them that has it."
  [{:keys [key env file]} {:keys [env-vars app file-secrets]}]
  (some (fn [[v from]] (when (seq v) {:value v :from from}))
        [[(when env (aget env-vars env)) "env"] [(get app key) "app"] [(when file (get-in file-secrets file)) "file"]]))

(defn- secret-settings [components]
  (filter #(= :secret (:type %)) (mapcat :settings components)))

;; The log of shared facts: one JSON fact per line, only ever appended to

(def log-file (path/join state-dir "facts.jsonl"))

(defn- read-log []
  (if (fs/existsSync log-file)
    (vec (keep #(when (seq %) (js/JSON.parse %)) (.split (fs/readFileSync log-file "utf8") "\n")))
    []))

;; The running system

(def pages (js/Set.))

(defn- send! [res facts]
  (.write res (str "data: " (js/JSON.stringify (vec facts)) "\n\n")))

(defn- ea-key [e a] (js/JSON.stringify [e a]))

(defn- note-writers!
  "Keeps who wrote each current value in written, a Map, from facts as they are recorded."
  [written facts]
  (doseq [{:keys [e a v from]} facts]
    (if (some? v) (.set written (ea-key e a) from) (.delete written (ea-key e a)))))

(defn- recorder
  "A function that records facts: the shared ones that change something go to the log file and to
  every page. written keeps who wrote each current value."
  [sys written]
  (fs/mkdirSync (path/dirname log-file) #js {:recursive true})
  (fn [facts from]
    (let [at (js/Date.now)
          fresh (vec (filter #(system/shared? sys (:a %))
                             (d/transact! (:db sys) (map #(assoc % :at at :from from) facts))))]
      (note-writers! written fresh)
      (when (seq fresh)
        (fs/appendFileSync log-file (str (.join (.map fresh #(js/JSON.stringify %)) "\n") "\n"))
        (doseq [res pages] (send! res fresh))))))

(defn- run-source!
  "Polls a source now, every so often, whenever the rule it watches changes, and whenever a setting
  changes, as the source may read it. Each fact is stamped with its scope, so what the scope last
  held can be read back from the log. While its component is turned off, it is not polled and what
  it saw is taken away."
  [ctx component {:keys [name every poll watch]} seen-before]
  (let [seen (atom (or seen-before {}))
        record! (:record! ctx)
        timer (atom nil)
        on? #((:on? ctx) (:name component))
        record-scope! (fn [scope facts]
                        (let [{facts* :facts now :seen} (system/diff-scope (get @seen scope) facts)
                              own (system/own-retractions name (:written-by ctx) facts*)]
                          (swap! seen assoc scope now)
                          (record! (conj (mapv #(assoc % :scope scope) own) {:e name :a "source/error" :v nil}) name)))
        tick ^:async (fn tick []
               (js/clearTimeout @timer)
               (reset! timer (js/setTimeout tick (* 1000 (if (fn? every) (every ctx) (or every 60)))))
               (if-not (on?)
                 (do (doseq [scope (keys @seen)] (record-scope! scope []))
                     (record! [{:e name :a "source/error" :v nil}] name))
                 (try
                   (let [{:keys [scope facts]} (js-await (poll ctx))]
                     (record-scope! scope facts))
                   (catch :default e
                     (record! [{:e name :a "source/error" :v (.-message e)}] name)))))]
    ;; observe! calls at once, and the first poll is below.
    (let [started (atom false)]
      (d/observe! (:db ctx) "setting-fact" (fn [_] (when @started (tick))))
      (reset! started true))
    (if watch (d/observe! (:db ctx) watch (fn [_] (tick))) (tick))))

;; HTTP

(defn- shell
  "The page: the components' CSS, the slots views go in, and the script that starts it."
  [cfg sys token]
  (str "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>" (:title cfg) "</title>"
       "<style>" (apply str (map :css (:components sys))) "</style>"
       "<script type=\"importmap\">{\"imports\":{\"squint-cljs/core.js\":\"/squint/core.js\","
       "\"squint-cljs/src/squint/edn.js\":\"/squint/edn.js\"}}</script></head><body>"
       "<header id=\"slot-header\" data-tauri-drag-region=\"deep\"></header><nav id=\"slot-controls\"></nav><main id=\"slot-main\"></main><div id=\"slot-overlay\"></div>"
       "<script type=\"module\">import {start} from \"/build/platform/page.mjs\";"
       "start(" (js/JSON.stringify {:token token :config cfg}) ")</script>"
       "</body></html>"))

(def types {".mjs" "text/javascript" ".js" "text/javascript" ".css" "text/css"})

(defn- static [res file]
  (if (and file (fs/existsSync file))
    (do (.writeHead res 200 #js {"Content-Type" (get types (path/extname file) "application/octet-stream")})
        (.end res (fs/readFileSync file)))
    (do (.writeHead res 404) (.end res "Not found"))))

(defn- inside [dir rel]
  (let [file (path/resolve dir (str "." rel))]
    (when (.startsWith file (str dir path/sep)) file)))

(defn- same-origin? [req port]
  (let [origin (aget (.-headers req) "origin")]
    (contains? #{(str "http://127.0.0.1:" port) (str "http://localhost:" port)} origin)))

(defn- ^:async body-of [req]
  (let [chunks #js []]
    (js-await (js/Promise. (fn [ok] (.on req "data" #(.push chunks %)) (.on req "end" ok))))
    (.toString (js/Buffer.concat chunks))))

(defn- handler [cfg sys token record! save-secret!]
  ^:async (fn [req res]
    (let [{:keys [pathname]} (js/URL. (.-url req) "http://x")
          method (.-method req)]
      (cond
        (= pathname "/")
        (do (.writeHead res 200 #js {"Content-Type" "text/html; charset=utf-8"}) (.end res (shell cfg sys token)))

        (= pathname "/favicon.ico") (do (.writeHead res 204) (.end res))
        (.startsWith pathname "/build/") (static res (inside build (subs pathname 6)))
        (.startsWith pathname "/squint/") (static res (inside (path/join (.-SQUINT_DIR js/process.env) "src" "squint")
                                                              (subs pathname 7)))
        (and (= pathname "/facts") (= method "GET"))
        (do (.writeHead res 200 #js {"Content-Type" "text/event-stream" "Cache-Control" "no-cache"})
            ;; Which server this is, so a page can tell a restart from a dropped connection.
            (.write res (str "event: server\ndata: " token "\n\n"))
            (send! res (filter #(system/shared? sys (:a %)) (d/all-facts (:db sys))))
            (.add pages res)
            (.on req "close" #(.delete pages res)))

        (and (= pathname "/facts") (= method "POST"))
        (let [{facts :facts t :token} (js/JSON.parse (js-await (body-of req)))]
          (if (and (same-origin? req (:port cfg)) (= t token))
            (do (record! (filter #(system/shared? sys (:a %)) facts) "page")
                (.writeHead res 204) (.end res))
            (do (.writeHead res 403) (.end res "Forbidden"))))

        (and (= pathname "/secret") (= method "POST"))
        (let [{:keys [key value] t :token} (js/JSON.parse (js-await (body-of req)))]
          (if (and (same-origin? req (:port cfg)) (= t token) (save-secret! key value))
            (do (.writeHead res 204) (.end res))
            (do (.writeHead res 403) (.end res "Forbidden"))))

        :else (do (.writeHead res 404) (.end res "Not found"))))))

(defn- ^:async open-in-browser! [url]
  (let [{:keys [execFile]} (js-await (js/import "node:child_process"))]
    (execFile (if (= "darwin" js/process.platform) "open" "xdg-open") #js [url] (fn [_]))))

(defn ^:async main []
  (let [cfg (js-await (load-config))
        components (js-await (js/Promise.all (map #(js/import (path/join build (str % ".mjs"))) (:components cfg))))
        sys (system/combine (map :component components))
        log (read-log)
        _ (d/transact! (:db sys) log)
        written (doto (js/Map.) (note-writers! log))
        record! (recorder sys written)
        token (str (js/crypto.randomUUID))
        secrets (into {} (map (fn [s] [(:key s) s]) (secret-settings (:components sys))))
        file-secrets (read-edn "secrets.edn")
        app-secrets (atom (read-app-secrets))
        sources #(do {:env-vars js/process.env :app @app-secrets :file-secrets file-secrets})
        secret (fn [k] (:value (secret-of (get secrets k) (sources))))
        ;; Pages see where each secret was set, never its value.
        record-sources! #(record! (for [[k s] secrets] {:e "settings" :a (system/setting-attribute k) :v (:from (secret-of s (sources)))})
                                  "secrets")
        save-secret! (fn [k v]
                       (when (contains? secrets k)
                         (swap! app-secrets (fn [m] (if (seq v) (assoc m k v) (dissoc m k))))
                         (write-app-secrets! @app-secrets)
                         (record-sources!)
                         (record! [{:e "settings" :a (system/setting-attribute "secrets-changed") :v (js/Date.now)}] "secrets")
                         true))
        ctx (system/context sys record! {:config cfg :secret secret :written-by (fn [e a] (.get written (ea-key e a)))})
        seen (system/seen-by-source log)]
    (record-sources!)
    (doseq [c (:components sys) s (get-in c [:server :sources])]
      (run-source! ctx c s (get seen (:name s))))
    (system/start-observers! sys :server ctx)
    (.listen (http/createServer (handler cfg sys token record! save-secret!)) (:port cfg) "127.0.0.1"
             (fn []
               (let [url (str "http://127.0.0.1:" (:port cfg) "/")]
                 (println (str "Project graph at " url))
                 (when (.includes (.slice js/process.argv 2) "--open") (open-in-browser! url)))))))

(main)
