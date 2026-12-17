(ns tutorial-test
  (:require ["node:assert/strict" :as assert]
            ["./components/tutorial.mjs" :as tutorial]))

(def failures (atom 0))

(defn check [name f]
  (try (f) (println "ok  " name)
       (catch :default e (swap! failures inc) (println "FAIL" name "-" (.-message e)))))

(def steps [{:id "key"} {:id "project"} {:id "click"} {:id "end"}])

(check "the tour skips every step already done, such as a key set before it started"
  #(assert/equal (tutorial/advance steps 0 (fn [s] (contains? #{"key" "project"} (:id s))) (constantly false)) 2))

(check "the tour waits on a step not yet done"
  #(assert/equal (tutorial/advance steps 1 (constantly false) (constantly false)) 1))

(check "the tour stops at its last step"
  #(assert/equal (tutorial/advance steps 0 (constantly true) (constantly false)) 3))

(check "the tour goes back a step when what the step needs has gone, such as a closed menu"
  #(assert/equal (tutorial/advance steps 2 (constantly false) (fn [s] (= "click" (:id s)))) 1))

(check "a step that's done moves on even if what it needed has gone"
  #(assert/equal (tutorial/advance steps 2 (fn [s] (= "click" (:id s))) (constantly true)) 3))

(check "Next passes a step whose need has gone, but never the last"
  #(do (assert/equal (tutorial/skip steps 1 (fn [s] (= "click" (:id s)))) 3)
       (assert/equal (tutorial/skip steps 2 (constantly true)) 3)))

(check "Back passes a step whose need has gone, but never before where the tour started"
  #(do (assert/equal (tutorial/back steps 3 0 (fn [s] (= "click" (:id s)))) 1)
       (assert/equal (tutorial/back steps 3 2 (constantly true)) 2)))

(def window [1000 800])

(check "the callout goes below what it points at when there is room"
  #(assert/deepEqual (apply tutorial/place {:left 100 :top 50 :right 200 :bottom 80} 300 100 window) [12 92]))

(check "the callout goes above when below would leave the window"
  #(assert/deepEqual (apply tutorial/place {:left 400 :top 600 :right 600 :bottom 750} 300 100 window) [350 488]))

(check "the callout goes beside something too tall to go above or below"
  #(assert/deepEqual (apply tutorial/place {:left 600 :top 0 :right 1000 :bottom 800} 300 100 window) [288 350]))

(check "a callout can be kept to one side, such as left of the settings panel"
  #(assert/deepEqual (tutorial/place {:left 800 :top 100 :right 1000 :bottom 130} 300 100 1000 800 ["left"]) [488 65]))

(check "no place is found when nothing fits"
  #(assert/ok (nil? (apply tutorial/place {:left 0 :top 0 :right 1000 :bottom 800} 300 100 window))))

(when (pos? @failures) (js/process.exit 1))
