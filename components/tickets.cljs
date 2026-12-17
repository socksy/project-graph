;; Tickets: the shape of project and ticket data, whichever tracker it comes from, what the viewed
;; project's board shows, and pure functions that turn it into tickets, lanes, progress and labels
;; for the views. A source such as linear.cljs writes these attributes:
;;
;;   project/name, url, started, target (dates), source (which source polls it),
;;     mine (true for projects you take part in), rank (0 for the one to show first)
;;   milestone/name, project, order, target
;;   ticket/title, url, branch, status (todo, progress, review, done or canceled), state-name,
;;     assignee, mine, project, milestone, parent, blocks (the tickets it blocks), links,
;;     source-id (the tracker's own id), description, created, updated, completed
;;
;; Other components add to the board by defining these relations; each is optional:
;;   pr-row         ?url ?number ?title ?state ?checks ?created ?merged ?closed ?head ?author ?repo
;;   ticket-pr      ?ticket ?url ?number ?state
;;   review-request ?url             (PRs waiting on your review)
;;   session-row    ?ticket ?session ?end ?title ?branch ?agent
;;   ticket-task    ?ticket ?url     (a task tracking the ticket)
(ns tickets)

(def schema
  (merge (into {} (map (fn [a] [a {:audience :user}])
                       ["project/name" "project/url" "project/started" "project/target" "project/source" "project/mine"
                        "project/rank" "milestone/name" "milestone/project" "milestone/order" "milestone/target"
                        "ticket/title" "ticket/url" "ticket/branch" "ticket/status" "ticket/state-name" "ticket/assignee"
                        "ticket/mine" "ticket/project" "ticket/milestone" "ticket/parent" "ticket/source-id"
                        "ticket/description" "ticket/created" "ticket/updated" "ticket/completed" "view/project"]))
         {"ticket/blocks" {:audience :user :many true}
          "ticket/links" {:audience :user :many true}}))

(def rules
  '[[(my-project ?p ?name ?rank) [?p :project/mine true] [?p :project/name ?name] [(get-else ?p :project/rank 99) ?rank]]
    ;; The project chosen in the page, or else the one to show first
    [(viewed-project ?p) [view :view/project ?p]]
    [(viewed-project ?p) (not [view :view/project _]) [?p :project/rank 0]]
    [(shown ?k) (viewed-project ?p) [?k :ticket/project ?p]]
    [(shown ?k) (viewed-project ?p) [?b :ticket/project ?p] [?k :ticket/blocks ?b]]
    [(ticket-row ?k ?title ?state ?owner ?mine ?milestone ?parent ?created ?updated ?completed ?url ?branch ?project)
     (shown ?k) [?k :ticket/title ?title] [?k :ticket/status ?state] [(not= ?state "canceled")]
     [(get-else ?k :ticket/assignee nil) ?owner] [(get-else ?k :ticket/mine false) ?mine]
     [(get-else ?k :ticket/milestone nil) ?milestone] [(get-else ?k :ticket/parent nil) ?parent]
     [(get-else ?k :ticket/created nil) ?created] [(get-else ?k :ticket/updated nil) ?updated]
     [(get-else ?k :ticket/completed nil) ?completed] [(get-else ?k :ticket/url nil) ?url]
     [(get-else ?k :ticket/branch nil) ?branch] [?k :ticket/project ?project]]
    [(block-edge ?a ?b) (shown ?a) (shown ?b) [?a :ticket/blocks ?b]]
    [(milestone-row ?m ?name ?order ?target) (viewed-project ?p) [?m :milestone/project ?p] [?m :milestone/name ?name]
     [(get-else ?m :milestone/order 0) ?order] [(get-else ?m :milestone/target nil) ?target]]
    [(project-row ?p ?name ?url ?started ?target) (viewed-project ?p) [?p :project/name ?name]
     [(get-else ?p :project/url nil) ?url] [(get-else ?p :project/started nil) ?started]
     [(get-else ?p :project/target nil) ?target]]])

;; What the board views watch. The last five come from optional components.
(def watched ["project-row" "milestone-row" "ticket-row" "block-edge" "pr-row" "ticket-pr" "review-request" "session-row" "ticket-task"])

;; The model

(def ^:private pr-rank {"open" 0 "draft" 0 "merged" 1})

