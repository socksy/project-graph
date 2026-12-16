;; The board: the project's title, your tickets, and each milestone's tickets, with tickets that
;; block each other drawn as graphs and the rest in lanes by state.
(ns board
  (:require ["./tickets.mjs" :as t]
            ["./folds.mjs" :as folds]
            ["./layout.mjs" :as layout]))

(def card-w 230)

(defn- place [m n] (or (:name (first (filter #(= (:id %) (:cluster n)) (:clusters m)))) "another project"))

(defn- kind-icon
  "Where the work is: a branch leaving the main line for an open PR (dotted while a draft), one
  joining it for a merged PR, or else the ticket's status circle."
  [{:keys [pr state]}]
  (if pr
    (if (= "merged" (:state pr))
      [:svg {:class "kind" :viewBox "0 0 16 16"}
       [:circle {:cx 4 :cy 3.5 :r 1.8}] [:circle {:cx 4 :cy 12.5 :r 1.8}] [:circle {:cx 12 :cy 12.5 :r 1.8}]
       [:path {:d "M4 5.3V10.7M12 10.7V6.5a3 3 0 0 0-3-3H5.8"}]]
      [:svg {:class (str "kind" (when (= "draft" (:state pr)) " draft")) :viewBox "0 0 16 16"}
       [:circle {:cx 4 :cy 3.5 :r 1.8}] [:circle {:cx 12 :cy 3.5 :r 1.8}] [:circle {:cx 4 :cy 12.5 :r 1.8}]
       [:path {:d "M4 5.3V10.7M12 5.3V6.5a1.5 1.5 0 0 1-1.5 1.5H5.5A1.5 1.5 0 0 0 4 9.5"}]])
    [:svg {:class "kind" :viewBox "0 0 16 16"}
     [:circle {:cx 8 :cy 8 :r 6}]
     (case state
       ("progress" "review") [:path {:class "fill" :d "M8 4a4 4 0 0 1 0 8z"}]
       "done" [:circle {:class "fill" :cx 8 :cy 8 :r 4}]
       nil)]))

(def ^:private clock
  [:svg {:class "clock" :viewBox "0 0 16 16"} [:circle {:cx 8 :cy 8 :r 6}] [:path {:d "M8 4.8V8l2.2 1.4"}]])

(defn- flags
  "A cross when an open PR's CI fails, and a clock when an open ticket hasn't changed in a week."
  [{:keys [pr stale?]}]
  [:span {:class "flags"}
   (when (and (= "fail" (:checks pr)) (contains? #{"open" "draft"} (:state pr)))
     [:svg {:class "ci-fail" :viewBox "0 0 16 16"} [:circle {:cx 8 :cy 8 :r 6}] [:path {:d "M5.8 5.8l4.4 4.4M10.2 5.8l-4.4 4.4"}]])
   (when stale? clock)])

(defn- smalls
  "A card's small lines. In a graph the arrows show what blocks what, so it isn't written out."
  [m n {:keys [stub? graph?]}]
  {:sub (if stub? (str "in " (place m n)) (t/subline n))
   :blocked (when-not graph? (t/blocked-line m n))})

(defn- card-height
  "About how tall a graph card's text makes it, from how many lines its title and small lines wrap to.
  The numbers follow the card's CSS: padding and the key line, 13px titles clamped to two lines of
  about 28 characters, and 11px small lines of about 32. Change them together."
  [m n opts]
  (let [lines (fn [s per] (if s (js/Math.ceil (/ (count s) per)) 0))
        {:keys [sub blocked]} (smalls m n opts)]
    (+ 22 17 (* 17 (min 2 (lines (:title n) 28))) (* 14.5 (+ (lines sub 32) (lines blocked 32))))))

(defn card
  "A ticket as a card. Every card has the ticket's key, so menus and keys find it, and an id of its own
  from the section it is drawn in, as one ticket can be drawn more than once."
  [m n {:keys [with-state? stub? h section] :as opts}]
  (let [{:keys [sub blocked]} (smalls m n opts)]
    [:button {:class (str "card " (t/classes n) (when stub? " stub")) :data-key (:key n) :data-focus-id (str section "/" (:key n))
              :style (when h (str "height:" h "px"))
              :title (str (:title n) (when-let [why (:why n)] (str "\nWork on next: " why)))}
     [:span {:class "top"} (kind-icon n) [:b (t/heading n) (when with-state? (str " · " (.toLowerCase (get t/state-names (:state n) ""))))] (flags n)]
     [:span {:class "title"} (:title n)]
     (when sub [:small sub])
     (when blocked [:small {:class "blocked"} blocked])]))

(defn- lane [m label tickets opts]
  [:div {:class "lane"} [:h3 label] [:div {:class "cards"} (for [n tickets] (card m n opts))]])

(defn- graph
  "One group of tickets connected by blocking edges, laid out top to bottom. Blockers from
  elsewhere in the project appear as stubs, so each group lays out on its own."
  [{:keys [nodes edges] :as m} group section]
  (let [inside (set (map :key group))
        touching (filter (fn [[a b]] (and (or (contains? inside a) (contains? inside b))
                                          (contains? nodes a) (contains? nodes b)))
                         edges)
        keys (distinct (concat (map :key group) (flatten touching)))
        opts (into {} (map (fn [k] [k {:stub? (not (contains? inside k)) :graph? true :section section}]) keys))
        heights (into {} (map (fn [k] [k (card-height m (get nodes k) (get opts k))]) keys))
        open? (fn [k] (not= "done" (get-in nodes [k :state])))
        {placed :nodes routes :edges width :width height :height}
        (layout/layout (into {} (map (fn [k] [k {:w card-w :h (get heights k)}]) keys)) (vec touching) {:arrow 8})]
    [:div {:class "graph" :style (str "width:" width "px;height:" height "px")}
     [:svg {:width width :height height}
      (for [{:keys [from to d]} routes]
        [:path {:class (str "edge" (when (open? from) " open")
                            (when-not (and (contains? inside from) (contains? inside to)) " outside"))
                :data-from from :data-to to :d d}])
      ;; After every line, so no line crosses an arrowhead.
      (for [{:keys [from to points]} routes :let [{:keys [x y]} (last points)]]
        [:path {:class (str "head" (when (open? from) " open")) :data-from from :data-to to
                :d (str "M" x " " (- y 8) " L" x " " y " M" (- x 4.25) " " (- y 5.25) " L" x " " y " L" (+ x 4.25) " " (- y 5.25))}])]
     (for [k keys :let [{:keys [x y]} (get placed k) n (get nodes k)]]
       [:div {:style (str "position:absolute;left:" x "px;top:" y "px")}
        (card m n (assoc (get opts k) :h (get heights k)))])]))

(defn- tickets-html [ctx open m cluster tickets]
  (let [{:keys [linked loose]} (t/split-related m tickets)]
    [(when (seq linked) [:div {:class "g"} (map-indexed (fn [i g] (graph m g (str "ms:" cluster ":" i))) (t/groups m linked))])
     (for [[state ts] (t/lanes loose)]
       (if (= "done" state)
         (folds/fold ctx open {:id (str "done:" cluster) :class "lane" :summary (str "Done · " (count ts))}
                     [:div {:class "cards"} (for [n ts] (card m n {:section (str "ms:" cluster)}))])
         (lane m (get t/state-names state) ts {:section (str "ms:" cluster)})))]))

(defn- with-next
  "The model with the given tickets to work on next marked :next?, and the reason each was picked as :why."
  [m picks]
  (reduce (fn [m n] (update-in m [:nodes (:key n)] assoc :next? true :why (:why n))) m picks))

(def ^:private card-key
  [:p {:class "card-key"}
   [:span [:i {:class "next"}] "work on next"]
   [:span [:i {:class "mine"}] "yours"] [:span [:i {:class "theirs"}] "someone else's"]
   [:span [:i {:class "unassigned"}] "unassigned"] [:span [:i {:class "stub"}] "from another milestone: click to go there"]
   [:span clock "no change in a week"]])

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
                (let [m0 (t/model rows (js/Date.now))
                      m (with-next m0 (t/next-up m0))
                      {:keys [ready blocked in-review reviews]} (t/mine m)
                      lanes (for [[label ts] [["Ready to work on" ready] ["Blocked" blocked]
                                              ["In review, waiting on others" in-review] ["Waiting on your review" reviews]]
                                  :when (seq ts)]
                              (lane m label ts {:with-state? true :section (str "mine:" label)}))]
                  [:section {:class "ms yours"} [:div {:class "head"} [:h2 "Mine"] card-key]
                   (if (seq lanes) lanes
                       [:p {:class "empty"} "Nothing assigned to you or waiting on your review in this project."])]))}
     {:name "milestones" :watch (conj t/watched "fold-open")
      :render (fn [rows ctx]
                (let [m0 (t/model rows (js/Date.now))
                      open (folds/open-ids rows)]
                  ;; Each milestone marks only its own picks, though their cards may be drawn in others.
                  (for [c (:clusters m0) :let [m (with-next m0 (t/next-in m0 c)) ts (t/section-tickets m (:id c))]]
                    [:section {:class "ms" :id (str "ms-" (:id c))}
                     [:h2 (section-label c ts)]
                     (tickets-html ctx open m (:id c) ts)])))}]}
   :css (str ".graph .card{position:absolute;width:" card-w "px;transform:translate(-50%,-50%)}
.graph .head{fill:none;stroke:var(--line);stroke-width:1.4;stroke-linecap:butt;stroke-linejoin:round}.graph .head.open{stroke:var(--hot);stroke-width:2}
.card .top{display:flex;align-items:center;gap:6px}.card .top b{flex:1;min-width:0}
.card .flags{display:flex;gap:4px;flex:none}
.card .top svg,.card-key .clock{flex:none;color:var(--sub);width:13px;height:13px;fill:none;stroke:currentColor;stroke-width:1.5;stroke-linecap:round;stroke-linejoin:round}
.card .top .draft path{stroke-dasharray:0 2.4;stroke-width:1.8}.card .top .fill{fill:currentColor;stroke:none}.card .top .ci-fail{color:var(--critical);stroke-width:1.8}
.view-title{order:-1;flex:1 1 16em}
#slot-main{display:flex;flex-direction:column}.view-mine{order:-1}
.yours .head{display:flex;flex-wrap:wrap;align-items:baseline;justify-content:space-between;gap:4px 16px;margin-bottom:12px}.yours .head h2{margin:0}
.card-key{display:flex;flex-wrap:wrap;gap:2px 14px;margin:0;font-size:12px;color:var(--sub)}
.card-key i{display:inline-block;width:14px;height:10px;border-radius:3px;margin-right:5px;vertical-align:-1px;background:var(--bg);border:1.5px solid var(--edge)}
.card-key i.unassigned{border-style:dashed}.card-key i.stub{--bg:transparent;--edge:var(--line)}
.graph .card.stub.next{--bg:transparent;--edge:var(--mine);--key:var(--mine-ink);--sub:var(--mine-ink);--hot:var(--mine-ink);color:var(--ink);border-width:3px}
.card-key .clock{margin-right:5px;vertical-align:-2px}
.card.next,.card-key i.next{--on:light-dark(#fff,#1a1a1a);--bg:var(--mine);--key:var(--on);--sub:var(--on);--hot:var(--on);color:var(--on)}
")})
