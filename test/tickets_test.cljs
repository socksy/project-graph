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

(defn- keys-of [ts] (mapv :key ts))

(check "tickets sharing a parent form a family; a lone child stays with the rest"
  #(let [m (board ["m1"] []
                  (ticket "T-1" :parent "P-1" :mine? false) (ticket "T-2" :parent "P-1" :mine? false)
                  (ticket "T-3" :parent "P-2") (ticket "T-4"))
         {:keys [families rest]} (t/families (vals (:nodes m)))]
     (assert/deepEqual (mapv (fn [f] [(:parent f) (some? (:head f)) (keys-of (:kids f))]) families) [["P-1" false ["T-1" "T-2"]]])
     (assert/deepEqual (keys-of rest) ["T-3" "T-4"])))

(check "a parent among the same tickets heads its family instead of standing in the rest"
  #(let [m (board ["m1"] [] (ticket "P-1") (ticket "T-1" :parent "P-1") (ticket "T-2" :parent "P-1") (ticket "T-3"))
         {:keys [families rest]} (t/families (vals (:nodes m)))]
     (assert/equal (:key (:head (first families))) "P-1")
     (assert/deepEqual (keys-of rest) ["T-3"])))

(check "families with yours come first; within one, next, then yours, then others', then nobody's"
  #(let [m (board ["m1"] []
                  (ticket "T-1" :parent "P-1" :mine? false) (ticket "T-2" :parent "P-1" :mine? false)
                  (ticket "T-3" :parent "P-2" :mine? false :owner nil) (ticket "T-4" :parent "P-2" :mine? false :owner "kim")
                  (ticket "T-5" :parent "P-2") (ticket "T-6" :parent "P-2" :next? true))
         {:keys [families]} (t/families (vals (:nodes m)))]
     (assert/deepEqual (mapv (fn [f] [(:parent f) (keys-of (:kids f))]) families)
                       [["P-2" ["T-6" "T-5" "T-4" "T-3"]] ["P-1" ["T-1" "T-2"]]])))

(defn- bold [runs] (vec (keep (fn [[s em?]] (when em? (.trim s))) runs)))

(check "a title's own words and its verb are bold, and a short word between two bold ones joins them"
  #(let [common (t/common-words (concat ["Sync Engine runs" "Sync Engine bundles" "Sync Engine notes"]
                                        ["Check Sync Engine formatting with prettier in CI"]))]
     (assert/deepEqual (bold (t/emphasis common "Check Sync Engine formatting with prettier in CI"))
                       ["Check" "formatting with prettier in CI"])))

(check "the verb after is or are is bold in a title that states a bug"
  #(assert/deepEqual (bold (t/emphasis #{"lines"} "Log lines are dropped for a run"))
                     ["Log" "dropped" "run"]))

(check "a verb is bold even when it's a common word"
  #(assert/deepEqual (bold (t/emphasis #{"run" "logs"} "Run logs through the runner")) ["Run" "through the runner"]))

(check "emphasis keeps every character of the title"
  #(let [title "A dead runner's instance record stays  healthy"]
     (assert/equal (apply str (map first (t/emphasis #{} title))) title)))

(check "a glyph is a mirrored 3 by 3 pattern, never empty, and the same for the same key"
  #(let [g (t/glyph "ABC-2919")]
     (assert/equal (count g) 9)
     (assert/ok (some true? g))
     (assert/deepEqual (mapv (fn [i] (nth g i)) [0 3 6]) (mapv (fn [i] (nth g i)) [2 5 8]))
     (assert/deepEqual g (t/glyph "ABC-2919"))
     (assert/notDeepEqual (mapv t/glyph ["ABC-2918" "ABC-2919" "ABC-2920" "ABC-2921"]) (repeat 4 g))))

(check "a ticket's related tickets: its parent, those sharing it, its children, its blockers and what it blocks"
  #(let [m (board ["m1"] [["T-9" "T-2"] ["T-2" "T-8"]]
                  (ticket "P-1") (ticket "T-2" :parent "P-1") (ticket "T-3" :parent "P-1") (ticket "T-1" :parent "P-1")
                  (ticket "C-1" :parent "T-2") (ticket "T-8") (ticket "T-9"))]
     (assert/deepEqual (t/related m "T-2")
                       [["Parent" ["P-1"]] ["Siblings" ["T-1" "T-3"]] ["Children" ["C-1"]] ["Blocked by" ["T-9"]] ["Blocks" ["T-8"]]])
     (assert/deepEqual (t/related m "T-8") [["Blocked by" ["T-2"]]])))

(when (pos? @failures) (js/process.exit 1))