(defn pick-pr
  "A ticket's PR among those linked to it: an open or draft one before a merged one before a closed
  one, and the newest of those."
  [prs] (first (sort-by #(- (get pr-rank (:state %) 2) (/ (:number %) 1e7)) prs)))

(defn most-used-repo
  "The repo with the most PRs, given the system's query function."
  [q] (first (last (sort-by second (frequencies (map second (q ["?u" "?r"] '[[?u :pr/repo ?r]])))))))

(def ^:private day-ms 86400000)

(defn- mismatch [{:keys [kind state pr]}]
  (when (and pr (= "issue" kind))
    (cond (and (= "merged" (:state pr)) (not= "done" state)) "PR merged, ticket not done"
          (and (= "done" state) (contains? #{"open" "draft"} (:state pr))) "ticket done, PR still open")))

(defn model
  "Tickets, PRs waiting on your review, blocking edges, milestones and the words common to their
  titles, from the watched relations, in the shape the views use. now is epoch ms."
  [rows now]
  (let [[[pid pname purl started target]] (get rows "project-row")
        prs (into {} (map (fn [[u number title state checks created merged closed head author repo]]
                            [u {:url u :number number :title title :state state :checks checks :created created
                                :merged-at merged :closed-at closed :head head :author author :repo repo}])
                          (get rows "pr-row")))
        rr (set (map first (get rows "review-request")))
        pr-of (group-by first (get rows "ticket-pr"))
        sessions (group-by first (get rows "session-row"))
        tasks (into {} (map (fn [[k t]] [k t]) (get rows "ticket-task")))
        issues (for [[k title state owner mine milestone parent created updated completed url branch project]
                     (get rows "ticket-row")]
                 {:key k :kind "issue" :title title :state state :owner owner :mine? mine
                  :cluster (cond (not= project pid) "ext" milestone milestone :else "none")
                  :parent parent :created-at created :updated-at updated :completed-at completed :url url
                  :branch branch})
        keys (set (map :key issues))
        done? (set (keep #(when (= "done" (:state %)) (:key %)) issues))
        ;; Only edges between tickets on the board: a canceled ticket blocks nothing, and one done
        ;; ticket having blocked another is history.
        edges (vec (filter (fn [[a b]] (and (contains? keys a) (contains? keys b) (not (and (done? a) (done? b)))))
                           (get rows "block-edge")))
        attached (set (map second (get rows "ticket-pr")))
        review-nodes (for [u rr :let [pr (get prs u)] :when (and pr (not (contains? attached u)))]
                       {:key (str (:repo pr) "#" (:number pr)) :kind "pr" :title (:title pr) :url u :state "review"
                        :mine? false :owner (:author pr) :cluster "rr" :pr-urls [u]})
        blockers (reduce (fn [m [a b]] (update m b (fnil conj []) a)) {} edges)
        finish (fn [n]
                 (let [pr (if (= "pr" (:kind n))
                            (assoc (get prs (:url n)) :rr? true)
                            (some-> (pick-pr (keep #(get prs (second %)) (get pr-of (:key n))))
                                    (#(assoc % :rr? (contains? rr (:url %))))))
                       n (assoc n :pr pr)]
                   (assoc n
                          :sessions (vec (sort-by :end (map (fn [[_ s end title branch agent]] {:id s :end end :title title :branch branch :agent agent})
                                                            (get sessions (:key n)))))
                          :parent (when (contains? keys (:parent n)) (:parent n))
                          :stale? (boolean (and (:updated-at n) (not= "done" (:state n)) (< (js/Date.parse (:updated-at n)) (- now (* 7 day-ms)))))
                          :mismatch (mismatch n)
                          :todoist (get tasks (:key n))
                          :can-start (boolean (and (= "issue" (:kind n)) (:branch n))))))
        nodes (into {} (map (fn [n] [(:key n) (finish n)]) (concat issues review-nodes)))
        nodes (into {} (map (fn [[k n]] [k (assoc n :blocked-by (vec (remove #(= "done" (get-in nodes [% :state]))
                                                                               (get blockers k []))))])
                            nodes))
        used (set (map :cluster (vals nodes)))
        clusters (concat (for [[id name order target] (sort-by #(nth % 2) (get rows "milestone-row"))]
                           {:id id :name name :target target})
                         [{:id "none" :name "No milestone"}])]
    {:project {:id pid :name pname :url purl :started started :target target}
     :clusters (vec (filter #(contains? used (:id %)) clusters))
     :nodes nodes
     :edges edges
     :common (common-words (map :title (vals nodes)))}))

;; Lists of tickets

(def state-order {"progress" 0 "review" 1 "todo" 2 "done" 3})
(def state-names {"progress" "In progress" "review" "In review" "todo" "Todo" "done" "Done"})

(defn by-working-order [tickets]
  (sort-by #(+ (* 1e6 (get state-order (:state %) 9)) (js/parseInt (or (second (re-find #"-(\d+)$" (:key %))) 0)))
           tickets))

(defn mine
  "Your open tickets: ready to work on, blocked by something open, or in review and so waiting on
  others. And PRs waiting on your review."
  [{:keys [nodes]}]
  (let [open (by-working-order (filter #(and (:mine? %) (not= "done" (:state %))) (vals nodes)))
        to-do (remove #(= "review" (:state %)) open)]
    {:ready (vec (remove #(seq (:blocked-by %)) to-do))
     :blocked (vec (filter #(seq (:blocked-by %)) to-do))
     :in-review (vec (filter #(= "review" (:state %)) open))
     :reviews (vec (sort-by :key (filter #(get-in % [:pr :rr?]) (vals nodes))))}))

(defn- under-way [{:keys [state pr]}]
  (cond (= "draft" (:state pr)) "draft PR"
        (and (= "progress" state) (not= "open" (:state pr))) "in progress, no PR yet"))

(defn- downstream
  "How many tickets wait on k, directly or further along the chain."
  [edges k]
  (loop [seen #{} todo #{k}]
    (let [new (set (for [[a b] edges :when (and (contains? todo a) (not (contains? seen b)))] b))]
      (if (empty? new) (count seen) (recur (into seen new) new)))))

(defn- upstream
  "The open tickets that block k, directly or further back along the chain."
  [nodes k]
  (loop [seen #{} todo #{k}]
    (let [new (set (remove #(contains? seen %) (mapcat #(get-in nodes [% :blocked-by]) todo)))]
      (if (empty? new) seen (recur (into seen new) new)))))

(defn next-in
  "What to work on now in one milestone, each with :why. Your tickets in it already under way (a
  draft PR, or in progress without a PR), at most two, lowest in their stack first. Else your ready
  ticket there: tickets in a blocking chain before loose ones, the one that unblocks most first.
  Else what holds up your tickets there: at most two unblocked open tickets, from any milestone and
  anyone, that most of them wait on."
  [{:keys [nodes clusters edges]} {:keys [id] ms-name :name}]
  (let [num (fn [n] (js/parseInt (or (second (re-find #"-(\d+)$" (:key n))) 0)))
        mine (filter #(and (:mine? %) (= "issue" (:kind %)) (not= "done" (:state %)) (= id (:cluster %))) (vals nodes))
        going (keep #(when-let [why (under-way %)] (assoc % :why why)) mine)
        ready (filter #(and (= "todo" (:state %)) (empty? (:blocked-by %))) mine)]
    (cond
      (seq going) (vec (take 2 (sort-by (juxt #(count (:blocked-by %)) num) going)))
      (seq ready) (let [chained (set (flatten edges))
                        n (first (sort-by (juxt #(not (contains? chained (:key %))) #(- (downstream edges (:key %))) num) ready))
                        w (downstream edges (:key n))]
                    [(assoc n :why (str "next in " ms-name (when (pos? w) (str " · unblocks " w))))])
      :else (let [order (into {} (map-indexed (fn [i c] [(:id c) i]) clusters))
                  waiting (frequencies (mapcat #(upstream nodes (:key %)) (filter #(seq (:blocked-by %)) mine)))]
              (->> waiting
                   (filter (fn [[k _]] (empty? (get-in nodes [k :blocked-by]))))
                   (sort-by (fn [[k c]] [(- c) (get order (get-in nodes [k :cluster]) 999) (num (get nodes k))]))
                   (take 2)
                   (mapv (fn [[k c]] (assoc (get nodes k) :why (str "unblocks " c " of yours in " ms-name)))))))))

(defn next-up
  "What to work on now: the next tickets of the earliest milestone that has any."
  [m]
  (or (some #(seq (next-in m %)) (:clusters m)) []))

(defn section-tickets [{:keys [nodes]} cluster]
  (vec (by-working-order (filter #(= cluster (:cluster %)) (vals nodes)))))

(defn lanes [tickets]
  (let [by (group-by :state tickets)]
    (for [s ["progress" "review" "todo" "done"] :when (seq (get by s))] [s (get by s)])))

(defn split-related
  "Tickets in a blocking chain, and tickets standing alone."
  [{:keys [edges]} tickets]
  (let [related (set (flatten edges))]
    {:linked (vec (filter #(contains? related (:key %)) tickets))
     :loose (vec (remove #(contains? related (:key %)) tickets))}))

(defn groups
  "Linked tickets split into groups connected by blocking edges, each drawn as its own graph."
  [{:keys [edges]} linked]
  (let [inside (set (map :key linked))
        neighbours (reduce (fn [m [a b]] (-> m (update a (fnil conj []) b) (update b (fnil conj []) a)))
                           {} (filter (fn [[a b]] (and (contains? inside a) (contains? inside b))) edges))
        reach (fn [start] (loop [seen #{start} todo [start]]
                            (if (empty? todo) seen
                                (let [new (vec (remove #(contains? seen %) (get neighbours (last todo))))]
                                  (recur (into seen new) (into (vec (butlast todo)) new))))))]
    (->> linked
         (reduce (fn [gs {:keys [key]}] (if (some #(contains? % key) gs) gs (conj gs (reach key)))) [])
         (mapv (fn [g] (vec (filter #(contains? g (:key %)) linked)))))))

(defn- key-num [k] (js/parseInt (or (second (re-find #"-(\d+)$" k)) 0)))

(defn interest
  "How much a ticket asks for your attention, lowest first: to work on next, yours, someone
  else's, nobody's."
  [{:keys [next? mine? owner]}]
  (cond next? 0 mine? 1 owner 2 :else 3))

(defn families
  "Tickets split into families, two or more sharing a parent, and the rest. A parent among the
  tickets heads its family, as :head, and leaves the rest. Families with the tickets that most ask
  for attention come first, and in a family and the rest, so do those tickets."
  [tickets]
  (let [order (fn [ts] (vec (sort-by (juxt interest (comp key-num :key)) ts)))
        kids (into {} (filter (fn [[_ ks]] (> (count ks) 1)) (group-by :parent (filter :parent tickets))))
        heads (into {} (keep (fn [n] (when (contains? kids (:key n)) [(:key n) n])) tickets))]
    {:families (->> kids
                    (map (fn [[p ks]] {:parent p :head (get heads p) :kids (order ks)}))
                    (sort-by (fn [f] [(interest (first (:kids f))) (key-num (:parent f))]))
                    vec)
     :rest (order (remove #(or (contains? kids (:parent %)) (contains? heads (:key %))) tickets))}))

(defn related
  "The tickets related to k, as [label keys] groups in this order, leaving out empty ones: its
  parent, its siblings (the tickets sharing its parent), its children, the tickets blocking it and
  those it blocks."
  [{:keys [nodes edges]} k]
  (let [p (get-in nodes [k :parent])
        in-order (fn [ks] (vec (sort-by key-num ks)))
        kids (fn [x] (in-order (keep #(when (and x (= x (:parent %))) (:key %)) (vals nodes))))]
    (vec (filter #(seq (second %))
                 [["Parent" (if p [p] [])]
                  ["Siblings" (vec (remove #(= k %) (kids p)))]
                  ["Children" (kids k)]
                  ["Blocked by" (in-order (keep (fn [[a b]] (when (= b k) a)) edges))]
                  ["Blocks" (in-order (keep (fn [[a b]] (when (= a k) b)) edges))]]))))

;; Titles

(def ^:private stopwords
  (set (.split "a an the of for and or to with in on at by from into its it is are was were be been not no as that this whose than" " ")))

(def ^:private before-verb #{"is" "are" "was" "were" "be" "been"})

(defn- word [s] (.replace (.toLowerCase s) (js/RegExp. "[^a-z0-9']" "g") ""))

(defn common-words
  "Words in so many of the titles that they don't tell one ticket from another: in at least
  three, and in at least one in 25."
  [titles]
  (let [n (count titles)
        seen (frequencies (mapcat (fn [t] (distinct (map word (.split t (js/RegExp. "\\s+"))))) titles))]
    (set (keep (fn [[w c]] (when (and (seq w) (>= c (max 3 (* 0.04 n)))) w)) seen))))

(defn emphasis
  "A title as runs of [text bold?]. Bold are its verb (its first word, or the word after is or
  are) and words not in common, and a short word between two bold ones, so a phrase reads as one."
  [common title]
  (let [parts (vec (.split title (js/RegExp. "(\\s+)")))
        ws (vec (keep-indexed (fn [i p] (when (even? i) p)) parts))
        plain? (fn [w] (let [k (word w)] (or (empty? k) (contains? stopwords k) (contains? common k))))
        verb? (fn [i] (let [k (word (nth ws i))]
                        (and (seq k) (not (contains? stopwords k))
                             (or (zero? i) (contains? before-verb (word (nth ws (dec i))))))))
        own (vec (map-indexed (fn [i w] (or (verb? i) (not (plain? w)))) ws))
        bold (vec (map-indexed (fn [i b] (or b (and (contains? stopwords (word (nth ws i))) (get own (dec i)) (get own (inc i)))))
                               own))
        tokens (map-indexed (fn [i p] [p (if (even? i) (get bold (/ i 2)) (and (get bold (/ (dec i) 2)) (get bold (/ (inc i) 2))))]) parts)]
    (reduce (fn [runs [s b]]
              (if (and (seq runs) (= b (second (peek runs))))
                (conj (pop runs) [(str (first (peek runs)) s) b])
                (conj runs [s b])))
            [] (remove #(empty? (first %)) tokens))))

(defn- hash-of [s] (reduce (fn [h c] (bit-or 0 (+ (* h 31) (.charCodeAt c 0)))) 7 (str s)))

(defn glyph
  "A key as a 3 by 3 pattern, row by row, mirrored left to right and never empty, so a ticket can
  be told apart by its shape."
  [k]
  (let [h (js/Math.abs (hash-of k))
        bits (mapv (fn [i] (= 1 (bit-and (unsigned-bit-shift-right h (+ 3 i)) 1))) (range 6))
        cells (vec (for [r (range 3) c (range 3)] (nth bits (+ (* 2 r) (if (= c 1) 1 0)))))]
    (if (some true? cells) cells (assoc cells 4 true))))

(defn hue
  "A hue, 0 to 359, for a key."
  [k] (mod (js/Math.abs (hash-of k)) 360))

;; Progress

(defn- by? [ts date] (boolean (and ts (<= (.localeCompare (subs ts 0 10) date) 0))))

(defn stage-on
  "Where a ticket stood on a date (YYYY-MM-DD): nil before it existed, done once completed or its PR
  merged, review or draft while its PR was open, else open."
  [{:keys [created-at completed-at pr]} date]
  (cond (not (by? created-at date)) nil
        (or (by? completed-at date) (by? (:merged-at pr) date)) "done"
        (and pr (by? (:created pr) date) (not (by? (:closed-at pr) date))) (if (= "draft" (:state pr)) "draft" "review")
        :else "open"))

(defn- counts [tickets date]
  (merge {"done" 0 "review" 0 "draft" 0 "open" 0} (frequencies (keep #(stage-on % date) tickets))))

(defn- day [ms] (.slice (.toISOString (js/Date. ms)) 0 10))

(defn progress
  "Each week since the project started: tickets done, in review, in draft and open; the recent pace,
  when the rest would be done at it, and each milestone against its target."
  [{:keys [project clusters] :as m} now]
  (let [ids (set (map :id clusters))
        tickets (filter #(contains? ids (:cluster %)) (vals (:nodes m)))
        today (day now)
        start (or (some-> (:started project) (subs 0 10)) (first (sort (keep #(some-> (:created-at %) (subs 0 10)) tickets))))
        dates (when start
                (concat (take-while #(neg? (.localeCompare % today))
                                    (map #(day (+ (js/Date.parse start) (* % 7 day-ms))) (range)))
                        [today]))
        weeks (mapv #(assoc (counts tickets %) :date %) dates)
        recent (take-last 5 (map #(get % "done") weeks))
        pace (when (> (count recent) 1) (/ (- (last recent) (first recent)) (dec (count recent))))
        remaining (when (seq weeks) (- (count tickets) (get (last weeks) "done")))]
    {:weeks weeks
     :target (:target project)
     :pace pace
     :finish (when (and pace (pos? pace) remaining)
               (day (+ now (* day-ms (js/Math.ceil (* 7 (/ remaining pace)))))))
     :milestones (for [{:keys [id name target]} clusters
                       :let [ts (section-tickets m id)
                             c (counts ts today)
                             late (when (and target (< (get c "done") (count ts)) (neg? (.localeCompare target today)))
                                    (js/Math.round (/ (- (js/Date.parse today) (js/Date.parse target)) day-ms)))]]
                   {:id id :name name :done (get c "done") :review (get c "review") :draft (get c "draft")
                    :total (count ts) :target target :days-late late
                    :mine-open (count (filter #(and (:mine? %) (not= "done" (stage-on % today))) ts))})}))

;; Labels

(defn clip [s n] (if (> (count s) n) (str (subs s 0 (dec n)) "…") s))
(defn plural [n word] (str n " " word (when (not= 1 n) "s")))

(def ^:private months ["Jan" "Feb" "Mar" "Apr" "May" "Jun" "Jul" "Aug" "Sep" "Oct" "Nov" "Dec"])

(defn short-date [iso]
  (when-let [[_ m d] (re-find #"^\d{4}-(\d{2})-(\d{2})" (or iso ""))]
    (str (get months (dec (js/parseInt m))) " " (js/parseInt d))))

(defn- pr-status [{:keys [kind pr]}]
  (str (when (= "issue" kind) (str "#" (:number pr) " "))
       (if (:rr? pr) "wants your review"
           (:state pr))))

(defn subline
  "One line of facts about a ticket, or nil when there's nothing worth saying."
  [{:keys [mine? owner sessions pr parent mismatch] :as n}]
  (let [bits (cond-> []
               (and (not mine?) owner) (conj owner)
               parent (conj (str "part of " parent))
               (seq sessions) (conj (str (plural (count sessions) "session") ", last " (short-date (:end (last sessions)))))
               pr (conj (pr-status n))
               mismatch (conj mismatch))]
    (when (seq bits) (.join bits " · "))))

(defn blocked-line [{:keys [nodes]} {:keys [blocked-by]}]
  (when (seq blocked-by)
    (let [who (fn [k] (let [n (get nodes k)] (cond (:mine? n) "you" (:owner n) (:owner n) :else "unassigned")))]
      (str "blocked by " (.join (vec (map #(str % " (" (who %) ")") (take 2 blocked-by))) ", ")
           (when (> (count blocked-by) 2) (str " +" (- (count blocked-by) 2)))))))

(defn heading [{:keys [key kind pr]}] (if (= "pr" kind) (str "#" (:number pr)) key))

(defn ownership [{:keys [mine? owner]}] (cond mine? "mine" owner "theirs" :else "unassigned"))

(defn classes [{:keys [state pr] :as n}]
  (str "st-" state " " (ownership n) (when (:rr? pr) " rr") (when (:next? n) " next")))

(def component
  {:name "tickets"
   :commands {"open-ticket" {:run (fn [t ctx] [[:open (or (:url t) (first (first ((:q ctx) ["?u"] '[(viewed-project ?p) [?p :project/url ?u]]))))]])}
              "show-description" {:when some? :run (fn [_] [[:describe]])}
              "switch-project" {:run (fn [] (some-> (js/document.querySelector ".view-projects select") (.focus)) nil)}}
   :schema schema
   :rules rules
   :page
   {:views
    [{:name "projects" :slot "controls" :watch ["my-project" "viewed-project"]
      :render (fn [{mine "my-project" viewed "viewed-project"} ctx]
                [:select {:aria-label "Project"
                          :on-change (fn [e] ((:record! ctx) [{:e "view" :a "view/project" :v (.-value (.-target e))}]))}
                 (for [[p n] (sort-by #(nth % 2) mine)]
                   [:option {:value p :selected (= p (first (first viewed)))} n])])}]}})
