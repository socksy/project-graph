;; The page: loads the components, keeps the database in step with the server, shares the page's
;; facts the server keeps, and runs the components' page sources, observers and views.
(ns page
  (:require ["./datalog.mjs" :as d]
            ["./system.mjs" :as system]
            ["./html.mjs" :as html]))

(defn- share! [token facts]
  (when (seq facts)
    (js/fetch "/facts" #js {:method "POST" :headers #js {"Content-Type" "application/json"}
                            :body (js/JSON.stringify {:token token :facts facts})})))

(defn- mount!
  "A view: an element in its slot, redrawn whenever its rule's tuples change."
  [db ctx {:keys [name slot watch render]}]
  (let [el (js/document.createElement "div")]
    (set! (.-className el) (str "view view-" name))
    (.append (js/document.getElementById (str "slot-" (or slot "main"))) el)
    (d/observe! db watch (fn [tuples] (html/render! el (render tuples ctx))))))

(defn ^:async start [{:keys [token components]}]
  (let [modules (js-await (js/Promise.all (map #(js/import (str "/build/" % ".mjs")) components)))
        sys (system/combine (map :component modules))
        db (:db sys)
        record! (fn [facts]
                  (let [facts (vec facts)]
                    (d/transact! db facts)
                    (share! token (filter #(system/shared? sys (:a %)) facts))))
        ctx {:db db :record! record! :q (fn [find clauses] (d/q db find clauses))
             :current (fn [e a] (d/current db e a))}
        started (atom false)
        stream (js/EventSource. "/facts")]
    ;; Views and observers start once the server's facts are in, so the page opens complete.
    (set! (.-onmessage stream)
          (fn [e]
            (d/transact! db (js/JSON.parse (.-data e)))
            (when-not @started
              (reset! started true)
              (doseq [c (:components sys)]
                (doseq [v (get-in c [:page :views])] (mount! db ctx v))
                (doseq [{:keys [watch added]} (get-in c [:page :observers])]
                  (system/watch! db watch #(added % ctx)))
                (doseq [{:keys [start]} (get-in c [:page :sources])] (start ctx))))))))
