(ns settings-test
  (:require ["node:assert/strict" :as assert]
            ["./components/settings.mjs" :as settings]
            ["./platform/system.mjs" :as system]))

(def failures (atom 0))

(defn check [name f]
  (try (f) (println "ok  " name)
       (catch :default e (swap! failures inc) (println "FAIL" name "-" (.-message e)))))

(check "repos are read from key = value lines, skipping incomplete ones"
  #(assert/deepEqual (settings/parse-pairs "acme/app = /src/app\n\n  a/b=/x/y  \njunk\nc/d =\n")
                     {"acme/app" "/src/app" "a/b" "/x/y"}))

(check "repos are shown as the lines they are read from"
  #(assert/deepEqual (settings/parse-pairs (settings/pairs-text {"a/b" "/x" "c/d" "/y"})) {"a/b" "/x" "c/d" "/y"}))

(def components
  [{:name "todoist" :enabled-by "todoist"
    :settings [{:key "todoist" :type :toggle :default (fn [setting] (some? (setting "todoist-key")))}
               {:key "todoist-key" :type :secret}
               {:key "inbox-name" :type :text :default "Inbox"}]}
   {:name "linear"}])

(defn- lookup [config facts]
  (system/setting-lookup components config (fn [e a] (get facts [e a]))))

(check "a setting made in the app wins over the config file, which wins over the default"
  #(do (assert/equal ((lookup {} {}) "inbox-name") "Inbox")
       (assert/equal ((lookup {"inbox-name" "Work"} {}) "inbox-name") "Work")
       (assert/equal ((lookup {"inbox-name" "Work"} {["settings" "setting/inbox-name"] "Home"}) "inbox-name") "Home")))

(check "a default can depend on other settings: Todoist is on once its key is set"
  #(do (assert/equal ((lookup {} {}) "todoist") false)
       (assert/equal ((lookup {} {["settings" "setting/todoist-key"] "file"}) "todoist") true)
       (assert/equal ((lookup {} {["settings" "setting/todoist-key"] "file"
                                  ["settings" "setting/todoist"] false}) "todoist") false)))

(check "a component is on unless its toggle is off; one without a toggle is always on"
  #(let [on? (system/on-lookup components (lookup {} {}))]
     (assert/equal (on? "todoist") false)
     (assert/equal (on? "linear") true)))

(check "a source runs often for a while after it was asked to, until it's done, and slowly otherwise"
  #(let [now 1000000000
         pace {:fast 2 :slow 30 :for-ms 600000}]
     (assert/equal (system/run-every pace now [] (fn [] false)) 30)
     (assert/equal (system/run-every pace now [(- now 5000)] (fn [] false)) 2)
     (assert/equal (system/run-every pace now [(- now 5000)] (fn [] true)) 30)
     (assert/equal (system/run-every pace now [(- now 700000)] (fn [] false)) 30)))

(check "scopes belong to the source that last wrote them"
  #(assert/deepEqual (system/scope-owners [{:scope "sessions" :from "claude-sessions"} {:from "page"}
                                           {:scope "codex-sessions" :from "codex-sessions"}])
                     {"sessions" "claude-sessions" "codex-sessions" "codex-sessions"}))

(when (pos? @failures) (js/process.exit 1))
