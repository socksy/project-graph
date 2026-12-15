(ns tickets-test
  (:require ["node:assert/strict" :as assert]
            ["./tickets.mjs" :as t]
            ["./datalog.mjs" :as d]))

(def failures (atom 0))

(defn check [name f]
  (try (f) (println "ok  " name)
       (catch :default e (swap! failures inc) (println "FAIL" name "-" (.-message e)))))

(defn ticket [key & {:as m}]
  (merge {:key key :kind "issue" :state "todo" :mine? true :cluster "m1" :blocked-by []} m))

(defn board [clusters edges & tickets]
  {:clusters (mapv (fn [id] {:id id :name (str "Milestone " id)}) clusters)
   :edges edges
   :nodes (into {} (map (fn [n] [(:key n) n]) tickets))})

(defn picked [m] (mapv (juxt :key :why) (t/next-up m)))

(check "draft PRs come before anything new, and failing CI alone doesn't count"
  #(assert/deepEqual
    (picked (board ["m1"] []
                   (ticket "T-1" :state "progress" :pr {:state "draft"})
                   (ticket "T-2" :state "review" :pr {:state "open" :checks "fail"})
                   (ticket "T-3" :state "review" :pr {:state "open" :checks "pass"})
                   (ticket "T-4")))
    [["T-1" "draft PR"]]))

(check "in progress without a PR counts as under way"
  #(assert/deepEqual (picked (board ["m1"] [] (ticket "T-1" :state "progress") (ticket "T-2")))
                     [["T-1" "in progress, no PR yet"]]))

(check "under way: earlier milestone first, then lower in the stack, at most two"
  #(assert/deepEqual
    (picked (board ["m1" "m2"] [["T-2" "T-3"]]
                   (ticket "T-1" :cluster "m2" :pr {:state "draft"})
                   (ticket "T-3" :pr {:state "draft"} :blocked-by ["T-2"])
                   (ticket "T-2" :pr {:state "draft"})))
    [["T-2" "draft PR"] ["T-3" "draft PR"]]))

(check "nothing under way: the earliest milestone's ready ticket, chained before loose"
  #(assert/deepEqual
    (picked (board ["m1" "m2"] [["T-5" "T-6"] ["T-6" "T-7"]]
                   (ticket "T-1" :cluster "m2")
                   (ticket "T-2" :state "review" :pr {:state "open"})
                   (ticket "T-3")
                   (ticket "T-4" :blocked-by ["T-9"])
                   (ticket "T-5")
                   (ticket "T-6" :mine? false)
                   (ticket "T-7" :mine? false)))
    [["T-5" "next in Milestone m1 · unblocks 2"]]))

(check "someone else's tickets and done tickets are never picked"
  #(assert/deepEqual
    (picked (board ["m1"] []
                   (ticket "T-1" :mine? false :pr {:state "draft"})
                   (ticket "T-2" :state "done" :pr {:state "draft"})))
    []))

(check "a milestone with nothing of yours to pick up marks what blocks your tickets in it, before later milestones"
  #(assert/deepEqual
    (picked (board ["m1" "m2"] [["T-1" "T-2"] ["T-3" "T-4"] ["T-3" "T-6"] ["T-7" "T-8"]]
                   (ticket "T-1" :state "progress" :pr {:state "open"})
                   (ticket "T-2" :blocked-by ["T-1"])
                   (ticket "T-3" :mine? false :cluster "m2")
                   (ticket "T-4" :blocked-by ["T-3"])
                   (ticket "T-6" :blocked-by ["T-3"])
                   (ticket "T-7" :state "done")
                   (ticket "T-8" :mine? false :blocked-by [])
                   (ticket "T-5" :cluster "m2")))
    [["T-3" "unblocks 2 of yours in Milestone m1"] ["T-1" "unblocks 1 of yours in Milestone m1"]]))

(check "every milestone has its own next"
  #(assert/deepEqual
    (let [m (board ["m1" "m2"] [["T-1" "T-2"]]
                   (ticket "T-1" :mine? false)
                   (ticket "T-2" :blocked-by ["T-1"])
                   (ticket "T-5" :cluster "m2"))]
      (mapv (fn [c] (mapv :key (t/next-in m c))) (:clusters m)))
    [["T-1"] ["T-5"]]))

(check "an edge between two done tickets doesn't count, so they aren't drawn as a graph"
  #(let [row (fn [k state] [k (str "Title " k) state nil true "m1" nil nil nil nil nil nil "p"])
         m (t/model {"project-row" [["p" "Project" nil nil nil]]
                     "milestone-row" [["m1" "Milestone" 0 nil]]
                     "ticket-row" [(row "T-1" "done") (row "T-2" "done") (row "T-3" "done") (row "T-4" "todo")]
                     "block-edge" [["T-1" "T-2"] ["T-3" "T-4"]]}
                    0)]
     (assert/deepEqual (:edges m) [["T-3" "T-4"]])))

(check "the most used repo is the one with the most PRs"
  #(let [x (d/create {})]
     (d/transact! x (mapv (fn [[e v]] {:e e :a "pr/repo" :v v})
                          [["P1" "org/monorepo"] ["P2" "org/monorepo"] ["P3" "org/monorepo"] ["P4" "org/infrastructure"]]))
     (assert/equal (t/most-used-repo (fn [find clauses] (d/q x find clauses))) "org/monorepo")))

(when (pos? @failures) (js/process.exit 1))
