;; Progress: how the viewed project stands, a burn-up chart week by week, and each milestone's meter.
(ns progress
  (:require ["./tickets.mjs" :as t]
            ["./folds.mjs" :as folds]))

(def ^:private stack [["done" "done (completed or PR merged)"] ["review" "in review (PR open)"]
                      ["draft" "draft PR"] ["open" "no PR yet"]])

(defn- day-label [iso]
  (when iso (.toLocaleDateString (js/Date. (str (subs iso 0 10) "T00:00:00Z")) "en-GB"
                                 #js {:day "numeric" :month "short" :year "numeric" :timeZone "UTC"})))

(defn- short [ms] (.toLocaleDateString (js/Date. ms) "en-GB" #js {:month "short" :day "numeric" :timeZone "UTC"}))

(defn- ms [d] (js/Date.parse (str d "T00:00:00Z")))

(defn- pace-text [{:keys [pace finish target]}]
  (cond (nil? pace) ""
        (zero? pace) "Nothing was completed in the last 4 weeks."
        :else (str "At the last 4 weeks' pace (" (.toFixed pace 1) " a week), the rest would be done around "
                   (day-label finish)
                   (when (and target (pos? (.localeCompare finish target))) (str ", after the " (day-label target) " target"))
                   ".")))

(defn- chart
  "Stacked lines: done at the bottom, then in review, draft PRs and no PR yet, each layer's top edge
  a line in its colour over a light wash. Pointing at a week shows its numbers."
  [weeks target]
  (let [w 800 h 220 l 34 r 12 top 10 b 24
        x0 (ms (:date (first weeks)))
        x1 (max (ms (:date (last weeks))) (if target (ms target) 0))
        layers (vec (map-indexed (fn [i _] (mapv (fn [wk] (reduce + (map #(get wk (first %)) (take (inc i) stack)))) weeks)) stack))
        ymax (or (some-> (apply max (last layers)) (* 1.08) (#(when (pos? %) %))) 1)
        step (cond (> ymax 40) 20 (> ymax 16) 10 :else 5)
        X (fn [t] (+ l (* (/ (- t x0) (max 1 (- x1 x0))) (- w l r))))
        Y (fn [v] (- h b (* (/ v ymax) (- h top b))))
        xs (mapv #(X (ms (:date %))) weeks)
        line (fn [vals] (apply str (map-indexed (fn [i v] (str (if (zero? i) "M" "L") (nth xs i) " " (Y v))) vals)))
        tip (fn [e]
              (let [box (.-currentTarget e)
                    px (* w (/ (- (.-clientX e) (.-left (.getBoundingClientRect box))) (.-clientWidth box)))
                    i (apply min-key #(js/Math.abs (- (nth xs %) px)) (range (count xs)))
                    wk (nth weeks i)
                    cross (.querySelector box ".cross")
                    t (.querySelector box ".tip")]
                (.setAttribute cross "x1" (nth xs i)) (.setAttribute cross "x2" (nth xs i))
                (.setAttribute cross "visibility" "visible")
                (set! (.-innerHTML t)
                      (str "<div>" (if (= i (dec (count weeks))) "Today, " "Week of ") (short (ms (:date wk))) "</div>"
                           (apply str (for [[k label] (reverse stack)]
                                        (str "<div><i style=\"background:var(--chart-" k ")\"></i><b>" (get wk k) "</b> " label "</div>")))))
                (set! (.-hidden t) false)
                (set! (.. t -style -left) (str (* (/ (nth xs i) w) 100) "%"))))
        hide (fn [e] (let [box (.-currentTarget e)]
                       (.setAttribute (.querySelector box ".cross") "visibility" "hidden")
                       (set! (.-hidden (.querySelector box ".tip")) true)))]
    [:div {:class "burnup" :on-pointermove tip :on-pointerleave hide}
     [:svg {:viewBox (str "0 0 " w " " h) :role "img"
            :aria-label "Tickets done, in review, in draft PRs and with no PR, week by week"}
      (for [v (range 0 (inc ymax) step)]
        [[:line {:x1 l :x2 (- w r) :y1 (Y v) :y2 (Y v) :stroke "var(--chart-grid)"}]
         [:text {:x (- l 6) :y (+ (Y v) 4) :text-anchor "end" :font-size 11 :fill "var(--sub)"} v]])
      [:text {:x l :y (- h 6) :font-size 11 :fill "var(--sub)"} (short x0)]
      (when target
        [[:line {:x1 (X (ms target)) :x2 (X (ms target)) :y1 top :y2 (- h b) :stroke "var(--sub)"}]
         [:text {:x (X (ms target)) :y (- h 6) :text-anchor "end" :font-size 11 :fill "var(--sub)"} (str "target " (short (ms target)))]])
      (for [[i [k]] (map-indexed vector stack)
            :let [below (if (zero? i)
                          (str "L" (last xs) " " (Y 0) "L" (first xs) " " (Y 0))
                          (apply str (map (fn [j] (str "L" (nth xs j) " " (Y (nth (nth layers (dec i)) j)))) (reverse (range (count xs))))))]]
        [:path {:d (str (line (nth layers i)) below "Z") :fill (str "var(--chart-" k ")") :opacity ".16"}])
      (for [[i [k]] (map-indexed vector stack)]
        [:path {:d (line (nth layers i)) :fill "none" :stroke (str "var(--chart-" k ")") :stroke-width 2
                :stroke-linejoin "round" :stroke-linecap "round" :vector-effect "non-scaling-stroke"}])
      [:line {:class "cross" :y1 top :y2 (- h b) :stroke "var(--sub)" :visibility "hidden"}]]
     [:div {:class "tip" :hidden true}]]))

(def ^:private warn-icon
  [:svg {:class "warn-icon" :viewBox "0 0 16 16" :aria-hidden "true"}
   [:path {:d "M8 1.5 15 14H1z"}] [:path {:class "mark" :d "M8 6v4M8 11.5v.5"}]])

(defn- share [n total] (if (pos? total) (* 100 (/ n total)) 0))

(defn- meter [{:keys [id name done review draft total target days-late mine-open]}]
  [:li [:a {:href (str "#ms-" id)} name] [:span {:class "num"} (str done "/" total)]
   [:span {:class "meter" :role "img" :aria-label (str done " of " total " done, " review " in review, " draft " in a draft PR")}
    (for [[k n] [["done" done] ["review" review] ["draft" draft]] :when (pos? n)]
      [:i {:class k :style (str "width:" (share n total) "%")}])]
   [:span {:class (str "due" (when days-late " late"))}
    (interpose " · " (remove nil? [(when (pos? review) (str review " in review"))
                                   (when (pos? draft) (str draft " draft PR" (when (> draft 1) "s")))
                                   (cond (and days-late (pos? mine-open))
                                         [:span {:class "overdue"} warn-icon (str days-late " days late · " mine-open " of yours open")]
                                         days-late [:span {:class "overdue"} (str days-late " days late")]
                                         target (str "due " (day-label target)))]))]])

(def component
  {:name "progress"
   :page
   {:views
    [{:name "progress" :watch (conj t/watched "fold-open")
      :render (fn [rows ctx]
                (let [now (js/Date.now)
                      m (t/model rows now)
                      {:keys [weeks target milestones] :as p} (t/progress m now)
                      {done "done" review "review" draft "draft" open "open"} (last weeks)]
                  [:section {:class "ms progress"} [:h2 "Progress"]
                   [:div {:class "progress-grid"}
                    [:div
                     (if (empty? weeks)
                       [:p {:class "empty"} "No tickets in this project yet."]
                       [[:p {:class "headline"} [:b done] " done, " [:b review] " in review, " [:b draft] " in draft PRs, "
                         [:b open] " with no PR yet" (when target (str " · target " (day-label target)))]
                        [:p {:class "pace"} (pace-text p)]
                        (chart weeks target)
                        [:div {:class "chart-key"}
                         (for [[k label] stack] [:span [:i {:style (str "background:var(--chart-" k ")")}] label])]
                        (folds/fold ctx (folds/open-ids rows) {:id "progress-table" :class "table-view" :summary "Table"}
                         [:table [:thead [:tr [:th "Week of"] [:th "Done"] [:th "In review"] [:th "Draft PR"] [:th "No PR"]]]
                          [:tbody (for [w weeks] [:tr [:td (day-label (:date w))] [:td (get w "done")] [:td (get w "review")]
                                                  [:td (get w "draft")] [:td (get w "open")]])]])])]
                    [:ul {:class "meters"} (for [ms milestones] (meter ms))]]]))}]}
   ;; The chart scales with its width, keeping its proportions.
   :css ".burnup{position:relative}.burnup svg{display:block;width:100%;height:auto;overflow:visible}"})
