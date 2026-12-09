(ns project-graph.graph
  (:require [clojure.string :as str]))

(defn- node-state [{:keys [type name]}]
  (case type
    "completed" :done
    "canceled" :canceled
    "started" (if (str/includes? (str/lower-case (or name "")) "review") :review :progress)
    :todo))

(defn pr-url? [url]
  (boolean (re-matches #"https://github\.com/[^/]+/[^/]+/pull/\d+" (or url ""))))

(defn pr-repo [url]
  (second (re-find #"https://github\.com/([^/]+/[^/]+)/pull/" url)))

(defn- issue->node [issue cluster]
  {:key (:identifier issue)
   :id (:id issue)
   :kind :issue
   :title (:title issue)
   :description (:description issue)
   :url (:url issue)
   :branch (:branchName issue)
   :state (node-state (:state issue))
   :updated-at (:updatedAt issue)
   :created-at (:createdAt issue)
   :completed-at (:completedAt issue)
   :mine? (boolean (get-in issue [:assignee :isMe]))
   :owner (get-in issue [:assignee :displayName])
   :cluster cluster
   :parent (get-in issue [:parent :identifier])
   :pr-urls (->> issue :attachments :nodes (map :url) (filter pr-url?) distinct vec)})

(defn- blocking-edges [issue]
  (concat
   (for [{:keys [type relatedIssue]} (-> issue :relations :nodes)
         :when (= "blocks" type)]
     [(:identifier issue) (:identifier relatedIssue)])
   (for [{:keys [type] blocker :issue} (-> issue :inverseRelations :nodes)
         :when (= "blocks" type)]
     [(:identifier blocker) (:identifier issue)])))

(defn- external-blockers [project-id issue]
  (for [{:keys [type] blocker :issue} (-> issue :inverseRelations :nodes)
        :when (and (= "blocks" type) (not= project-id (get-in blocker [:project :id])))]
    (issue->node blocker "ext")))

(defn- pr->node [url pr]
  {:key (str (:repo pr) "#" (:number pr))
   :kind :pr
   :title (:title pr)
   :url url
   :state :review
   :mine? false
   :owner (:author pr)
   :cluster "rr"
   :pr-urls [url]})

(defn- project-graph
  "Nodes and blocking edges for a project's issues, including blockers from other projects.
  Canceled issues are dropped along with their edges."
  [project issues]
  (let [nodes (->> (concat (map #(issue->node % (or (get-in % [:projectMilestone :id]) "none")) issues)
                           (mapcat #(external-blockers (:id project) %) issues))
                   (remove #(= :canceled (:state %)))
                   (into {} (map (juxt :key identity))))]
    {:nodes nodes
     :edges (->> issues (mapcat blocking-edges) (filter (fn [[a b]] (and (nodes a) (nodes b)))) distinct vec)}))

(def ^:private pr-rank {:open 0 :draft 0 :merged 1 :closed 2})

(defn- pick-pr [prs]
  (first (sort-by (juxt (comp pr-rank :state) (comp - :number)) prs)))

(defn- branch-mentions? [branch identifier]
  (boolean (re-find (re-pattern (str "(?i)(^|[/_-])" (java.util.regex.Pattern/quote identifier) "([/_-]|$)"))
                    branch)))

(defn- main-branch [{:keys [branch-counts]}]
  (some->> branch-counts seq (apply max-key val) key))

(defn- about-another-ticket? [{:keys [title name]} key]
  (let [mentioned (re-seq #"\b[A-Z][A-Z0-9]+-\d+\b" (str title " " name))]
    (and (seq mentioned) (not (some #{key} mentioned)))))

(defn- node-sessions
  "Sessions started for the node from the graph page, plus sessions that spent most of their
  time on the node's branch (or a branch naming it) and whose title isn't about another ticket."
  [node sessions launches]
  (let [branches (set (remove nil? [(:branch node) (get-in node [:pr :head])]))
        ticket? (= :issue (:kind node))
        launched (set (keep #(when (= (:key node) (:key %)) (:session-id %)) launches))
        on-branch? (fn [session]
                     (when-let [b (main-branch session)]
                       (or (branches b) (and ticket? (branch-mentions? b (:key node))))))]
    (->> sessions
         (filter (fn [session]
                   (or (launched (:id session))
                       (and (on-branch? session) (not (about-another-ticket? session (:key node)))))))
         (sort-by :end)
         vec)))

;; linear-todoist-sync writes this line into the description of each Todoist task it creates.
(defn- linear-id [description]
  (second (re-find #"Linear ID: ([a-f0-9-]+)" (or description ""))))

(defn- todoist-task-ids [tasks]
  (into {} (keep (fn [t] (when-let [linear-id (linear-id (:description t))]
                           [linear-id (:id t)])))
        tasks))

(defn- most-common [xs]
  (some->> xs seq frequencies (apply max-key val) key))

(defn- open-blockers [nodes edges]
  (reduce (fn [m [a b]] (if (= :done (get-in nodes [a :state])) m (update m b (fnil conj []) a)))
          {}
          edges))

(defn- state-mismatch [{:keys [kind state pr]}]
  (when (and pr (= :issue kind))
    (cond (and (= :merged (:state pr)) (not= :done state)) "PR merged, ticket not done"
          (and (= :done state) (#{:open :draft} (:state pr))) "ticket done, PR still open")))

(def ^:private day-ms (* 24 60 60 1000))

(defn- recent? [{:keys [updated-at]} now]
  (boolean (some-> updated-at java.time.Instant/parse .toEpochMilli (> (- now day-ms)))))

(defn model
  "Everything the page and the launcher need, as plain data.
  `prs` maps PR url -> PR status; `repo-dirs` maps owner/repo -> local checkout; `now` is epoch ms."
  [{:keys [project milestones issues prs review-request-urls sessions launches todoist-tasks repo-dirs now]}]
  (let [{:keys [nodes edges]} (project-graph project issues)
        rr (set review-request-urls)
        attached (set (mapcat :pr-urls (vals nodes)))
        pr-nodes (for [url review-request-urls
                       :let [pr (prs url)]
                       :when (and pr (not (attached url)))]
                   (pr->node url pr))
        task-ids (todoist-task-ids todoist-tasks)
        blockers (open-blockers nodes edges)
        default-dir (or (get repo-dirs (most-common (keep :repo (vals prs))))
                        (first (vals repo-dirs)))
        finish (fn [node]
                 (let [pr (pick-pr (keep prs (:pr-urls node)))
                       pr (some-> pr (assoc :rr? (contains? rr (:url pr))))
                       node (assoc node :pr pr)
                       ss (node-sessions node sessions launches)]
                   (assoc node
                          :sessions ss
                          :parent (when (nodes (:parent node)) (:parent node))
                          :blocked-by (get blockers (:key node) [])
                          :recent? (recent? node now)
                          :mismatch (state-mismatch node)
                          :todoist-id (get task-ids (:id node))
                          :repo-dir (or (get repo-dirs (:repo pr)) (:cwd (peek ss)) default-dir))))
        all (into {} (map (fn [n] [(:key n) (finish n)]) (concat (vals nodes) pr-nodes)))
        used (set (map :cluster (vals all)))
        clusters (concat (for [m (sort-by :sortOrder milestones)] (select-keys m [:id :name :targetDate]))
                         [{:id "none" :name "No milestone"}])]
    {:project project
     :clusters (filterv (comp used :id) clusters)
     :nodes all
     :edges edges
     :repo-dir default-dir}))

(def ^:private state-order {:progress 0 :review 1 :todo 2 :done 3})

(defn- by-working-order [tickets]
  (sort-by (juxt (comp state-order :state) :key) tickets))

(defn yours
  "The user's open tickets split by whether anything open blocks them, and every PR waiting
  on their review."
  [{:keys [nodes]}]
  (let [open-mine (->> (vals nodes) (filter :mine?) (remove #(= :done (:state %))) by-working-order)]
    {:ready (vec (remove (comp seq :blocked-by) open-mine))
     :blocked (vec (filter (comp seq :blocked-by) open-mine))
     :reviews (->> (vals nodes) (filter #(get-in % [:pr :rr?])) (sort-by :key) vec)}))

(defn section-tickets [{:keys [nodes]} cluster-id]
  (->> (vals nodes) (filter #(= cluster-id (:cluster %))) by-working-order vec))

;; Progress

(defn- local-date [s] (java.time.LocalDate/parse (subs s 0 10)))

(defn- project-tickets [{:keys [nodes clusters]}]
  (let [ids (set (map :id clusters))]
    (filter #(ids (:cluster %)) (vals nodes))))

(defn- by? [timestamp date] (boolean (and timestamp (<= (compare (subs timestamp 0 10) date) 0))))

(defn stage-on
  "Where a ticket stood on a date (YYYY-MM-DD), from its own and its PR's timestamps: nil before
  it existed, :done once completed or its PR merged, :review or :draft while its PR was open
  (GitHub only says whether a PR is a draft now, so that applies to its whole life), else :open."
  [{:keys [created-at completed-at pr]} date]
  (cond (not (by? created-at date)) nil
        (or (by? completed-at date) (by? (:merged-at pr) date)) :done
        (and pr (by? (:created pr) date) (not (by? (:closed-at pr) date))) (if (= :draft (:state pr)) :draft :review)
        :else :open))

(defn- stage-counts [tickets date]
  (merge {:done 0 :review 0 :draft 0 :open 0} (frequencies (keep #(stage-on % date) tickets))))

(defn progress
  "Each week since the project started, how many of its tickets were done, in review, in a draft PR
  and open,
  rebuilt from ticket and PR dates; the recent pace, when the rest would be done at that pace,
  and each milestone's tickets done and in review today against its target date."
  [{:keys [project clusters] :as m} today]
  (let [{:keys [startedAt targetDate]} project
        tickets (project-tickets m)
        start (or (some-> startedAt local-date) (some->> tickets (keep :created-at) seq (map local-date) sort first))
        dates (when start
                (concat (map str (take-while #(.isBefore % today) (iterate #(.plusWeeks % 1) start))) [(str today)]))
        weeks (mapv #(assoc (stage-counts tickets %) :date %) dates)
        recent (take-last 5 (map :done weeks))
        pace (when (> (count recent) 1) (/ (- (last recent) (first recent)) (dec (count recent))))
        remaining (when (seq weeks) (- (count tickets) (:done (peek weeks))))]
    {:weeks weeks
     :target targetDate
     :pace (some-> pace double)
     :finish (when (and pace (pos? pace) remaining)
               (str (.plusDays today (long (Math/ceil (* 7 (/ remaining pace)))))))
     :milestones (for [{:keys [id name targetDate]} clusters
                       :let [ts (section-tickets m id)
                             {:keys [done review draft]} (stage-counts ts (str today))
                             late (when (and targetDate (< done (count ts)) (.isBefore (local-date targetDate) today))
                                    (.between java.time.temporal.ChronoUnit/DAYS (local-date targetDate) today))]]
                   {:id id :name name :done done :review review :draft draft :total (count ts) :target targetDate :days-late late
                    :mine-open (count (filter #(and (:mine? %) (not= :done (stage-on % (str today)))) ts))})}))

;; Labels

(defn- esc [s]
  (-> (str s) (str/replace "&" "&amp;") (str/replace "<" "&lt;") (str/replace ">" "&gt;") (str/replace "\"" "&quot;")))

(defn- clip [s n]
  (if (> (count s) n) (str (subs s 0 (dec n)) "…") s))

(defn- plural [n word]
  (str n " " word (when (not= 1 n) "s")))

(def ^:private months ["Jan" "Feb" "Mar" "Apr" "May" "Jun" "Jul" "Aug" "Sep" "Oct" "Nov" "Dec"])

(defn- short-date [iso]
  (when-let [[_ m d] (re-find #"^\d{4}-(\d{2})-(\d{2})" (or iso ""))]
    (str (months (dec (parse-long m))) " " (parse-long d))))

(defn- pr-status [{:keys [kind pr]}]
  (str (when (= :issue kind) (str "#" (:number pr) " "))
       (if (:rr? pr)
         "wants your review"
         (str (name (:state pr))
              (when (and (= :fail (:checks pr)) (#{:open :draft} (:state pr))) ", CI failing")))))

(defn subline
  "One line of facts about a ticket, or nil when there's nothing worth saying."
  [{:keys [mine? owner sessions pr parent mismatch] :as node}]
  (let [bits (cond-> []
               (and (not mine?) owner) (conj owner)
               parent (conj (str "part of " parent))
               (seq sessions) (conj (str (plural (count sessions) "session") ", last " (short-date (:end (peek sessions)))))
               pr (conj (pr-status node))
               mismatch (conj mismatch))]
    (when (seq bits) (str/join " · " bits))))

(defn blocked-line [{:keys [nodes]} {:keys [blocked-by]}]
  (when (seq blocked-by)
    (let [who (fn [k] (let [n (nodes k)] (cond (:mine? n) "you" (:owner n) (:owner n) :else "unassigned")))
          shown (map #(str % " (" (who %) ")") (take 2 blocked-by))]
      (str "blocked by " (str/join ", " shown)
           (when (> (count blocked-by) 2) (str " +" (- (count blocked-by) 2)))))))

(defn heading [{:keys [key kind pr]}]
  (if (= :pr kind) (str "#" (:number pr)) key))

(defn- ownership [{:keys [mine? owner]}]
  (cond mine? "mine" owner "theirs" :else "unassigned"))

(defn node-classes [{:keys [state pr recent?] :as node}]
  (str "st-" (name state) " " (ownership node) (when (:rr? pr) " rr") (when recent? " recent")))

(def state-names {:progress "In progress" :review "In review" :todo "Todo" :done "Done"})

(defn lanes
  "Tickets bucketed by state, in working order, leaving out empty states."
  [tickets]
  (let [by-state (group-by :state tickets)]
    (for [state [:progress :review :todo :done]
          :when (seq (by-state state))]
      [state (by-state state)])))

(defn section-label [{:keys [name]} tickets]
  (str name " · " (count (filter #(= :done (:state %)) tickets)) "/" (count tickets) " done"))

;; DOT

(defn split-related
  "Tickets in a blocking chain, and tickets standing alone."
  [{:keys [edges]} tickets]
  (let [related (set (flatten edges))]
    {:linked (filterv (comp related :key) tickets)
     :loose (vec (remove (comp related :key) tickets))}))

(defn components
  "Splits linked tickets into groups connected by blocking edges, so each group can be drawn
  as its own small graph."
  [{:keys [edges]} linked]
  (let [inside (set (map :key linked))
        neighbours (reduce (fn [m [a b]] (-> m (update a conj b) (update b conj a)))
                           {}
                           (filter (fn [[a b]] (and (inside a) (inside b))) edges))
        reach (fn [start] (loop [seen #{start} todo [start]]
                            (if-let [k (peek todo)]
                              (let [new (remove seen (neighbours k))]
                                (recur (into seen new) (into (pop todo) new)))
                              seen)))]
    (->> linked
         (reduce (fn [groups {:keys [key]}]
                   (if (some #(% key) groups) groups (conj groups (reach key))))
                 [])
         (mapv (fn [group] (filterv (comp group :key) linked))))))

(defn- dot-node [{:keys [key title state recent?] :as node}]
  (format "\"%s\" [label=<<b>%s%s</b>  %s<br/>%s%s> class=\"%s\"];"
          (esc key) (if recent? "● " "") (esc (heading node)) (esc (str/lower-case (state-names state)))
          (esc (clip title 42))
          (if-let [sub (subline node)] (str "<br/><font point-size=\"9\">" (esc (clip sub 64)) "</font>") "")
          (node-classes node)))

(defn- stub-node [{:keys [key title] :as node}]
  (format "\"stub:%s\" [label=<<b>%s</b><br/><font point-size=\"9\">%s</font>> class=\"stub %s\"];"
          (esc key) (esc (heading node)) (esc (clip title 32)) (node-classes node)))

(defn section-dot
  "DOT for one group of tickets connected by blocking edges. Blockers in other milestones
  appear as stub nodes, so each group lays out on its own."
  [{:keys [nodes edges]} group]
  (let [inside (set (map :key group))
        touching (filter (fn [[a b]] (or (inside a) (inside b))) edges)
        ref (fn [k] (if (inside k) k (str "stub:" k)))]
    (str/join
     "\n"
     (concat
      ["digraph G {"
       "rankdir=TB; nodesep=0.35; ranksep=0.45; bgcolor=\"transparent\";"
       "node [shape=box style=\"rounded,filled\" fontname=\"Helvetica\" fontsize=11 penwidth=1.4 margin=\"0.18,0.08\" fillcolor=white];"
       "edge [arrowsize=0.7 penwidth=1.2];"]
      (map dot-node group)
      (map (comp stub-node nodes) (distinct (remove inside (flatten touching))))
      (for [[a b] touching
            :let [open? (not= :done (get-in nodes [a :state]))
                  classes (cond-> [(if open? "open" "closed")]
                            (not (and (inside a) (inside b))) (conj "stub-edge"))]]
        (format "\"%s\" -> \"%s\" [class=\"%s\"%s];" (esc (ref a)) (esc (ref b))
                (str/join " " classes) (if open? " penwidth=2" "")))
      ["}"]))))

;; Launching

(defn- start-prompt [{:keys [key title url description branch]} philosophy-file]
  (str "Work on Linear issue " key ": " title "\n" url "\n\n"
       (when-not (str/blank? description) (str description "\n\n"))
       "Before starting, read " philosophy-file " and follow its design principles.\n"
       "Use the git branch `" branch "`: switch to it if it exists, otherwise create it from the up-to-date default branch. "
       "Check for uncommitted changes first and ask me before touching them."))

(defn repo-plan
  "Plain claude, no prompt, in the project's main checkout."
  [dir]
  (if dir
    {:dir dir :argv ["claude"]}
    {:error "No local checkout found for this project"}))

(def ^:private pr-commands {"review" "/simpler-review" "explain" "/grok"})

(defn launch-plan
  "What to run for a menu action, or {:error ...}. Only acts on data already in the model,
  so nothing from the request reaches the command line except by lookup."
  [node verb session-id {:keys [philosophy-file new-session-id]}]
  (let [pr-url (get-in node [:pr :url])
        dir (:repo-dir node)
        fresh (fn [label argv] {:dir dir :session-id new-session-id
                                :argv (into ["claude" "--session-id" new-session-id "--name" (str (:key node) " " label)] argv)})]
    (cond
      (nil? node) {:error "Unknown ticket"}
      (= verb "resume") (if-let [s (first (filter #(= session-id (:id %)) (:sessions node)))]
                          {:dir (:cwd s) :argv ["claude" "--resume" (:id s)]}
                          {:error "Unknown session"})
      (nil? dir) {:error (str "No local checkout found for " (:key node))}
      (= verb "start") (if (and (= :issue (:kind node)) (:branch node))
                         (fresh "work" [(start-prompt node philosophy-file)])
                         {:error "Only Linear issues can be started"})
      (pr-commands verb) (if pr-url
                           (fresh verb [(str (pr-commands verb) " " pr-url)])
                           {:error (str "No PR to " verb)})
      :else {:error "Unknown action"})))

(defn sh-quote [s]
  (str "'" (str/replace s "'" "'\\''") "'"))

;; A login shell so PATH matches an interactive terminal; the cd happens inside it
;; because shell profiles may change directory on startup.
(defn login-shell-argv [shell {:keys [dir argv]}]
  (into [shell "-lic" "cd \"$1\" || exit 1; shift; exec \"$@\"" "sh" dir] argv))

(def ^:private ghostty-applescript
  ["on run argv"
   "tell application \"Ghostty\""
   "set cfg to new surface configuration"
   "set initial working directory of cfg to item 1 of argv"
   "set command of cfg to item 2 of argv"
   "new window with configuration cfg"
   "activate"
   "end tell"
   "end run"])

(defn terminal-argv
  "Command that opens `plan` in a new window of the running Ghostty: via AppleScript on macOS,
  through the single-instance GTK app elsewhere."
  [os shell plan]
  (let [inner (login-shell-argv shell plan)]
    (if (= os :mac)
      (-> ["osascript"]
          (into (mapcat (fn [line] ["-e" line]) ghostty-applescript))
          (into [(:dir plan) (str/join " " (map sh-quote inner))]))
      (into ["ghostty" (str "--working-directory=" (:dir plan)) "-e"] inner))))
