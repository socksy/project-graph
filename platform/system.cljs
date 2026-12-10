;; A system is a set of components combined: their schemas, rules and functions merged into one
;; database. Used the same way on the server and in the page.
;;
;; A component is a map:
;;   :name     what it is called
;;   :schema   {"attribute" {:audience :session|:user, :many true}}. :session facts stay in the page
;;             that made them; :user facts are kept by the server and sent to every page.
;;             Attributes a component does not declare are :session.
;;   :rules    Datalog rules (see datalog.cljs)
;;   :fns      functions the rules call by name
;;   :server   {:sources [...] :observers [...]}, run by the server
;;   :page     {:sources [...] :observers [...] :views [...]}, run in the page
;;   :css      a string of CSS for the page
;;
;; A source is {:name, :every seconds, :watch "rule", :poll (fn [ctx] promise-of {:scope s :facts [...]})}
;; (polled every so often, and at once when the watched rule gains a tuple) or, in
;; the page, {:name, :start (fn [ctx])}. A poll returns everything it currently sees for its scope:
;; the system records only what changed, and that what it saw before in that scope and no longer
;; sees has gone.
;; An observer is {:watch "rule", :added (fn [tuple ctx])}: called for each tuple that appears.
;; A view is {:slot "main", :watch "rule" or ["rule" ...], :render (fn [tuples ctx] hiccup)}.
(ns system
  (:require ["./datalog.mjs" :as d]))

(defn combine
  "One database for all the components."
  [components]
  (let [schema (apply merge (map :schema components))]
    {:schema schema
     :components components
     :db (d/create {:schema {:many (keep (fn [[a s]] (when (:many s) a)) schema)}
                    :rules (vec (mapcat :rules components))
                    :fns (apply merge (map :fns components))})}))

(defn shared?
  "Whether facts with this attribute are kept by the server and sent to every page."
  [system a]
  (= "user" (get-in system [:schema a :audience])))

(defn all-facts
  "Every current value, as facts."
  [db]
  (let [out #js []]
    (doseq [[e attrs] (:eav db)
            [a v] attrs]
      (.push out {:e e :a a :v v}))
    out))

(defn watch!
  "Calls added with each tuple of a rule that was not there before, from now on."
  [db rule added]
  (let [seen (atom nil)]
    (d/observe! db rule
                (fn [tuples]
                  (let [before @seen
                        now (set (map #(js/JSON.stringify %) tuples))]
                    (reset! seen now)
                    (when before
                      (doseq [t tuples]
                        (when-not (contains? before (js/JSON.stringify t)) (added t)))))))))

(defn diff-scope
  "Facts that record a source's new view of its scope: what changed, plus nil for every entity
  and attribute it saw last time and no longer sees."
  [before facts]
  (let [now (set (map (fn [{:keys [e a]}] (js/JSON.stringify [e a])) facts))
        gone (keep (fn [ea] (when-not (contains? now ea)
                              (let [[e a] (js/JSON.parse ea)] {:e e :a a :v nil})))
                   (or before []))]
    {:facts (concat facts gone)
     :seen now}))
