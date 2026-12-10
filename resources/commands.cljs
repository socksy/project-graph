;; Commands that act on a ticket, written in Squint (Clojure syntax, compiled to JavaScript).
;; A commands.cljs of your own in the directory the server runs from adds to these or replaces
;; them by name.
;;
;; Each command has
;;   :when  whether it applies to the ticket t (nil when none is selected); leave it out for always
;;   :run   what to do, as a vector of effects for the page to carry out:
;;            [:open url]                       open url in the browser
;;            [:act verb ticket-key session-id] start an agent: "start", "resume", "review", "explain"
;;                                              or "claude" (in the project's repo, with no ticket)
;;            [:sessions]                       list the ticket's sessions
;;            [:describe]                       show the ticket's description
;; Both get ctx as a second argument, with :inbox (the Todoist inbox URL) and :project-url.

(defn startable? [t]
  (and t (or (seq (:sessions t)) (:canStart t))))

(defn open-pr? [t]
  (and (:pr t) (not (contains? #{"merged" "closed"} (get-in t [:pr :state])))))

(def commands
  {"agent-resume-or-start" {:when startable?
                            :run (fn [t] (if-let [session (last (:sessions t))]
                                           [[:act "resume" (:key t) (:id session)]]
                                           [[:act "start" (:key t)]]))}
   "agent-new-session"     {:when (fn [t] (:canStart t))
                            :run (fn [t] [[:act "start" (:key t)]])}
   "agent-list-sessions"   {:when startable?
                            :run (fn [_] [[:sessions]])}
   "pr-review"             {:when open-pr?
                            :run (fn [t] [[:act "review" (:key t)]])}
   "pr-explain"            {:when (fn [t] (:pr t))
                            :run (fn [t] [[:act "explain" (:key t)]])}
   "claude-in-repo"        {:run (fn [_] [[:act "claude"]])}
   "open-ticket"           {:run (fn [t ctx] [[:open (cond (nil? t) (:project-url ctx)
                                                           (= "issue" (:kind t)) (:url t)
                                                           :else (get-in t [:pr :url]))]])}
   "open-in-linear"        {:when (fn [t] (= "issue" (:kind t)))
                            :run (fn [t] [[:open (:url t)]])}
   "open-in-github"        {:when (fn [t] (:pr t))
                            :run (fn [t] [[:open (get-in t [:pr :url])]])}
   "open-in-todoist"       {:when (fn [t] (:todoist t))
                            :run (fn [t] [[:open (:todoist t)]])}
   "open-todoist-inbox"    {:when (fn [_ ctx] (:inbox ctx))
                            :run (fn [_ ctx] [[:open (:inbox ctx)]])}
   "show-description"      {:when some?
                            :run (fn [_] [[:describe]])}})
