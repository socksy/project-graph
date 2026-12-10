(ns datalog-test
  (:require ["node:assert/strict" :as assert]
            ["./datalog.mjs" :as d]))

(def failures (atom 0))

(defn check [name f]
  (try (f) (println "ok  " name)
       (catch :default e (swap! failures inc) (println "FAIL" name "-" (.-message e)))))

(defn same [actual expected]
  (assert/deepEqual (sort (map js/JSON.stringify actual)) (sort (map js/JSON.stringify expected))))

(def rules
  '[[(ticket-done ?t) [?t :ticket/state :done]]
    [(ticket-done ?t) [?t :ticket/pr ?p] [?p :pr/state :merged]]
    [(request-under-way ?r) [?r :request/kind _] (not [?r :request/session _])]
    [(within ?a ?b) [?a :part-of ?b]]
    [(within ?a ?c) [?a :part-of ?b] (within ?b ?c)]
    [(upstream ?t ?u) [?u :ticket/blocks ?t]]
    [(upstream ?t ?u) [?m :ticket/blocks ?t] (upstream ?m ?u)]
    [(ring-items ?k) [:keyboard :keys/typed ?ks] [(count ?ks) ?n] [(> ?n 0)] [(last ?ks) ?k]]
    [(card ?t ?state) [?t :ticket/state ?state]]])

(defn db [] (d/create {:schema {:many #{"ticket/blocks"}} :rules rules :fns {"count" count "last" last}}))

(defn facts [& vs] (mapv (fn [[e a v]] {:e e :a a :v v}) vs))

(check "a newer fact replaces the current value"
  #(let [x (db)]
     (d/transact! x (facts ["T1" "ticket/state" "todo"] ["T1" "ticket/state" "done"]))
     (assert/equal (d/current x "T1" "ticket/state") "done")
     (same (d/q x '[?t] '[[?t :ticket/state :todo]]) [])
     (assert/equal (.-length (:log x)) 2)))

(check "alternatives: done in Linear, or its PR merged"
  #(let [x (db)]
     (d/transact! x (facts ["T1" "ticket/state" "done"]
                           ["T2" "ticket/state" "review"] ["T2" "ticket/pr" "P2"] ["P2" "pr/state" "merged"]
                           ["T3" "ticket/state" "review"] ["T3" "ticket/pr" "P3"] ["P3" "pr/state" "open"]))
     (same (:tuples (d/relation x "ticket-done")) [["T1"] ["T2"]])))

(check "not: a request with no session is under way"
  #(let [x (db)]
     (d/transact! x (facts ["R1" "request/kind" "review"] ["R2" "request/kind" "explain"] ["R2" "request/session" "S"]))
     (same (:tuples (d/relation x "request-under-way")) [["R1"]])
     (d/transact! x (facts ["R1" "request/session" "S1"]))
     (same (:tuples (d/relation x "request-under-way")) [])))

(check "recursion: sessions within devices within users within teams"
  #(let [x (db)]
     (d/transact! x (facts ["session" "part-of" "device"] ["device" "part-of" "ben"] ["ben" "part-of" "eng"]))
     (same (d/q x '[?b] '[(within "session" ?b)]) [["device"] ["ben"] ["eng"]])))

(check "many values: blockers, followed transitively"
  #(let [x (db)]
     (d/transact! x (facts ["A" "ticket/blocks" ["B"]] ["B" "ticket/blocks" ["C" "D"]]))
     (same (d/q x '[?u] '[(upstream "D" ?u)]) [["B"] ["A"]])
     (d/transact! x (facts ["B" "ticket/blocks" ["C"]]))
     (same (d/q x '[?u] '[(upstream "D" ?u)]) [])))

(check "negating your own recursion is refused"
  #(assert/throws (fn [] (d/create {:rules '[[(p ?x) [?x :a _] (not (p ?x))]]})) #"negates"))

(check "calling an undefined rule is refused"
  #(assert/throws (fn [] (d/create {:rules '[[(p ?x) (q ?x)]]})) #"no definition"))

(check "a not that uses a variable bound only after it is refused"
  #(assert/throws (fn [] (d/create {:rules '[[(p ?x) (not [?y :a ?x]) [?x :b ?y]]]})) #"bind \?y before"))

(check "nested nots: tickets with no open blocker"
  #(let [x (d/create {:rules '[[(unblocked ?t) [?t :ticket/state _]
                                (not [?b :blocks ?t] (not [?b :ticket/state :done]))]]})]
     (d/transact! x (facts ["A" "ticket/state" "todo"] ["B" "ticket/state" "todo"] ["C" "ticket/state" "done"]
                           ["B" "blocks" "A"] ["C" "blocks" "B"]))
     (same (:tuples (d/relation x "unblocked")) [["B"] ["C"]])
     (d/transact! x (facts ["B" "ticket/state" "done"]))
     (same (:tuples (d/relation x "unblocked")) [["A"] ["B"] ["C"]])))

