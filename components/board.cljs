;; The board: the project's title, your tickets, and each milestone's tickets, with tickets that
;; block each other drawn as graphs and the rest in lanes by state.
(ns board
  (:require ["./tickets.mjs" :as t]
            ["./folds.mjs" :as folds]
            ["./layout.mjs" :as layout]))

(def card-w 230)
(def card-h 80)

(defn- place [m n] (or (:name (first (filter #(= (:id %) (:cluster n)) (:clusters m)))) "another project"))

(defn card
  "A ticket as a card. Every card has the ticket's key, so menus and keys find it."
  ([m n] (card m n {}))
  ([m n {:keys [with-state? stub?]}]
   [:button {:class (str "card " (t/classes n) (when stub? " stub")) :data-key (:key n) :title (:title n)}
    [:b (t/heading n) (when with-state? (str " · " (.toLowerCase (get t/state-names (:state n) ""))))]
    [:span (:title n)]
    (if stub? [:small (str "in " (place m n))] (when-let [sub (t/subline n)] [:small sub]))
    (when-not stub? (when-let [b (t/blocked-line m n)] [:small {:class "blocked"} b]))]))

(defn- lane [m label tickets opts]
  [:div {:class "lane"} [:h3 label] [:div {:class "cards"} (for [n tickets] (card m n opts))]])

(defn- graph
  "One group of tickets connected by blocking edges, laid out top to bottom. Blockers from
  elsewhere in the project appear as stubs, so each group lays out on its own."
  [{:keys [nodes edges] :as m} group]
  (let [inside (set (map :key group))
        touching (filter (fn [[a b]] (and (or (contains? inside a) (contains? inside b))
                                          (contains? nodes a) (contains? nodes b)))
                         edges)
        keys (distinct (concat (map :key group) (flatten touching)))
        {placed :nodes routes :edges width :width height :height}
        (layout/layout (into {} (map (fn [k] [k {:w card-w :h card-h}]) keys)) (vec touching) {})]
    [:div {:class "graph" :style (str "width:" width "px;height:" height "px")}
     [:svg {:width width :height height}
      (for [{:keys [from to points]} routes
            :let [open? (not= "done" (get-in nodes [from :state]))
                  cls (str "edge" (when open? " open")
                           (when-not (and (contains? inside from) (contains? inside to)) " outside"))
                  {:keys [x y]} (last points)
                  ;; The line stops where the arrowhead starts.
                  line (conj (vec (butlast points)) {:x x :y (- y 8)})]]
        [[:path {:class cls :data-from from :data-to to :d (layout/curve line)}]
         [:path {:class (str "head" (when open? " open")) :data-from from :data-to to
                 :d (str "M" (- x 4.5) " " (- y 9) " L" (+ x 4.5) " " (- y 9) " L" x " " y " Z")}]])]
     (for [k keys :let [{:keys [x y]} (get placed k) n (get nodes k)]]
       [:div {:style (str "position:absolute;left:" x "px;top:" y "px")}
        (card m n {:stub? (not (contains? inside k))})])]))

(defn- tickets-html [ctx open m cluster tickets]
  (let [{:keys [linked loose]} (t/split-related m tickets)]
    [(when (seq linked) [:div {:class "g"} (for [g (t/groups m linked)] (graph m g))])
     (for [[state ts] (t/lanes loose)]
       (if (= "done" state)
         (folds/fold ctx open {:id (str "done:" cluster) :class "lane" :summary (str "Done · " (count ts))}
                     [:div {:class "cards"} (for [n ts] (card m n))])
         (lane m (get t/state-names state) ts {})))]))

(def ^:private card-key
  [:p {:class "card-key"}
   [:span [:i {:class "mine"}] "yours"] [:span [:i {:class "theirs"}] "someone else's"]
   [:span [:i {:class "unassigned"}] "unassigned"] [:span [:i {:class "stub"}] "drawn here from another milestone"]
   [:span [:b {:class "dot"} "●"] "changed in the last day"]])

(defn- section-label [{:keys [name]} tickets]
  (str name " · " (count (filter #(= "done" (:state %)) tickets)) "/" (count tickets) " done"))

(def component
  {:name "board"
   :page
   {:views
    [{:name "title" :slot "header" :watch "project-row"
      :render (fn [[[_ name url]] _] [:h1 [:a {:href url :target "_blank" :rel "noopener"} name]])}
     {:name "mine" :watch t/watched
      :render (fn [rows _]
                (let [m (t/model rows (js/Date.now))
                      {:keys [ready blocked in-review reviews]} (t/mine m)
                      lanes (for [[label ts] [["Ready to work on" ready] ["Blocked" blocked]
                                              ["In review, waiting on others" in-review] ["Waiting on your review" reviews]]
                                  :when (seq ts)]
                              (lane m label ts {:with-state? true}))]
                  [:section {:class "ms yours"} [:div {:class "head"} [:h2 "Mine"] card-key]
                   (if (seq lanes) lanes
                       [:p {:class "empty"} "Nothing assigned to you or waiting on your review in this project."])]))}
     {:name "milestones" :watch (conj t/watched "fold-open")
      :render (fn [rows ctx]
                (let [m (t/model rows (js/Date.now))
                      open (folds/open-ids rows)]
                  (for [c (:clusters m) :let [ts (t/section-tickets m (:id c))]]
                    [:section {:class "ms" :id (str "ms-" (:id c))}
                     [:h2 (section-label c ts)]
                     (tickets-html ctx open m (:id c) ts)])))}]}
   :css (str ".graph .card{position:absolute;width:" card-w "px;height:" card-h "px;transform:translate(-50%,-50%)}
.graph .head{fill:var(--line);stroke:none}.graph .head.open{fill:var(--hot)}
.graph .card small{display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.view-title{order:-1;flex:1 1 16em}
#slot-main{display:flex;flex-direction:column}.view-mine{order:-1}
.yours .head{display:flex;flex-wrap:wrap;align-items:baseline;justify-content:space-between;gap:4px 16px;margin-bottom:12px}.yours .head h2{margin:0}
.card-key{display:flex;flex-wrap:wrap;gap:2px 14px;margin:0;font-size:12px;color:var(--sub)}
.card-key i{display:inline-block;width:14px;height:10px;border-radius:3px;margin-right:5px;vertical-align:-1px;background:var(--bg);border:1.5px solid var(--edge)}
.card-key i.unassigned{border-style:dashed}.card-key i.stub{--bg:transparent;--edge:var(--sub);border-style:dotted}
.card-key .dot{color:var(--review);margin-right:5px}")})
