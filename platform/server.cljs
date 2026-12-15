;; The server: keeps the log of shared facts, runs the components' server sources and observers,
;; sends new facts to every page, and accepts the facts pages share.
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

(defn- secrets []
  (let [file (read-edn "secrets.edn")]
    {:linear (or (.-linear_api_key js/process.env) (get-in file [:linear :api-key]))
     :todoist (or (.-todoist_api_key js/process.env) (get-in file [:todoist :api-key]))}))

;; The log of shared facts: one JSON fact per line, only ever appended to

(def log-file
  (path/join (or (.-XDG_STATE_HOME js/process.env) (path/join (os/homedir) ".local" "state"))
             "project-graph" "facts.jsonl"))

(defn- read-log []
  (if (fs/existsSync log-file)
    (vec (keep #(when (seq %) (js/JSON.parse %)) (.split (fs/readFileSync log-file "utf8") "\n")))
    []))

;; The running system

(def pages (js/Set.))

(defn- send! [res facts]
  (.write res (str "data: " (js/JSON.stringify (vec facts)) "\n\n")))

(defn- recorder
  "A function that records facts: the shared ones that change something go to the log file and to
  every page."
  [sys]
  (fs/mkdirSync (path/dirname log-file) #js {:recursive true})
  (fn [facts from]
    (let [at (js/Date.now)
          fresh (vec (filter #(system/shared? sys (:a %))
                             (d/transact! (:db sys) (map #(assoc % :at at :from from) facts))))]
      (when (seq fresh)
        (fs/appendFileSync log-file (str (.join (.map fresh #(js/JSON.stringify %)) "\n") "\n"))
        (doseq [res pages] (send! res fresh))))))

(defn- run-source!
  "Polls a source now, every so often, and whenever the rule it watches changes. Each fact is
  stamped with its scope, so what the scope last held can be read back from the log."
  [ctx {:keys [name every poll watch]} seen-before]
  (let [seen (atom seen-before)
        record! (:record! ctx)
        tick ^:async (fn []
               (try
                 (let [{:keys [scope facts]} (js-await (poll ctx))
                       {facts* :facts now :seen} (system/diff-scope (get @seen scope) facts)]
                   (swap! seen assoc scope now)
                   (record! (conj (mapv #(assoc % :scope scope) facts*) {:e name :a "source/error" :v nil}) name))
                 (catch :default e
                   (record! [{:e name :a "source/error" :v (.-message e)}] name))))]
    (js/setInterval tick (* 1000 (or every 60)))
    (if watch (d/observe! (:db ctx) watch (fn [_] (tick))) (tick))))

;; HTTP

(defn- shell
  "The page: the components' CSS, the slots views go in, and the script that starts it."
  [cfg sys token]
  (str "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>" (:title cfg) "</title>"
       "<style>" (apply str (map :css (:components sys))) "</style>"
       "<script type=\"importmap\">{\"imports\":{\"squint-cljs/core.js\":\"/squint/core.js\","
       "\"squint-cljs/src/squint/edn.js\":\"/squint/edn.js\"}}</script></head><body>"
       "<header id=\"slot-header\"></header><main id=\"slot-main\"></main><div id=\"slot-overlay\"></div>"
       "<script type=\"module\">import {start} from \"/build/platform/page.mjs\";"
       "start(" (js/JSON.stringify {:token token :components (:components cfg)}) ")</script>"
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

(defn- handler [cfg sys token record!]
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

        :else (do (.writeHead res 404) (.end res "Not found"))))))

(defn ^:async main []
  (let [cfg (js-await (load-config))
        components (js-await (js/Promise.all (map #(js/import (path/join build (str % ".mjs"))) (:components cfg))))
        sys (system/combine (map :component components))
        log (read-log)
        _ (d/transact! (:db sys) log)
        record! (recorder sys)
        token (str (js/crypto.randomUUID))
        ctx (system/context sys record! {:config cfg :secrets (secrets)})
        seen (system/seen-by-scope log)]
    (doseq [c (:components sys) s (get-in c [:server :sources])] (run-source! ctx s seen))
    (system/start-observers! sys :server ctx)
    (.listen (http/createServer (handler cfg sys token record!)) (:port cfg) "127.0.0.1"
             #(println (str "Project graph at http://127.0.0.1:" (:port cfg) "/")))))

(main)