(check "mutual recursion: even and odd steps along a chain"
  #(let [x (d/create {:rules '[[(even ?n) [?n :start true]]
                               [(even ?n) [?m :next ?n] (odd ?m)]
                               [(odd ?n) [?m :next ?n] (even ?m)]]})]
     (d/transact! x (facts ["0" "start" true] ["0" "next" "1"] ["1" "next" "2"] ["2" "next" "3"]))
     (same (:tuples (d/relation x "even")) [["0"] ["2"]])
     (same (:tuples (d/relation x "odd")) [["1"] ["3"]])))

(check "get-else reads an attribute that may be missing, and still counts as read"
  #(let [x (d/create {:rules '[[(owner ?t ?o) [?t :ticket/state _] [(get-else ?t :ticket/assignee "nobody") ?o]]]})
         seen (atom [])]
     (d/transact! x (facts ["T1" "ticket/state" "todo"]))
     (d/observe! x "owner" (fn [ts] (swap! seen conj ts)))
     (d/transact! x (facts ["T1" "ticket/assignee" "ben"]))
     (same (last @seen) [["T1" "ben"]])
     (assert/equal (count @seen) 2)))

(check "observers run only when what they read changes"
  #(let [x (db) ring (atom []) done (atom [])]
     (d/observe! x "ring-items" (fn [ts] (swap! ring conj ts)))
     (d/observe! x "ticket-done" (fn [ts] (swap! done conj ts)))
     (d/transact! x (facts ["keyboard" "keys/typed" ["SPC"]]))
     (d/transact! x (facts ["keyboard" "keys/typed" ["SPC" "a"]]))
     (d/transact! x (facts ["T9" "ticket/assignee" "ben"]))
     (assert/equal (count @ring) 3)
     (assert/equal (count @done) 1)))

(check "a fact that repeats the current value triggers nothing"
  #(let [x (db) calls (atom 0)]
     (d/transact! x (facts ["T1" "ticket/state" "todo"]))
     (d/observe! x "card" (fn [_] (swap! calls inc)))
     (assert/equal (.-size (d/transact! x (facts ["T1" "ticket/state" "todo"]))) 0)
     (assert/equal @calls 1)))

(check "an observer of one ticket ignores changes to others"
  #(let [x (db) t1 (atom 0)]
     (d/transact! x (facts ["T1" "ticket/state" "todo"] ["T2" "ticket/state" "todo"]))
     (d/observe! x "card" "T1" (fn [_] (swap! t1 inc)))
     (d/transact! x (facts ["T2" "ticket/state" "done"]))
     (d/transact! x (facts ["T1" "ticket/state" "done"]))
     (assert/equal @t1 2)))

(check "speed: 500 tickets"
  #(let [x (db) n 500 ring (atom 0) cards (atom 0)]
     (d/transact! x (mapcat (fn [i] (facts [(str "T" i) "ticket/state" "todo"]
                                           [(str "T" i) "ticket/pr" (str "P" i)]
                                           [(str "P" i) "pr/state" "open"]
                                           [(str "T" i) "ticket/blocks" [(str "T" (inc i))]]))
                            (range n)))
     (d/observe! x "ring-items" (fn [_] (swap! ring inc)))
     (d/observe! x "ticket-done" (fn [_] nil))
     (dotimes [i 50] (d/observe! x "card" (str "T" i) (fn [_] (swap! cards inc))))
     (let [t0 (js/performance.now)]
       (dotimes [i 1000] (d/transact! x (facts ["keyboard" "keys/typed" ["SPC" (str i)]])))
       (let [per-key (/ (- (js/performance.now) t0) 1000)
             t1 (js/performance.now)]
         (dotimes [i 20] (d/transact! x (facts [(str "P" i) "pr/state" "merged"])))
         (let [per-merge (/ (- (js/performance.now) t1) 20)]
           (println (str "      key press: " (.toFixed per-key 3) " ms, PR merged (500 tickets, 50 cards): "
                         (.toFixed per-merge 2) " ms"))
           (assert/ok (< per-key 0.5) "a key press should cost well under a frame")
           (assert/ok (< per-merge 16) "a PR merging should fit in a frame"))))))

(when (pos? @failures) (js/process.exit 1))
