(ns system-test
  (:require ["node:assert/strict" :as assert]
            ["./platform/system.mjs" :as system]))

(def failures (atom 0))

(defn check [name f]
  (try (f) (println "ok  " name)
       (catch :default e (swap! failures inc) (println "FAIL" name "-" (.-message e)))))

(check "a source runs often for a while after it was asked to, until it's done, and slowly otherwise"
  #(let [now 1000000000
         pace (fn [asked-at] {:fast 2 :slow 30 :for 600 :asked-at asked-at})]
     (assert/equal (system/run-every (pace []) now (fn [] false)) 30)
     (assert/equal (system/run-every (pace [(- now 5000)]) now (fn [] false)) 2)
     (assert/equal (system/run-every (pace [(- now 5000)]) now (fn [] true)) 30)
     (assert/equal (system/run-every (pace [(- now 700000)]) now (fn [] false)) 30)))

(check "what each source's scopes last held is kept apart by source, and a fact set to nil is gone"
  #(assert/deepEqual (system/seen-by-source [{:e "s1" :a "session/cwd" :v "/a" :scope "sessions" :from "claude-sessions"}
                                             {:e "s2" :a "session/cwd" :v "/b" :scope "sessions" :from "claude-sessions"}
                                             {:e "s2" :a "session/cwd" :v nil :scope "sessions" :from "claude-sessions"}
                                             {:e "c1" :a "session/cwd" :v "/c" :scope "codex-sessions" :from "codex-sessions"}
                                             {:e "view" :a "view/project" :v "p" :from "page"}])
                     {"claude-sessions" {"sessions" #{(js/JSON.stringify ["s1" "session/cwd"])}}
                      "codex-sessions" {"codex-sessions" #{(js/JSON.stringify ["c1" "session/cwd"])}}}))

(when (pos? @failures) (js/process.exit 1))
