;; Claude Code: its sessions, read from the transcripts in ~/.claude/projects, which tickets each
;; one is about, and starting new ones in Ghostty when a page asks.
(ns claude
  (:require ["../platform/system.mjs" :refer [facts]]
            ["./tickets.mjs" :as t]))

(defn- grab [re line] (second (re-find re line)))

(defn- ticket-keys
  "Ticket keys a text mentions, like ABC-2802, in upper case."
  [re text]
  (vec (distinct (map #(.toUpperCase (second %)) (re-seq re (or text ""))))))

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
      (facts id
            {"session/branch" branch
             "session/branch-keys" (ticket-keys #"(?:^|[/_-])([A-Za-z][A-Za-z0-9]+-\d+)(?=[/_-]|$)" branch)
             "session/mentions" (ticket-keys #"\b([A-Z][A-Z0-9]+-\d+)\b" (str (:title acc) " " (:name acc)))
             "session/start" (:start acc)
             "session/end" (:end acc)
             "session/title" (or (:title acc) (:name acc))
             "session/cwd" (:cwd acc)}))))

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
        os (js-await (js/import "node:os"))
        root (.join path (.homedir os) ".claude" "projects")
        since (- (js/Date.now) (* days 86400000))]
    (vec (mapcat (fn [file]
                   (let [full (.join path root file)
                         st (.statSync fs full)
                         stamp (str (.-size st) ":" (.-mtimeMs st))
                         cached (get @scanned full)]
                     (cond (< (.-mtimeMs st) since) []
                           (= stamp (:stamp cached)) (:facts cached)
                           ;; A transcript we cannot read, such as one a sudo session left owned by root, is skipped.
                           :else (let [text (try (.readFileSync fs full "utf8") (catch :default _ nil))
                                       facts (if text (vec (scan (.basename path file ".jsonl") text)) [])]
                                   (swap! scanned assoc full {:stamp stamp :facts facts})
                                   facts))))
                 ;; A subagent's transcript is part of its session, not a session of its own.
                 (filter #(and (.endsWith % ".jsonl") (not (.includes % "/subagents/")))
                         (when (.existsSync fs root) (.readdirSync fs root #js {:recursive true})))))))

;; Starting sessions

(defn sh-quote [s] (str "'" (.replaceAll (str s) "'" "'\\''") "'"))

(def ^:private ghostty-applescript
  ["on run argv" "tell application \"Ghostty\"" "set cfg to new surface configuration"
   "set initial working directory of cfg to item 1 of argv" "set command of cfg to item 2 of argv"
   "new window with configuration cfg" "activate" "end tell" "end run"])

(defn terminal-argv
  "Opens argv in dir in a new window of the running Ghostty: through AppleScript on macOS, the
  single-instance app elsewhere. A login shell, so PATH matches a terminal's; the cd happens
  inside it because shell profiles may change directory on startup."
  [mac? shell dir argv]
  (let [inner (into [shell "-lic" "cd \"$1\" || exit 1; shift; exec \"$@\"" "sh" dir] argv)]
    (if mac?
      (into (into ["osascript"] (mapcat (fn [l] ["-e" l]) ghostty-applescript))
            [dir (.join (vec (map sh-quote inner)) " ")])
      (into ["ghostty" (str "--working-directory=" dir) "-e"] inner))))

(defn- start-prompt [{:keys [key title url description branch]} philosophy-file]
  (str "Work on " key ": " title "\n" url "\n\n"
       (when (seq description) (str description "\n\n"))
       (when philosophy-file (str "Before starting, read " philosophy-file " and follow its design principles.\n"))
       "Use the git branch `" branch "`: switch to it if it exists, otherwise create it from the up-to-date default branch. "
       "Check for uncommitted changes first and ask me before touching them."))

(defn- chat-context [{:keys [key title url branch]} philosophy-file]
  (str "This session is about " key ": " title "\n" url "\n"
       (when branch (str "Its git branch is `" branch "`.\n"))
       (when philosophy-file (str "Read " philosophy-file " before changing code, and follow its design principles.\n"))))

(def ^:private pr-commands {"review" "/simpler-review" "explain" "/grok"})

(defn- ^:async repo-dir
  "Where a ticket's code is checked out: its PR's repo under the code directory, else where its
  last session ran, else the code directory's checkout of the project's most used repo."
  [ctx k pr-repo]
  (let [fs (js-await (js/import "node:fs"))
        {:keys [repos]} (:config ctx)
        code-dir (or (get-in ctx [:config :code-dir]) (str (.-HOME js/process.env) "/code"))
        dir-of (fn [repo] (when repo
                            (or (get repos repo)
                                (first (filter #(.existsSync fs %)
                                               [(str code-dir "/" repo) (str code-dir "/" (second (.split repo "/")))])))))
        last-cwd (last (map second (sort-by first ((:q ctx) ["?end" "?cwd"]
                                                   [(list 'ticket-session k "?s") ["?s" "session/end" "?end"] ["?s" "session/cwd" "?cwd"]]))))
        common (t/most-used-repo (:q ctx))]
    (or (dir-of pr-repo) last-cwd (dir-of common))))

(defn- ^:async plan
  "What to run for a request, or {:error ...}. Only uses facts the server already has, so nothing
  from the page reaches the command line except by lookup."
  [ctx r]
  (let [{:keys [current q config]} ctx
        verb (current r "request/verb")
        k (current r "request/ticket")
        {pr-url :url pr-repo :repo} (t/pick-pr (map (fn [[u n s r]] {:url u :number n :state s :repo r})
                                                     (q ["?u" "?n" "?s" "?r"] [[k "ticket/links" "?u"] ["?u" "pr/number" "?n"]
                                                                               ["?u" "pr/state" "?s"] ["?u" "pr/repo" "?r"]])))
        fresh (fn [dir label argv]
                (let [id (str (js/crypto.randomUUID))]
                  {:dir dir :session id :argv (into ["claude" "--session-id" id "--name" (str k " " label)] argv)}))]
    (if (and (= verb "claude") (nil? k))
      (if-let [dir (js-await (repo-dir ctx nil nil))] {:dir dir :argv ["claude"]} {:error "No local checkout found"})
      (let [dir (js-await (repo-dir ctx k pr-repo))
            ticket {:key k :title (current k "ticket/title") :url (current k "ticket/url")
                    :description (current k "ticket/description") :branch (current k "ticket/branch")}]
        (cond
          (= verb "resume") (let [s (current r "request/session")
                                  cwd (current s "session/cwd")]
                              (if cwd {:dir cwd :argv ["claude" "--resume" s]} {:error "Unknown session"}))
          (nil? dir) {:error (str "No local checkout found for " k)}
          (= verb "claude") (fresh dir "chat" ["--append-system-prompt" (chat-context ticket (:philosophy-file config))])
          (= verb "start") (if (:branch ticket)
                             (fresh dir "work" [(start-prompt ticket (:philosophy-file config))])
                             {:error "Only tickets with a branch can be started"})
          (get pr-commands verb) (if pr-url
                                   (fresh dir verb [(str (get pr-commands verb) " " pr-url)])
                                   {:error (str "No PR to " verb)})
          :else {:error "Unknown action"})))))

(defn- ^:async run! [argv]
  (let [{:keys [execFile]} (js-await (js/import "node:child_process"))]
    (js-await (js/Promise. (fn [ok] (execFile (first argv) (vec (rest argv)) (fn [err _ stderr] (ok (when err (.trim (str stderr (.-message err))))))))))))

(def commands
  {"agent-resume-or-start" {:when (fn [t] (and t (or (seq (:sessions t)) (:can-start t))))
                            :why (fn [t] (str (:key t) " has no sessions, and no branch to start one on"))
                            :run (fn [t] (if-let [s (last (:sessions t))]
                                           [[:request "resume" (:key t) (:id s)]]
                                           [[:request "start" (:key t)]]))}
   "agent-new-session" {:when (fn [t] (:can-start t)) :why (fn [t] (str (:key t) " has no branch to start a session on")) :run (fn [t] [[:request "start" (:key t)]])}
   "agent-list-sessions" {:when (fn [t] (and t (or (seq (:sessions t)) (:can-start t))))
                          :why (fn [t] (str (:key t) " has no sessions, and no branch to start one on")) :run (fn [_] [[:sessions]])}
   "pr-review" {:when (fn [t] (and (:pr t) (not (contains? #{"merged" "closed"} (get-in t [:pr :state])))))
                :why (fn [t] (if (:pr t) (str "Its PR is already " (get-in t [:pr :state])) (str (:key t) " has no PR to review")))
                :run (fn [t] [[:request "review" (:key t)]])}
   "pr-explain" {:when (fn [t] (:pr t)) :why (fn [t] (str (:key t) " has no PR to explain")) :run (fn [t] [[:request "explain" (:key t)]])}
   "claude-in-repo" {:run (fn [t] [[:request "claude" (:key t)]])}})

(def component
  {:name "claude"
   :commands commands
   :schema (merge (into {} (map (fn [a] [a {:audience :user}])
                                ["session/branch" "session/start" "session/end" "session/title" "session/cwd"
                                 "request/verb" "request/ticket" "request/session" "request/outcome" "request/at"
                                 "unrelated/session" "unrelated/ticket"]))
                  {"session/branch-keys" {:audience :user :many true}
                   "session/mentions" {:audience :user :many true}})
   :rules '[;; A session is about a ticket when it was started for it, or ran mostly on its branch or
            ;; its PR's, or a branch naming it, unless its title names other tickets and not this one.
            ;; You can say a session is unrelated to a ticket, which overrides all of these.
            [(ticket-session ?k ?s) (linked-session ?k ?s) (not (unrelated ?s ?k))]
            [(linked-session ?k ?s) [?r :request/ticket ?k] [?r :request/session ?s] [?s :session/end _]]
            [(linked-session ?k ?s) [?s :session/branch-keys ?k] (not (about-another ?s ?k))]
            [(linked-session ?k ?s) [?k :ticket/branch ?b] [?s :session/branch ?b] (not (about-another ?s ?k))]
            [(linked-session ?k ?s) [?k :ticket/links ?u] [?u :pr/head ?b] [?s :session/branch ?b] (not (about-another ?s ?k))]
            [(unrelated ?s ?k) [?x :unrelated/session ?s] [?x :unrelated/ticket ?k]]
            [(about-another ?s ?k) [?s :session/mentions ?m] [?k :ticket/title _] [(not= ?m ?k)] (not [?s :session/mentions ?k])]
            [(session-row ?k ?s ?end ?title ?branch) (ticket-session ?k ?s) [?s :session/end ?end]
             [(get-else ?s :session/title "") ?title] [(get-else ?s :session/branch "") ?branch]]
            [(request-waiting ?r) [?r :request/verb _] (not [?r :request/outcome _])]
            [(request-outcome ?r ?outcome) [?r :request/outcome ?outcome]]]
   :server
   {:sources
    [{:name "claude-sessions" :every 15
      :poll ^:async (fn [ctx] {:scope "sessions" :facts (concat (js-await (sessions (get-in ctx [:config :session-days] 60)))
                                                                (js-await (earlier-launches)))})}]
    :observers
    [{:watch "request-waiting"
      :added ^:async (fn [[r] ctx]
               (let [p (js-await (plan ctx r))
                     os (js-await (js/import "node:os"))
                     ;; Not $SHELL: inside nix develop that is nix's bash, whose login PATH can find an older claude.
                     shell (or (.-shell (.userInfo os)) "/bin/sh")
                     error (or (:error p)
                               (js-await (run! (terminal-argv (= "darwin" js/process.platform) shell (:dir p) (:argv p)))))]
                 ((:record! ctx) (cond-> [{:e r :a "request/outcome" :v (if error (str "error: " error) "launched")}]
                                   (and (not error) (:session p)) (conj {:e r :a "request/session" :v (:session p)}))
                  "claude")))}]}})
