;; Codex as an agent (see agents.cljs): its sessions, read from the session files under
;; $CODEX_HOME/sessions (~/.codex by default), and how to start and resume them.
(ns codex
  (:require ["./agents.mjs" :as agents]))

(defn- first-line [s] (first (.split (.trim (or s "")) "\n")))

(defn scan
  "What a session file's lines say about its session. Its first line describes it; the first
  thing you typed stands in for a title until it has a name."
  [lines names]
  (let [rows (keep #(try (js/JSON.parse %) (catch :default _ nil)) lines)
        meta (:payload (first (filter #(= "session_meta" (:type %)) rows)))
        typed (some #(when (and (= "event_msg" (:type %)) (= "user_message" (get-in % [:payload :type])))
                       (get-in % [:payload :message]))
                    rows)
        id (:id meta)]
    (when (and id (:cwd meta))
      (agents/session-facts id {:agent "codex" :branch (get-in meta [:git :branch]) :cwd (:cwd meta)
                                :start (or (:timestamp meta) (:timestamp (first rows)))
                                :end (:timestamp (last rows))
                                :title (or (get names id) (let [l (first-line typed)] (if (> (count l) 80) (str (subs l 0 79) "…") l)))
                                :mentions (str (get names id) " " typed)}))))

(defn session-names
  "Each session's latest name, from session_index.jsonl's lines."
  [lines]
  (reduce (fn [m line]
            (let [{:keys [id thread_name]} (try (js/JSON.parse line) (catch :default _ nil))]
              (if (and id (seq thread_name)) (assoc m id (.trim thread_name)) m)))
          {} lines))

(defn- codex-home [home] (or (.-CODEX_HOME js/process.env) (str home "/.codex")))

(def ^:private scanned (atom {}))

(defn- ^:async sessions [days]
  (let [fs (js-await (js/import "node:fs"))
        path (js-await (js/import "node:path"))
        zlib (js-await (js/import "node:zlib"))
        os (js-await (js/import "node:os"))
        home (codex-home (.homedir os))
        index (.join path home "session_index.jsonl")
        names (session-names (when (.existsSync fs index) (.split (.readFileSync fs index "utf8") "\n")))
        ;; Codex compresses session files it considers cold.
        text (fn [file] (let [bytes (.readFileSync fs file)]
                          (.toString (if (.endsWith file ".zst") (.zstdDecompressSync zlib bytes) bytes) "utf8")))]
    (js-await (agents/scan-files scanned (.join path home "sessions")
                                 #(and (.startsWith (.basename path %) "rollout-") (or (.endsWith % ".jsonl") (.endsWith % ".jsonl.zst")))
                                 #(when-let [t (try (text %) (catch :default _ nil))] (scan (.split t "\n") names))
                                 days))))

(def agent
  {:id "codex"
   :skills-cli-id "codex"
   :skill-dirs (fn [home] [(str home "/.agents/skills") (str (codex-home home) "/skills")])
   :skill-prompt (fn [skill text] (str "$" skill " " text))
   :start (fn [{:keys [prompt context]}]
            {:argv (cond-> ["codex"]
                     ;; -c reads a TOML value, and a JSON string is a TOML basic string.
                     context (into ["-c" (str "developer_instructions=" (js/JSON.stringify context))])
                     prompt (conj prompt))})
   :resume (fn [id] {:argv ["codex" "resume" id]})
   ;; The links `codex app` and the CLI's own thread links use.
   :app {:resume (fn [id] {:url (str "codex://threads/" id)})
         ;; The prompt is left in the composer, unsent.
         :start (fn [{:keys [dir prompt]}]
                  {:url (str "codex://threads/new?path=" (js/encodeURIComponent dir)
                             (when prompt (str "&prompt=" (js/encodeURIComponent prompt))))
                   :prompted true})}})

(def component
  {:name "codex"
   :title "Codex"
   :agent agent
   :enabled-by "codex"
   :css (agents/mark-css "codex" "var(--ink)" "M3 4.5 6.5 8 3 11.5M8.5 11.5H13")
   :settings [{:key "codex" :type :toggle :label "Show Codex sessions" :default true}]
   :server
   {:sources
    [{:name "codex-sessions" :every 15
      :poll ^:async (fn [ctx] {:scope "codex-sessions" :facts (js-await (sessions ((:setting ctx) "session-days")))})}]}})
