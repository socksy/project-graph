;; Sections that fold, whose open or closed state is a fact, so redrawing a view keeps them as
;; they were. A view that uses fold watches "fold-open".
(ns folds)

(defn fold
  "A <details> section, open when its id is among the open ones. Opening or closing it records so."
  [ctx open {:keys [id class summary]} & body]
  (into [:details {:class class :data-fold id :open (contains? open id)
                   :on-toggle (fn [e] ((:record! ctx) [{:e id :a "fold/open" :v (.-open (.-currentTarget e))}]))}
         [:summary {:data-focus-id (str "fold:" id)} summary]]
        body))

(defn open-ids
  "The open folds, from a view's watched rows."
  [rows]
  (set (map first (get rows "fold-open"))))

(def component
  {:name "folds"
   :rules '[[(fold-open ?id) [?id :fold/open true]]]})
