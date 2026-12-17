;; Coding agents' sessions: which tickets each one is about, and starting or resuming them in a
;; terminal when a page asks. Each agent is a component of its own (claude.cljs, codex.cljs) with a
;; source writing session/* facts and an :agent map of how to run it:
;;
;;   {:id "claude"
;;    :start  (fn [{:keys [name prompt context]}]) → {:argv [...] :session id-if-known}
;;    :resume (fn [session-id setting]) → {:argv [...] :own-window true-if-it-opens-its-own}
;;    :skill-prompt (fn [skill text]) → a prompt that runs the skill on the text
;;    :skill-dirs (fn [home]) → where its user-level skills are, each a folder with a SKILL.md
;;    :skills-cli-id "claude-code", its name to the skills CLI (npx skills)}
(ns agents
  (:require ["../platform/system.mjs" :as system :refer [facts]]
            ["./tickets.mjs" :as t]))

;; Reading sessions

(defn ticket-keys
  "Ticket keys a text mentions, like ABC-2802, in upper case."
  [re text]
  (vec (distinct (map #(.toUpperCase (second %)) (re-seq re (or text ""))))))

(defn session-facts
  "What a session says about itself, as facts. mentions is text whose ticket keys say what it is about."
  [id {:keys [agent branch start end title cwd mentions]}]
  (facts id
         {"session/agent" agent
          "session/branch" branch
          "session/branch-keys" (ticket-keys #"(?:^|[/_-])([A-Za-z][A-Za-z0-9]+-\d+)(?=[/_-]|$)" branch)
          "session/mentions" (ticket-keys #"\b([A-Z][A-Z0-9]+-\d+)\b" mentions)
          "session/start" start
          "session/end" end
          "session/title" title
          "session/cwd" cwd}))

(defn ^:async scan-files
  "Facts from every file under root that wanted? accepts and that changed in the last days. A file
  is read again only when its size or time changes; cache is an atom kept between polls."
  [cache root wanted? read-facts days]
  (let [fs (js-await (js/import "node:fs"))
        path (js-await (js/import "node:path"))
        since (- (js/Date.now) (* days 86400000))]
    (vec (mapcat (fn [file]
                   (let [full (.join path root file)
                         st (.statSync fs full)
                         stamp (str (.-size st) ":" (.-mtimeMs st))
                         cached (get @cache full)]
                     (cond (< (.-mtimeMs st) since) []
                           (= stamp (:stamp cached)) (:facts cached)
                           ;; A transcript we cannot read, such as one a sudo session left owned by root, is skipped.
                           :else (let [facts (try (vec (read-facts full)) (catch :default _ []))]
                                   (swap! cache assoc full {:stamp stamp :facts facts})
                                   facts))))
                 (filter wanted? (when (.existsSync fs root) (.readdirSync fs root #js {:recursive true})))))))

;; Starting sessions

(defn sh-quote [s] (str "'" (.replaceAll (str s) "'" "'\\''") "'"))

(defn in-login-shell
  "argv run in dir from a login shell, so PATH matches a terminal's. The cd happens inside it
  because shell profiles may change directory on startup."
  [shell dir argv]
  (into [shell "-lic" "cd \"$1\" || exit 1; shift; exec \"$@\"" "sh" dir] argv))

(def ^:private ghostty-applescript
  ["on run argv" "tell application \"Ghostty\"" "set cfg to new surface configuration"
   "set initial working directory of cfg to item 1 of argv" "set command of cfg to item 2 of argv"
   "new window with configuration cfg" "activate" "end tell" "end run"])

(defn terminal-argv
  "Opens argv in dir in a new window of a terminal, or nil for a terminal it doesn't know.
  Ghostty: the running one, through AppleScript on macOS, the single-instance app elsewhere.
  kitty: a window in a kitty that was also started with --single-instance, else a new kitty;
  detached, so the command returns, and on macOS through open, as kitty's docs advise."
  [terminal mac? shell dir argv]
  (let [inner (in-login-shell shell dir argv)]
    (cond
      (and (= "ghostty" terminal) mac?) (into (into ["osascript"] (mapcat (fn [l] ["-e" l]) ghostty-applescript))
                                              [dir (.join (vec (map sh-quote inner)) " ")])
      (= "ghostty" terminal) (into ["ghostty" (str "--working-directory=" dir) "-e"] inner)
      (and (= "kitty" terminal) mac?) (into ["open" "-na" "kitty" "--args" "--single-instance" (str "--directory=" dir)] inner)
      (= "kitty" terminal) (into ["kitty" "--single-instance" "--detach" (str "--directory=" dir)] inner))))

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

(defn- agents-on [ctx]
  (keep (fn [c] (when (and (:agent c) ((:on? ctx) (:name c))) (:agent c))) (:components ctx)))

(defn- agent-by-id [ctx id] (first (filter #(= id (:id %)) (agents-on ctx))))

(defn- ^:async repo-dir
  "Where a ticket's code is checked out: its PR's repo under the code directory, else where its
  last session ran, else the code directory's checkout of the project's most used repo."
  [ctx k pr-repo]
  (let [fs (js-await (js/import "node:fs"))
        {:keys [setting]} ctx
        repos (or (setting "repos") {})
        code-dir (or (setting "code-dir") (str (.-HOME js/process.env) "/code"))
        dir-of (fn [repo] (when repo
                            (or (get repos repo)
                                (first (filter #(.existsSync fs %)
                                               [(str code-dir "/" repo) (str code-dir "/" (second (.split repo "/")))])))))
        last-cwd (last (map second (sort-by first ((:q ctx) ["?end" "?cwd"]
                                                   [(list 'ticket-session k "?s") ["?s" "session/end" "?end"] ["?s" "session/cwd" "?cwd"]]))))
        common (t/most-used-repo (:q ctx))]
    (or (dir-of pr-repo) last-cwd (dir-of common))))

(def ^:private pr-skills {"review" "review-skill" "explain" "explain-skill"})

(defn- wanted-skills [setting]
  (vec (distinct (concat (.split (.trim (or (setting "skills") "")) #"\s+") (keep setting ["review-skill" "explain-skill"])))))

(defn skills-status
  "Which wanted skills each agent has, and a philosophy file one of them ships with. present?
  says whether a path exists."
  [agents wanted home present?]
  (let [dirs (fn [a] ((:skill-dirs a) home))
        has? (fn [a skill] (boolean (some #(present? (str % "/" skill "/SKILL.md")) (dirs a))))]
    {:agents (into {} (map (fn [a] [(:id a) (into {} (map (fn [s] [s (has? a s)]) wanted))]) agents))
     :philosophy (first (filter present? (for [a agents d (dirs a) s wanted] (str d "/" s "/PHILOSOPHY_SYNTHESIS.md"))))}))

(defn all-skills-installed? [status] (not (some false? (mapcat vals (vals (:agents status))))))

(defn install-skills-argv
  "The skills CLI installing the wanted skills for every agent, for you rather than one project."
  [source agents wanted]
  (-> ["npx" "skills" "add" source "-g"]
      (into (mapcat (fn [a] ["-a" (:skills-cli-id a)]) agents))
      (into (mapcat (fn [s] ["--skill" s]) wanted))))

(defn- ^:async plan
  "What to run for a request, or {:error ...}. Only uses facts the server already has, so nothing
  from the page reaches the command line except by lookup."
  [ctx r]
  (let [{:keys [current q setting]} ctx
        verb (current r "request/verb")
        k (current r "request/ticket")
        {pr-url :url pr-repo :repo} (t/pick-pr (map (fn [[u n s r]] {:url u :number n :state s :repo r})
                                                     (q ["?u" "?n" "?s" "?r"] [[k "ticket/links" "?u"] ["?u" "pr/number" "?n"]
                                                                               ["?u" "pr/state" "?s"] ["?u" "pr/repo" "?r"]])))
        philosophy (setting "philosophy-file")
        new-agent (or (agent-by-id ctx (setting "agent")) (first (agents-on ctx)))
        fresh (fn [dir label opts]
                (if new-agent
                  (assoc ((:start new-agent) (assoc opts :name (when k (str k " " label)))) :dir dir)
                  {:error "No agent is turned on in Settings"}))]
    (cond
      (= verb "install-skills")
      (let [os (js-await (js/import "node:os"))]
        {:dir (.homedir os) :argv (install-skills-argv (setting "skills-from") (agents-on ctx) (wanted-skills setting))})

      (and (= verb "chat") (nil? k))
      (if-let [dir (js-await (repo-dir ctx nil nil))] (fresh dir "chat" {}) {:error "No local checkout found"})

      :else
      (let [dir (js-await (repo-dir ctx k pr-repo))
            ticket {:key k :title (current k "ticket/title") :url (current k "ticket/url")
                    :description (current k "ticket/description") :branch (current k "ticket/branch")}]
        (cond
          (= verb "resume") (let [s (current r "request/session")
                                  cwd (current s "session/cwd")
                                  agent (agent-by-id ctx (or (current s "session/agent") "claude"))]
                              (cond (nil? cwd) {:error "Unknown session"}
                                    (nil? agent) {:error "That session's agent is turned off in Settings"}
                                    :else (assoc ((:resume agent) s setting) :dir cwd)))
          (nil? dir) {:error (str "No local checkout found for " k)}
          (= verb "chat") (fresh dir "chat" {:context (chat-context ticket philosophy)})
          (= verb "start") (if (:branch ticket)
                             (fresh dir "work" {:prompt (start-prompt ticket philosophy)})
                             {:error "Only tickets with a branch can be started"})
          (get pr-skills verb) (let [skill (setting (get pr-skills verb))
                                     agent-id (:id new-agent)]
                                 (cond (nil? pr-url) {:error (str "No PR to " verb)}
                                       (false? (get-in (setting "skills-status") [:agents agent-id skill]))
                                       {:error (str skill " isn't installed for " agent-id ": install it in Settings (SPC s)")}
                                       :else (fresh dir verb {:prompt ((:skill-prompt new-agent) skill pr-url)})))
          :else {:error "Unknown action"})))))

(defn- ^:async run! [argv]
  (let [{:keys [execFile]} (js-await (js/import "node:child_process"))]
    (js-await (js/Promise. (fn [ok] (execFile (first argv) (vec (rest argv)) (fn [err _ stderr] (ok (when err (.trim (str stderr (.-message err))))))))))))

(defn- skills-view
  "Which skills each agent has, and a button that installs the missing ones in a terminal."
  [status ctx]
  (let [titles (into {} (map (fn [c] [(:id (:agent c)) (:title c)]) (filter :agent (:components ctx))))
        missing? (not (all-skills-installed? status))]
    [:div {:class "skills"}
     (for [[agent skills] (:agents status)]
       [:p [:b (get titles agent agent)] " "
        (for [[skill has] skills] [:span {:class (if has "set" "unset")} (str (if has "✓ " "✗ ") skill " ")])])
     (when missing?
       [:button {:type "button"
                 :on-click (fn [] (let [r (str "request:" (js/crypto.randomUUID))]
                                    ((:record! ctx) [{:e r :a "request/verb" :v "install-skills"} {:e r :a "request/at" :v (js/Date.now)}])))}
        "Install missing skills"])]))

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
   "claude-in-repo" {:run (fn [t] [[:request "chat" (:key t)]])}})

(def component
  {:name "agents"
   :title "Sessions"
   :commands commands
   :settings [{:key "agent" :type :select :label "New sessions use" :default "claude"
               :options (fn [ctx] (for [c (:components ctx) :when (and (:agent c) ((:on? ctx) (:name c)))]
                                    [(:id (:agent c)) (:title c)]))}
              {:key "terminal" :type :select :label "Open them in" :default "ghostty"
               :options [["ghostty" "Ghostty"] ["kitty" "kitty"]]}
              {:key "code-dir" :type :text :label "Code folder" :placeholder "~/code"
               :help "Where repos are cloned, as folder/repo or folder/owner/repo"}
              {:key "repos" :type :pairs :label "Repos cloned elsewhere" :placeholder "owner/name = /path/to/checkout"}
              {:key "philosophy-file" :type :text :label "File to read first" :default (fn [setting] (:philosophy (setting "skills-status")))
               :help "Every new session is asked to read it before changing code. The design notes that come with the skills, once they're installed."}
              {:key "review-skill" :type :text :label "Review a PR with the skill" :default "simpler-review"}
              {:key "explain-skill" :type :text :label "Explain a PR with the skill" :default "grok"}
              {:key "skills" :type :text :label "Other skills to install" :default "simpler"}
              {:key "skills-from" :type :text :label "Install skills from" :default "socksy/agent-skills"
               :help "A GitHub repo of agent skills, as owner/name"}
              {:key "skills-status" :type :view :render (fn [v ctx] (skills-view v ctx))}
              {:key "session-days" :type :number :label "Days of sessions to read" :default 60}]
   :schema (merge (into {} (map (fn [a] [a {:audience :user}])
                                ["session/agent" "session/branch" "session/start" "session/end" "session/title" "session/cwd"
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
            [(session-row ?k ?s ?end ?title ?branch ?agent) (ticket-session ?k ?s) [?s :session/end ?end]
             [(get-else ?s :session/title "") ?title] [(get-else ?s :session/branch "") ?branch]
             [(get-else ?s :session/agent "claude") ?agent]]
            [(request-waiting ?r) [?r :request/verb _] (not [?r :request/outcome _])]
            [(request-outcome ?r ?outcome) [?r :request/outcome ?outcome]]
            [(skills-install ?r ?at) [?r :request/verb "install-skills"] [?r :request/at ?at]]]
   :server
   {:sources
    ;; Recorded as a setting nobody sets by hand, so the settings screen and the defaults can read it.
    [{:name "skills" :watch "skills-install"
      ;; Often for a while after you ask to install them, as the install runs in a terminal the app
      ;; hears nothing back from.
      :every (fn [ctx] (system/run-every {:fast 2 :slow 30 :for-ms 600000} (js/Date.now)
                                         (map second ((:relation ctx) "skills-install"))
                                         #(all-skills-installed? ((:setting ctx) "skills-status"))))
      :poll ^:async (fn [ctx]
              (let [fs (js-await (js/import "node:fs"))
                    os (js-await (js/import "node:os"))]
                {:scope "skills"
                 :facts [{:e "settings" :a "setting/skills-status"
                          :v (skills-status (agents-on ctx) (wanted-skills (:setting ctx)) (.homedir os) #(.existsSync fs %))}]}))}]
    :observers
    [{:watch "request-waiting"
      :added ^:async (fn [[r] ctx]
               (let [p (js-await (plan ctx r))
                     os (js-await (js/import "node:os"))
                     ;; Not $SHELL: inside nix develop that is nix's bash, whose login PATH can find an older agent.
                     shell (or (.-shell (.userInfo os)) "/bin/sh")
                     terminal ((:setting ctx) "terminal")
                     argv (when-not (:error p)
                            (if (:own-window p)
                              (in-login-shell shell (:dir p) (:argv p))
                              (terminal-argv terminal (= "darwin" js/process.platform) shell (:dir p) (:argv p))))
                     error (or (:error p)
                               (when-not argv (str "Can't open sessions in " terminal))
                               (js-await (run! argv)))]
                 ((:record! ctx) (cond-> [{:e r :a "request/outcome" :v (if error (str "error: " error) "launched")}]
                                   (and (not error) (:session p)) (conj {:e r :a "request/session" :v (:session p)}))
                  "agents")))}]}})
