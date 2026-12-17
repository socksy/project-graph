(ns claude-test
  (:require ["node:assert/strict" :as assert]
            ["node:fs" :as fs]
            ["node:os" :as os]
            ["node:path" :as path]))

(def failures (atom 0))

(defn ^:async check [name f]
  (try (js-await (f)) (println "ok  " name)
       (catch :default e (swap! failures inc) (println "FAIL" name "-" (.-message e)))))

(defn transcript [cwd] (str "{\"cwd\":\"" cwd "\",\"timestamp\":\"2026-12-16T10:00:00Z\"}\n"))

(.then
 (check "a transcript it cannot read is skipped, and the others still count"
        ^:async (fn []
          (let [home (.mkdtempSync fs (.join path (.tmpdir os) "claude-test-"))
                projects (.join path home ".claude" "projects")
                ok (.join path projects "-mine" "readable.jsonl")
                locked (.join path projects "-root" "locked.jsonl")
                _ (do (.mkdirSync fs (.dirname path ok) #js {:recursive true})
                      (.mkdirSync fs (.dirname path locked) #js {:recursive true})
                      (.writeFileSync fs ok (transcript "/mine"))
                      (.writeFileSync fs locked (transcript "/root"))
                      (.chmodSync fs locked 0)
                      (set! (.-HOME js/process.env) home))
                claude (js-await (js/import "./components/claude.mjs"))
                poll (:poll (first (get-in (.-component claude) [:server :sources])))
                result (js-await (poll {:setting (fn [k] (get {"session-days" 60} k))}))
                ids (set (map :e (:facts result)))]
            (assert/ok (contains? ids "readable") (str "facts were for " (vec ids)))
            (assert/ok (not (contains? ids "locked"))))))
 (fn [] (when (pos? @failures) (js/process.exit 1))))
