;; Claude Code as an agent (see agents.cljs): its sessions, read from the transcripts in
;; ~/.claude/projects, and how to start and resume them.
(ns claude
  (:require ["./agents.mjs" :as agents]))

(defn- grab [re line] (second (re-find re line)))

(defn- scan
  "What a transcript says about its session. The branch it spent most lines on is its branch."
  [id text]
  (let [acc (reduce (fn [acc line]
                      (let [b (when (.includes line "\"gitBranch\":\"") (grab #"\"gitBranch\":\"([^\"]+)\"" line))
                            t (grab #"\"timestamp\":\"([^\"]+)\"" line)]
                        (cond-> acc
                          b (update-in [:branches b] (fnil inc 0))
                          (and t (nil? (:start acc))) (assoc :start t)
                          t (assoc :end t)
                          (.startsWith line "{\"type\":\"ai-title\"") (assoc :title (:aiTitle (js/JSON.parse line)))
                          (.startsWith line "{\"type\":\"custom-title\"") (assoc :name (:customTitle (js/JSON.parse line)))
                          (and (nil? (:cwd acc)) (.includes line "\"cwd\":\"")) (assoc :cwd (grab #"\"cwd\":\"([^\"]+)\"" line)))))
                    {:branches {}}
                    (.split text "\n"))
        branch (some->> (:branches acc) seq (apply max-key second) first)]
    (when (:cwd acc)
      (agents/session-facts id {:agent "claude" :branch branch :start (:start acc) :end (:end acc)
                                :title (or (:title acc) (:name acc)) :cwd (:cwd acc)
                                :mentions (str (:title acc) " " (:name acc))}))))

(def ^:private scanned (atom {}))

(defn- ^:async earlier-launches
  "Sessions the earlier version of the app started, from its launch log, as requests."
  []
  (let [fs (js-await (js/import "node:fs"))
        edn (js-await (js/import "squint-cljs/src/squint/edn.js"))
        file (str (.-HOME js/process.env) "/.local/state/project-graph/launches.edn")]
    (if-not (.existsSync fs file) []
            (vec (mapcat (fn [line]
                           (let [{:keys [session-id key verb]} (.read_string edn line)
                                 r (str "request:" session-id)]
                             [{:e r :a "request/verb" :v verb} {:e r :a "request/ticket" :v key}
                              {:e r :a "request/session" :v session-id} {:e r :a "request/outcome" :v "launched"}]))
                         (filter seq (.split (.readFileSync fs file "utf8") "\n")))))))

(defn- ^:async sessions [days]
  (let [fs (js-await (js/import "node:fs"))
        path (js-await (js/import "node:path"))
        os (js-await (js/import "node:os"))]
    (js-await (agents/scan-files scanned (.join path (.homedir os) ".claude" "projects")
                                 ;; A subagent's transcript is part of its session, not a session of its own.
                                 #(and (.endsWith % ".jsonl") (not (.includes % "/subagents/")))
                                 ;; A transcript we cannot read, such as one a sudo session left owned by root, is skipped.
                                 #(when-let [text (try (.readFileSync fs % "utf8") (catch :default _ nil))]
                                    (scan (.basename path % ".jsonl") text))
                                 days))))

(defn- in-terminal
  "--desktop refuses to run with its output redirected, so script(1) gives it a terminal. script
  in turn needs a stdin it can query, which a launcher's pipe isn't. The desktop app only exists
  on macOS, whose script takes this form."
  [argv]
  (into ["sh" "-c" "exec script -q /dev/null \"$@\" </dev/null" "sh"] argv))

(defn- resume [id] {:argv ["claude" "--resume" id]})

(def agent
  {:id "claude"
   :skills-cli-id "claude-code"
   :skill-dirs (fn [home] [(str home "/.claude/skills")])
   :skill-prompt (fn [skill text] (str "/" skill " " text))
   :start (fn [{:keys [name prompt context]}]
            (let [id (str (js/crypto.randomUUID))]
              {:session id
               :argv (cond-> ["claude" "--session-id" id]
                       name (into ["--name" name])
                       context (into ["--append-system-prompt" context])
                       prompt (conj prompt))}))
   :resume resume
   ;; --desktop won't take a session that is open somewhere else, the desktop app included.
   ;; A new session is a link rather than --desktop, which takes no prompt; the app leaves it as a draft to send.
   :app {:resume (fn [id] {:argv (in-terminal ["claude" "--desktop" "--resume" id])
                           :open-elsewhere {:says "is open in another terminal" :then (resume id)}})
         :start (fn [{:keys [dir prompt]}]
                  {:url (str "claude://code/new?" (.toString (js/URLSearchParams. (into {} (filter (fn [[_ v]] (some? v)) {"folder" dir "q" prompt})))))
                   :prompted true})}})

(def component
  {:name "claude"
   :title "Claude Code"
   :agent agent
   :enabled-by "claude"
   :css (agents/mark-css "claude" "#d97757" "M8 1.5v13M1.5 8h13M3.4 3.4l9.2 9.2M12.6 3.4l-9.2 9.2")
   :settings [{:key "claude" :type :toggle :label "Show Claude Code sessions" :default true}]
   :server
   {:sources
    [{:name "claude-sessions" :every 15
      :poll ^:async (fn [ctx] {:scope "sessions" :facts (concat (js-await (sessions ((:setting ctx) "session-days")))
                                                                (js-await (earlier-launches)))})}]}})
