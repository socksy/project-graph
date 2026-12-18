;; Coding agents' sessions: which tickets each one is about, and starting or resuming them in a
;; terminal when a page asks. Each agent is a component of its own (claude.cljs, codex.cljs) with a
;; source writing session/* facts and an :agent map of how to run it:
;;
;;   {:id "claude"
;;    :start  (fn [{:keys [name prompt context]}]) → {:argv [...] :session id-if-known}
;;    :resume (fn [session-id]) → {:argv [...]}
;;    :app {:resume (fn [session-id]), :start (fn [{:keys [dir prompt]}])} → {:argv [...]} or {:url "..."},
;;         with :prompted true when the prompt went with it; how to open it in its desktop app, if it has one.
;;         An app resume may add :open-elsewhere {:says text :then {:argv [...]}}: when its output says
;;         text, the session is open somewhere the app won't take it from, so :then runs in a terminal
;;    :skill-prompt (fn [skill text]) → a prompt that runs the skill on the text
;;    :skill-dirs (fn [home]) → where its user-level skills are, each a folder with a SKILL.md
;;    :skills-cli-id "claude-code", its name to the skills CLI (npx skills)}
(ns agents
  (:require ["../platform/system.mjs" :as system :refer [facts]]
            ["./tickets.mjs" :as t]))

;; Reading sessions

(defn mark-css
  "CSS for the mark drawn beside an agent's sessions: a stroked SVG path on a 16-unit square, in a colour."
  [id color path]
  (let [svg (str "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 16 16' fill='none' stroke='black' stroke-width='2'"
                 " stroke-linecap='round' stroke-linejoin='round'><path d='" path "'/></svg>")
        url (str "url(\"data:image/svg+xml," (js/encodeURIComponent svg) "\")")]
    (str ".agent-mark[data-agent=\"" id "\"]{border-radius:0;background:" color ";-webkit-mask-image:" url ";mask-image:" url "}")))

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
                           :else (let [facts (vec (read-facts full))]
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

(defn- osascript [lines & args] (into (into ["osascript"] (mapcat (fn [l] ["-e" l]) lines)) args))

(def ^:private ghostty-applescript
  ["on run argv" "tell application \"Ghostty\"" "set cfg to new surface configuration"
   "set initial working directory of cfg to item 1 of argv" "set command of cfg to item 2 of argv"
   "new window with configuration cfg" "activate" "end tell" "end run"])

(def ^:private iterm-applescript
  ["on run argv" "tell application \"iTerm\"" "create window with default profile command (item 1 of argv)"
   "activate" "end tell" "end run"])

(defn terminal-argv
  "Opens argv in dir in a new window of a terminal, or nil for a terminal it doesn't know.
  Ghostty: the running one, through AppleScript on macOS, the single-instance app elsewhere.
  kitty: a window in a kitty that was also started with --single-instance, else a new kitty;
  detached, so the command returns, and on macOS through open, as kitty's docs advise.
  iTerm2: a new window, through AppleScript, on macOS only."
  [{:keys [terminal mac? shell]} dir argv]
  (let [inner (in-login-shell shell dir argv)
        command-line (.join (vec (map sh-quote inner)) " ")]
    (cond
      (and (= "ghostty" terminal) mac?) (osascript ghostty-applescript dir command-line)
      (and (= "iterm2" terminal) mac?) (osascript iterm-applescript command-line)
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
  (vec (distinct (concat (.split (.trim (or (setting "skills") "")) #"\s+") (keep setting (vals pr-skills))))))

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

(defn- new-agent [ctx] (or (agent-by-id ctx ((:setting ctx) "agent")) (first (agents-on ctx))))

(defn- ^:async plan-install [ctx]
  (let [os (js-await (js/import "node:os"))
        {:keys [setting]} ctx]
    {:dir (.homedir os) :argv (install-skills-argv (setting "skills-from") (agents-on ctx) (wanted-skills setting))}))

(defn- in-app? [setting] (= "app" (setting "open-in")))



(defn- no-app [agent] {:error (str (:id agent) " has no desktop app to open: pick a terminal in Settings")})

(defn- plan-resume [ctx s]
  (let [{:keys [current setting]} ctx
        cwd (current s "session/cwd")
        agent (agent-by-id ctx (or (current s "session/agent") "claude"))
        resume (if (in-app? setting) (get-in agent [:app :resume]) (:resume agent))]
    (cond (nil? cwd) {:error "Unknown session"}
          (nil? agent) {:error "That session's agent is turned off in Settings"}
          (nil? resume) (no-app agent)
          :else (assoc (resume s) :dir cwd))))

(defn- ^:async plan-ticket
  "A new session about a ticket, or in the repo when there is no ticket."
  [ctx verb k]
  (let [{:keys [current q setting]} ctx
        {pr-url :url pr-repo :repo} (t/pick-pr (map (fn [[u n s r]] {:url u :number n :state s :repo r})
                                                     (q ["?u" "?n" "?s" "?r"] [[k "ticket/links" "?u"] ["?u" "pr/number" "?n"]
                                                                               ["?u" "pr/state" "?s"] ["?u" "pr/repo" "?r"]])))
        dir (js-await (repo-dir ctx k pr-repo))
        agent (new-agent ctx)
        philosophy (setting "philosophy-file")
        ticket {:key k :title (current k "ticket/title") :url (current k "ticket/url")
                :description (current k "ticket/description") :branch (current k "ticket/branch")}
        fresh (fn [label {:keys [prompt context] :as opts}]
                (if (in-app? setting)
                  (if-let [start (get-in agent [:app :start])]
                    (let [p (start {:dir dir :prompt (or prompt context)})]
                      (assoc p :dir dir :clipboard (when-not (:prompted p) (or prompt context))))
                    (no-app agent))
                  (assoc ((:start agent) (assoc opts :name (when k (str k " " label)))) :dir dir)))
        skill (setting (get pr-skills verb))]
    (cond
      (nil? dir) {:error (str "No local checkout found" (when k (str " for " k)))}
      (nil? agent) {:error "No agent is turned on in Settings"}
      (= verb "chat") (fresh "chat" {:context (when k (chat-context ticket philosophy))})
      (= verb "start") (if (:branch ticket)
                         (fresh "work" {:prompt (start-prompt ticket philosophy)})
                         {:error "Only tickets with a branch can be started"})
      (nil? skill) {:error "Unknown action"}
      (nil? pr-url) {:error (str "No PR to " verb)}
      (false? (get-in (setting "skills-status") [:agents (:id agent) skill]))
      {:error (str skill " isn't installed for " (:id agent) ": install it in Settings")}
      :else (fresh verb {:prompt ((:skill-prompt agent) skill pr-url)}))))

(defn- ^:async plan
  "What to run for a request, or {:error ...}. Only uses facts the server already has, so nothing
  from the page reaches the command line except by lookup."
  [ctx r]
  (let [{:keys [current]} ctx
        verb (current r "request/verb")]
    (case verb
      "install-skills" (js-await (plan-install ctx))
      "resume" (plan-resume ctx (current r "request/session"))
      (js-await (plan-ticket ctx verb (current r "request/ticket"))))))

(defn launch-argv
  "What runs a plan: a URL opened by the system, a desktop app's own command, or a command in a
  new terminal window; nil for a terminal it doesn't know."
  [{:keys [app? mac? shell] :as env} {:keys [url dir argv]}]
  (cond url [(if mac? "open" "xdg-open") url]
        app? (in-login-shell shell dir argv)
        :else (terminal-argv env dir argv)))

(defn retry-in-terminal
  "What to run in a terminal instead, when a desktop app refused a session because it is open
  somewhere else; nil otherwise."
  [plan error]
  (let [{:keys [says then]} (:open-elsewhere plan)]
    (when (and says error (.includes error says))
      (assoc then :dir (:dir plan)))))

(defn failure-text
  "Why a command failed, as plain text. Node's message carries stderr; agents run under script(1)
  say why on stdout instead, with terminal codes."
  [message stdout]
  (.trim (.replaceAll (str message stdout) (js/RegExp. "\\^D\\x08*|\\x1b\\[[0-9;?]*[A-Za-z]|[\\x00-\\x08\\r]" "g") "")))

(defn- ^:async copy! [text mac?]
  (let [{:keys [execFile]} (js-await (js/import "node:child_process"))]
    (js-await (js/Promise. (fn [ok] (.end (.-stdin (execFile (if mac? "pbcopy" "wl-copy") (fn [err] (ok err)))) text))))))

(defn- ^:async run! [argv]
  (let [{:keys [execFile]} (js-await (js/import "node:child_process"))]
    (js-await (js/Promise. (fn [ok] (execFile (first argv) (vec (rest argv))
                                     (fn [err stdout] (ok (when err (failure-text (.-message err) stdout))))))))))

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
              {:key "open-in" :type :radio :label "Open them in"
               :default "terminal"
               :options (fn [_] (let [p js/navigator.platform]
                                  [["terminal" "Terminal"]
                                   ["app" (cond (.includes p "Mac") "macOS App" (.includes p "Win") "Windows App" :else "Linux App")]]))
               :help (fn [setting] (when (= "app" (setting "open-in"))
                                     "A desktop app that can't be given the prompt gets it on your clipboard, to paste."))}
              {:key "terminal" :type :select :label "Terminal" :default "ghostty"
               :options [["ghostty" "Ghostty"] ["kitty" "kitty"] ["iterm2" "iTerm2"]]}
              {:key "code-dir" :type :text :label "Code folder" :placeholder "~/code"
               :help "Where repos are cloned, as folder/repo or folder/owner/repo"}
              {:key "repos" :type :pairs :label "Repos cloned elsewhere" :placeholder "owner/name = /path/to/checkout"}
              {:key "philosophy-file" :type :text :label "Instructions file" :default (fn [setting] (:philosophy (setting "skills-status")))
               :help "Each new session is told to read and follow it, like a CLAUDE.md or AGENTS.md. Until you set one, it's the one the skills install."}
              {:key "review-skill" :type :text :label "Review a PR with the skill" :default "simpler-review"}
              {:key "explain-skill" :type :text :label "Explain a PR with the skill" :default "grok"}
              {:key "skills" :type :text :label "Other skills to install" :default "simpler"}
              {:key "skills-from" :type :text :label "Install skills from" :default "socksy/agent-skills"
               :help "A GitHub repo of agent skills, as owner/name"}
              {:key "skills-status" :type :view :render (fn [v ctx] (skills-view v ctx))}
              {:key "session-days" :type :number :label "Days of sessions to read" :default 60}]
   :schema (merge (into {} (map (fn [a] [a {:audience :user}])
                                ["session/agent" "session/branch" "session/start" "session/end" "session/title" "session/cwd"
                                 "request/verb" "request/ticket" "request/session" "request/outcome" "request/at" "request/note"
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
            [(terminal-set-to-app ?v) [settings :setting/terminal ?v] [(= ?v "app")]]
            [(request-outcome ?r ?outcome) [?r :request/outcome ?outcome]]
            [(skills-install ?r ?at) [?r :request/verb "install-skills"] [?r :request/at ?at]]]
   :server
   {:sources
    ;; "Open them in" was once the terminal setting, with the desktop app as one of its terminals.
    ;; A source rather than an observer, as it must also move a value saved before the server started.
    [{:name "terminal-setting" :watch "terminal-set-to-app" :every 3600
      :poll (fn [ctx]
              (when (= "app" ((:setting ctx) "terminal"))
                ((:record! ctx) [{:e "settings" :a "setting/open-in" :v "app"}
                                 {:e "settings" :a "setting/terminal" :v nil}] "agents"))
              {:scope "terminal-setting" :facts []})}
     ;; Recorded as a setting nobody sets by hand, so the settings screen and the defaults can read it.
     {:name "skills" :watch "skills-install"
      ;; Often for a while after you ask to install them, as the install runs in a terminal the app
      ;; hears nothing back from.
      :every (fn [ctx] (system/run-every {:fast 2 :slow 30 :for 600 :asked-at (map second ((:relation ctx) "skills-install"))}
                                         (js/Date.now)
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
                     env {:app? (in-app? (:setting ctx)) :terminal ((:setting ctx) "terminal") :mac? (= "darwin" js/process.platform)
                          :shell (or (.-shell (.userInfo os)) "/bin/sh")}
                     argv (when-not (:error p) (launch-argv env p))
                     tried (or (:error p)
                               (when-not argv (str "Can't open sessions in " (:terminal env)))
                               (js-await (run! argv)))
                     retry (retry-in-terminal p tried)
                     error (if retry
                             (js-await (run! (launch-argv (assoc env :app? false) retry)))
                             tried)
                     copied (when (and (not error) (:clipboard p)) (nil? (js-await (copy! (:clipboard p) (:mac? env)))))]
                 ((:record! ctx) (cond-> [{:e r :a "request/outcome" :v (if error (str "error: " error) "launched")}]
                                   (and (not error) (:session p)) (conj {:e r :a "request/session" :v (:session p)})
                                   copied (conj {:e r :a "request/note" :v "The prompt is on your clipboard: paste it to start"}))
                  "agents")))}]}})
