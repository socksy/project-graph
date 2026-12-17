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

(check "what a setting would be without the app's value: the config file's, else its default"
  #(let [facts {["settings" "setting/inbox-name"] "Home"}
         current (fn [e a] (get facts [e a]))]
     (assert/equal (system/setting-default components {} current "inbox-name") "Inbox")
     (assert/equal (system/setting-default components {"inbox-name" "Work"} current "inbox-name") "Work")))

(check "a default can depend on other settings: Todoist is on once its key is set"
  #(do (assert/equal ((lookup {} {}) "todoist") false)
       (assert/equal ((lookup {} {["settings" "setting/todoist-key"] "file"}) "todoist") true)
       (assert/equal ((lookup {} {["settings" "setting/todoist-key"] "file"
                                  ["settings" "setting/todoist"] false}) "todoist") false)))

(check "a component is on unless its toggle is off; one without a toggle is always on"
  #(let [on? (system/on-lookup components (lookup {} {}))]
     (assert/equal (on? "todoist") false)
     (assert/equal (on? "linear") true)))

(when (pos? @failures) (js/process.exit 1))
