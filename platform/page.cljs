;; The page: loads the components, keeps the database in step with the server, shares the page's
;; facts the server keeps and the secrets typed into it, and runs the components' page sources,
;; observers and views.
(ns page
  (:require ["./datalog.mjs" :as d]
            ["./system.mjs" :as system]
            ["./html.mjs" :as html]))

(defn- share! [token facts]
  (when (seq facts)
    (js/fetch "/facts" #js {:method "POST" :headers #js {"Content-Type" "application/json"}
                            :body (js/JSON.stringify {:token token :facts (vec facts)})})))

(defn- mount!
  "A view: an element in its slot, redrawn at most once a frame whenever the tuples of a rule it
  watches change. A view watching one rule is given its tuples; one watching several, a map of
  rule to tuples."
  [db ctx {:keys [name slot watch render]}]
  (let [el (js/document.createElement "div")
        ;; Rules from components that are not loaded are left out.
        rules (filter #(d/defined? db %) (if (string? watch) [watch] watch))
        latest (atom {})
        pending (atom false)
        draw (fn [] (reset! pending false)
               (html/render! el (render (if (string? watch) (get @latest watch) @latest) ctx)))]
    (set! (.-className el) (str "view view-" name))
    (.append (js/document.getElementById (str "slot-" (or slot "main"))) el)
    (doseq [r rules]
      (d/observe! db r (fn [tuples]
                         (swap! latest assoc r tuples)
                         (when (and (= (count @latest) (count rules)) (not @pending))
                           (reset! pending true)
                           (js/requestAnimationFrame draw)))))))

(defn- save-secret! [token k v]
  (js/fetch "/secret" #js {:method "POST" :headers #js {"Content-Type" "application/json"}
                           :body (js/JSON.stringify {:token token :key k :value v})}))

(defn ^:async start [{:keys [token components config]}]
  (let [modules (js-await (js/Promise.all (map #(js/import (str "/build/" % ".mjs")) components)))
        sys (system/combine (map :component modules))
        db (:db sys)
        record! (fn [facts]
                  (let [facts (vec facts)]
                    (d/transact! db facts)
                    (share! token (filter #(system/shared? sys (:a %)) facts))))
        ctx (system/context sys record! {:config config :save-secret! (fn [k v] (save-secret! token k v))})
        started (atom false)
        stream (js/EventSource. "/facts")]
    ;; A server with another token has restarted, and may serve new code. The same one again means
    ;; the connection dropped and came back, which needs no reload.
    (.addEventListener stream "server" (fn [e] (when (not= token (.-data e)) (js/location.reload))))
    ;; Views and observers start once the server's facts are in, so the page opens complete.
    (set! (.-onmessage stream)
          (fn [e]
            (d/transact! db (js/JSON.parse (.-data e)))
            (when-not @started
              (reset! started true)
              ;; Observers before sources, so they see what the sources first record.
              (doseq [c (:components sys) v (get-in c [:page :views])] (mount! db ctx v))
              (system/start-observers! sys :page ctx)
              (doseq [c (:components sys) {:keys [start]} (get-in c [:page :sources])] (start ctx)))))))
