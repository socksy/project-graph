;; Shows what went wrong with any source's last poll, until a poll succeeds.
(ns sources)

(def component
  {:name "sources"
   :schema {"source/error" {:audience :user}}
   :rules '[[(source-error ?s ?message) [?s :source/error ?message]]]
   :page {:views [{:name "source-errors" :slot "header" :watch "source-error"
                   :render (fn [tuples _] (for [[s m] (sort-by first tuples)] [:p {:class "warn"} (str s ": " m)]))}]}
   :css ".warn{color:#b3261e;margin:4px 0}"})
