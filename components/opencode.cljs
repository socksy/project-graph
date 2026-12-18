;; opencode as an agent (see agents.cljs): its sessions, read from the SQLite database in
;; $XDG_DATA_HOME/opencode (~/.local/share/opencode by default), and how to start and resume them,
;; in a terminal or in its desktop app.
(ns opencode
  (:require ["./agents.mjs" :as agents]))

(defn session-facts
  "A session row's facts. opencode keeps no git branch, so its title says what it is about."
  [{:keys [id title directory time_created time_updated]}]
  (agents/session-facts id {:agent "opencode" :cwd directory :title title :mentions title
                            :start (.toISOString (js/Date. time_created)) :end (.toISOString (js/Date. time_updated))}))

(defn- home-dir [env-var fallback]
  (or (aget js/process.env env-var) (str (.-HOME js/process.env) fallback)))

(defn- ^:async sessions [days]
  (let [fs (js-await (js/import "node:fs"))
        {:keys [DatabaseSync]} (js-await (js/import "node:sqlite"))
        file (str (home-dir "XDG_DATA_HOME" "/.local/share") "/opencode/opencode.db")]
    (if-not (.existsSync fs file)
      []
      (let [db (DatabaseSync. file #js {:readOnly true})]
        (try
          ;; Newer versions renamed the table.
          (let [table (if (.get (.prepare db "select 1 from sqlite_master where name = 'session_v2'")) "session_v2" "session")
                rows (.all (.prepare db (str "select id, title, directory, time_created, time_updated from " table
                                             " where parent_id is null and time_updated > ?"))
                           (- (js/Date.now) (* days 86400000)))]
            (vec (mapcat session-facts rows)))
          (finally (.close db)))))))

(defn- url [path params]
  (str "opencode://" path "?" (.toString (js/URLSearchParams. (into {} (filter (fn [[_ v]] (some? v)) params))))))

(def agent
  {:id "opencode"
   :skills-cli-id "opencode"
   :skill-dirs (fn [home] [(str (home-dir "XDG_CONFIG_HOME" "/.config") "/opencode/skills")
                           (str home "/.agents/skills") (str home "/.claude/skills")])
   :skill-prompt (fn [skill text] (str "@" skill " " text))
   ;; It takes a new session's id up front, so a session started here is linked to its ticket at once.
   ;; It has no way to add to the system prompt from the command line, so context is sent as the prompt.
   :start (fn [{:keys [prompt context]}]
            (let [id (str "ses_" (.replaceAll (str (js/crypto.randomUUID)) "-" ""))]
              {:session id
               :argv (cond-> ["opencode" "--session" id]
                       (or prompt context) (into ["--prompt" (or prompt context)]))}))
   :resume (fn [id] {:argv ["opencode" "--session" id]})
   :app {:resume (fn [id] {:url (str "opencode://session/" (js/encodeURIComponent id))})
         ;; The app asks before opening the folder, and puts the prompt in the box without sending it.
         :start (fn [{:keys [dir prompt]}] {:url (url "new-session" {"directory" dir "prompt" prompt}) :prompted true})}})

(def component
  {:name "opencode"
   :title "opencode"
   :agent agent
   :enabled-by "opencode"
   :css (agents/mark-css "opencode" "var(--ink)" "M6 2.5H3.5v11H6M10 2.5h2.5v11H10")
   :settings [{:key "opencode" :type :toggle :label "Show opencode sessions" :default true}]
   :server
   {:sources
    [{:name "opencode-sessions" :every 15
      :poll ^:async (fn [ctx] {:scope "opencode-sessions" :facts (js-await (sessions ((:setting ctx) "session-days")))})}]}})
