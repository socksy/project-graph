;; Shows what went wrong with any source's last poll, until a poll succeeds.
(ns sources)

(def component
  {:name "sources"
   :schema {"source/error" {:audience :user}}
   :rules '[[(source-error ?s ?message) [?s :source/error ?message]]]
   :page {:views [{:name "source-errors" :slot "controls" :watch "source-error"
                   :render (fn [tuples _] (for [[s m] (sort-by first tuples)]
                                            [:p {:class "source-error"} [:b (str "Couldn't update from " s)] " " m]))}]}
   :css ".view-source-errors{flex-basis:100%;order:9;display:grid;gap:6px}.view-source-errors:empty{display:none}
.source-error{margin:0;padding:6px 12px;border-radius:8px;border:1px solid var(--critical);background:color-mix(in oklch,var(--critical) 12%,var(--node));color:var(--ink);font-size:13px}"})
