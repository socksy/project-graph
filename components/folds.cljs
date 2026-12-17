;; Sections that fold, whose open or closed state is a fact, so redrawing a view keeps them as
;; they were. A view that uses fold watches "fold-open" and "fold-shut".
(ns folds)

(defn fold
  "A <details> section, open when its id is among the open ones, or else as open? says when it is
  given and the section was never closed. With tab-stop? false, Tab passes its summary by.
  Opening or closing it records so."
  [ctx open {:keys [id class summary open? shut tab-stop?]} & body]
  (let [shown (or (contains? open id) (and (boolean open?) (not (contains? shut id))))]
    (into [:details {:class class :data-fold id :open shown
                     :on-toggle (fn [e] (let [now (.-open (.-currentTarget e))]
                                          ;; Drawing a section open also fires toggle; only a change is recorded.
                                          (when (not= now shown) ((:record! ctx) [{:e id :a "fold/open" :v now}]))))}
           [:summary (cond-> {:data-focus-id (str "fold:" id)} (false? tab-stop?) (assoc :tabindex "-1")) summary]]
          body)))

(defn open-ids
  "The open folds, from a view's watched rows."
  [rows]
  (set (map first (get rows "fold-open"))))

(defn shut-ids
  "The folds closed by hand, from a view's watched rows."
  [rows]
  (set (map first (get rows "fold-shut"))))

(def component
  {:name "folds"
   :rules '[[(fold-open ?id) [?id :fold/open true]]
            [(fold-shut ?id) [?id :fold/open false]]]})
