;; A minimal layered layout for small directed graphs, top to bottom, in the manner of Graphviz's
;; dot. Each stage takes plain data and returns it:
;;   layers   by longest path, with a placeholder in each layer an edge crosses (its rail)
;;   order    within layers by averaging neighbours' positions, keeping the fewest crossings
;;   place    positions pulled toward neighbours without overlapping, rails straightened, and
;;            cards nearly under one they're linked to lined up with it (snap)
;;   ports    where lines meet cards: evenly spaced and centred, straight down where cards overlap
;;   route    down the rails, or sweeping past cards where nothing is in the way
;;   paths    jogs that cross a gap between rows level, each at its own height, with
;;            squircle-like corners
;; Pure: sizes and edges in, coordinates and SVG paths out.
(ns layout)

(defn- layers
  "Each node's layer: 0 for nodes nothing points to, else one below the lowest node pointing to
  it. Nodes left in a cycle go below everything else."
  [ids edges]
  (let [preds (reduce (fn [m [a b]] (update m b (fnil conj []) a)) {} edges)
        succs (reduce (fn [m [a b]] (update m a (fnil conj []) b)) {} edges)]
    (loop [todo (filter #(empty? (get preds %)) ids)
           waiting (into {} (map (fn [id] [id (count (get preds id))]) ids))
           layer {}]
      (if (empty? todo)
        (let [deepest (inc (apply max -1 (vals layer)))]
          (merge (into {} (map (fn [id] [id deepest]) ids)) layer))
        (let [id (first todo)
              l (if-let [ps (seq (get preds id))] (inc (apply max (map #(get layer % 0) ps))) 0)
              layer (assoc layer id l)
              ;; Eager: loop variables are reassigned, so a lazy sequence would see later values.
              freed (vec (filter #(= 1 (get waiting %)) (get succs id)))
              waiting (reduce #(update %1 %2 dec) waiting (get succs id))]
          (recur (into (vec (rest todo)) freed) waiting layer))))))

(defn- with-placeholders
  "Edges split into one-layer steps, through a placeholder node per layer crossed, named
  via:from>to:layer. Each edge lists its placeholders with their layers."
  [layer edges]
  (mapv (fn [[a b]]
          (let [vias (for [l (range (inc (get layer a)) (get layer b))] [(str "via:" a ">" b ":" l) l])]
            {:from a :to b :vias vias :path (vec (concat [a] (map first vias) [b]))}))
        edges))

(defn- crossings [order-a order-b steps]
  (let [pos-a (into {} (map-indexed (fn [i id] [id i]) order-a))
        pos-b (into {} (map-indexed (fn [i id] [id i]) order-b))
        es (vec (for [[x y] steps :when (and (contains? pos-a x) (contains? pos-b y))] [(get pos-a x) (get pos-b y)]))]
    (count (for [i (range (count es)) j (range (inc i) (count es))
                 :let [[a1 b1] (nth es i) [a2 b2] (nth es j)]
                 :when (neg? (* (- a1 a2) (- b1 b2)))]
             1))))

(defn- reorder
  "Sorts a layer by the average position of each node's neighbours in the fixed layer."
  [layer-ids fixed neighbours]
  (let [pos (into {} (map-indexed (fn [i id] [id i]) fixed))
        own (into {} (map-indexed (fn [i id] [id i]) layer-ids))
        weight (fn [id] (let [ps (keep #(get pos %) (get neighbours id))]
                          (if (seq ps) (/ (apply + ps) (count ps)) (get own id))))]
    (vec (sort-by weight layer-ids))))

(defn- order-layers
  "Node order in each layer, from sweeps down and up, keeping the order with fewest crossings."
  [rows steps]
  (let [down (reduce (fn [m [a b]] (update m b (fnil conj []) a)) {} steps)
        up (reduce (fn [m [a b]] (update m a (fnil conj []) b)) {} steps)
        total (fn [rs] (reduce + (map (fn [i] (crossings (nth rs i) (nth rs (inc i)) steps)) (range (dec (count rs))))))]
    (loop [i 0 rs rows best rows best-n (total rows)]
      (if (= i 8)
        best
        (let [rs (if (even? i)
                   (reduce (fn [acc l] (conj acc (reorder (nth rs l) (last acc) down))) [(first rs)] (range 1 (count rs)))
                   (vec (reverse (reduce (fn [acc l] (conj acc (reorder (nth rs l) (last acc) up)))
                                         [(last rs)] (reverse (range 0 (dec (count rs))))))))
              n (total rs)]
          (if (< n best-n) (recur (inc i) rs rs n) (recur (inc i) rs best best-n)))))))

(defn- spread
  "Positions in order along a row, each at least its width plus gap from the last, moved as little
  as possible from where it wants to be."
  [wants widths gap]
  (let [n (count wants)
        xs (js/Array.from wants)]
    (dotimes [_ 3]
      (dotimes [i (dec n)]
        (let [need (+ (/ (+ (nth widths i) (nth widths (inc i))) 2) gap)
              short (- (+ (aget xs i) need) (aget xs (inc i)))]
          (when (pos? short)
            (aset xs i (- (aget xs i) (/ short 2)))
            (aset xs (inc i) (+ (aget xs (inc i)) (/ short 2)))))))
    (dotimes [i (dec n)]
      (let [need (+ (/ (+ (nth widths i) (nth widths (inc i))) 2) gap)]
        (when (< (aget xs (inc i)) (+ (aget xs i) need)) (aset xs (inc i) (+ (aget xs i) need)))))
    (vec xs)))

(defn ports
  "Places for n lines along a card's edge, centred on c, evenly spaced at least gap apart and no
  further out than reach either side. wants maps a line's index to the span [lo hi] it would rather
  be in, to run straight down to a card: the spacing grows to put as many there as it can."
  [c n reach gap wants]
  (let [offset (fn [i] (- i (/ (dec n) 2)))
        widest (if (> n 1) (/ (* 2 reach) (dec n)) gap)
        allows (fn [[i [lo hi]]]
                 (let [o (offset i)]
                   (cond (pos? o) [(/ (- lo c) o) (/ (- hi c) o)]
                         (neg? o) [(/ (- hi c) o) (/ (- lo c) o)]
                         (<= lo c hi) [##-Inf ##Inf])))
        [d] (reduce (fn [[lo hi] want]
                      (let [[a b] (allows want) lo' (max lo (or a ##Inf)) hi' (min hi (or b ##-Inf))]
                        (if (<= lo' hi') [lo' hi'] [lo hi])))
                    [(min gap widest) widest]
                    (sort wants))]
    (mapv (fn [i] (+ c (* d (offset i)))) (range n))))

(defn- band
  "The band a jog from a down to b crosses, as [top bottom]: from the bottom of the row it leaves
  to the top of the row it enters, given the rows' bottoms and tops, so every line across one gap
  shares a band, even one from a card shorter than its row."
  [{:keys [bottoms tops]} a b]
  (let [below (filter #(>= % (- (:y a) 0.5)) bottoms) above (filter #(<= % (+ (:y b) 0.5)) tops)]
    [(if (seq below) (apply min below) (:y a))
     (if (seq above) (apply max above) (:y b))]))

(def ^:private corner 18)

(defn- jog
  "The pieces of a line from a down to b across the band [top bottom], each [:line to] or [:curve
  corner to]: straight down, a corner, level across the band at y, a corner, and straight down.
  Each corner reaches as far along its straights as the band allows, up to corner, so lines turn
  alike in every band. A corner is one cubic with both controls at the corner's point, so its bend grows from
  nothing where it leaves a straight, as a squircle's does."
  [a b [top bottom] y]
  (let [dx (- (:x b) (:x a)) adx (js/Math.abs dx) s (js/Math.sign dx)
        room (* 2 (min (- y top) (- bottom y) corner))
        ;; A jog too narrow for level corners turns less, so they meet as one gentle S.
        phi (min (/ js/Math.PI 2) (* 2 (js/Math.atan2 adx room)))
        half (/ adx (* 2 (js/Math.tan phi)))
        l (min (- (/ room 2) half) (/ adx (* 2 (js/Math.sin phi))))
        y1 (- y half) y2 (+ y half)]
    (if (< adx 0.5)
      [[:line b]]
      [[:line {:x (:x a) :y (- y1 l)}]
       [:curve {:x (:x a) :y y1} {:x (+ (:x a) (* s l (js/Math.sin phi))) :y (+ y1 (* l (js/Math.cos phi)))}]
       [:line {:x (- (:x b) (* s l (js/Math.sin phi))) :y (- y2 (* l (js/Math.cos phi)))}]
       [:curve {:x (:x b) :y y2} {:x (:x b) :y (+ y2 l)}]
       [:line b]])))

(defn- svg [start pieces]
  (let [pt (fn [{:keys [x y]}] (str x " " y))]
    (apply str "M" (pt start)
           (for [[kind c p] pieces]
             (if (= kind :line) (str " L" (pt c)) (str " C" (pt c) " " (pt c) " " (pt p)))))))

(defn- traced
  "Points along pieces that begin at start."
  [start pieces]
  (first (reduce (fn [[out a] [kind c p]]
                   (let [b (if (= kind :line) c p)
                         at (fn [t] (if (= kind :line)
                                      {:x (+ (:x a) (* t (- (:x b) (:x a)))) :y (+ (:y a) (* t (- (:y b) (:y a))))}
                                      (let [u (- 1 t) w (+ (* 3 u u t) (* 3 u t t))]
                                        {:x (+ (* u u u (:x a)) (* w (:x c)) (* t t t (:x b)))
                                         :y (+ (* u u u (:y a)) (* w (:y c)) (* t t t (:y b)))})))]
                     [(into out (map #(at (/ % 12)) (range 1 13))) b]))
                 [[start] start] pieces)))

(defn- levels
  "The height each of jogs {:a :b :k [top bottom]} crosses its band at. Jogs across one band the
  same way stack around its middle: going right, the one that starts furthest right on top, and
  going left the reverse, so none crosses another. Two in a row stack as far apart as their
  straights are where they are closest, so their corners nest evenly, squeezed if need be to
  fit the band's middle half."
  [jogs]
  (let [groups (reduce (fn [m [i {:keys [a b k]}]]
                         (let [s (js/Math.sign (- (:x b) (:x a)))]
                           (update-in m (conj k s) (fn [g] (update (or g {:k k :s s :is []}) :is conj i)))))
                       {} (map-indexed vector jogs))]
    (reduce (fn [out {[top bottom] :k s :s is :is}]
              (let [order (sort-by #(* (- s) (:x (:a (nth jogs %)))) is)
                    ordered (mapv #(nth jogs %) order)
                    gaps (map (fn [p q] (min (js/Math.abs (- (:x (:a q)) (:x (:a p))))
                                             (js/Math.abs (- (:x (:b q)) (:x (:b p))))))
                              ordered (rest ordered))
                    offsets (vec (reductions + 0 gaps))
                    span (last offsets)
                    squeeze (if (pos? span) (min 1 (/ (- bottom top) 2 span)) 1)
                    start (- (/ (+ top bottom) 2) (/ (* span squeeze) 2))]
                (reduce (fn [out [j i]] (assoc out i (+ start (* squeeze (nth offsets j)))))
                        out (map-indexed vector order))))
            (vec (repeat (count jogs) 0))
            (for [m1 (vals groups) m2 (vals m1) g (vals m2)] g))))

(defn paths
  "SVG paths for routes, each a list of points going down that it leaves and reaches vertically.
  Between two points a line jogs across the band between the rows it leaves and enters, given as
  the rows' bottoms and tops, level at the height levels gives it."
  [routes rows]
  (let [jogs (vec (for [[r ps] (map-indexed vector routes) [a b] (partition 2 1 ps)] {:r r :a a :b b :k (band rows a b)}))
        ys (levels jogs)
        pieces (reduce (fn [m [{:keys [r a b k]} y]] (update m r (fnil into []) (jog a b k y)))
                       {} (map vector jogs ys))]
    (vec (for [[r ps] (map-indexed vector routes)] (svg (first ps) (get pieces r []))))))

(def defaults
  {:gap 24        ; between cards in a row
   :rank-gap 44   ; between rows
   :via-width 12  ; the room a rail takes in its row
   :port-gap 16   ; between lines meeting one card, and from its corners
   :arrow 0       ; how far short of its target a line stops, for an arrowhead
   :snap 40})     ; how far apart two linked cards may be and still line up

(defn- place
  "Each node's x: four times, every node moves toward the average of its neighbours, each row
  spread so nothing overlaps; then each rail aims for the line between its edge's ends, so long
  edges run straight, and the rows are spread again."
  [rows routed size gap]
  (let [neighbours (reduce (fn [m {:keys [path]}]
                             (reduce (fn [m [a b]] (-> m (update a (fnil conj []) b) (update b (fnil conj []) a)))
                                     m (map vector path (rest path))))
                           {} routed)
        widths (fn [r] (mapv #(:w (size %)) r))
        settle (fn [x-of]
                 (reduce (fn [x-of r]
                           (let [wants (mapv (fn [id] (let [ns (keep #(get x-of %) (get neighbours id))]
                                                        (if (seq ns) (/ (apply + ns) (count ns)) (get x-of id 0))))
                                             r)]
                             (merge x-of (zipmap r (spread wants (widths r) gap)))))
                         x-of rows))
        start (into {} (mapcat (fn [r] (map vector r (spread (vec (repeat (count r) 0)) (widths r) gap))) rows))
        settled (nth (iterate settle start) 4)
        straight (into {} (for [{:keys [from to path]} routed
                                :let [vias (butlast (rest path)) steps (inc (count vias))]
                                [i id] (map-indexed vector vias)]
                            [id (+ (get settled from) (* (/ (inc i) steps) (- (get settled to) (get settled from))))]))]
    (reduce (fn [x-of r] (merge x-of (zipmap r (spread (mapv #(get straight % (get x-of %)) r) (widths r) gap))))
            settled rows)))

(defn- snap
  "Positions with a card that is nearly under a card it's linked to lined up with it exactly, so
  their line runs straight down between their centres: going down the rows, the lower card moves
  if its row has room, else the upper one if its row has."
  [x-of rows routed size gap limit]
  (let [above (reduce (fn [m {:keys [from to path]}] (if (= 2 (count path)) (update m to (fnil conj []) from) m)) {} routed)
        place-in (into {} (for [r rows [i id] (map-indexed vector r)] [id [r i]]))
        apart (fn [a b] (+ (/ (+ (:w (size a)) (:w (size b))) 2) gap))
        room? (fn [x-of id x]
                (let [[r i] (get place-in id)]
                  (and (or (zero? i) (>= (- x (get x-of (nth r (dec i)))) (apart (nth r (dec i)) id)))
                       (or (= i (dec (count r))) (>= (- (get x-of (nth r (inc i))) x) (apart id (nth r (inc i))))))))]
    (reduce (fn [x-of id]
              (let [off (fn [k] (js/Math.abs (- (get x-of k) (get x-of id))))
                    near (first (sort-by off (filter #(< (off %) limit) (get above id))))]
                (cond (nil? near) x-of
                      (room? x-of id (get x-of near)) (assoc x-of id (get x-of near))
                      (room? x-of near (get x-of id)) (assoc x-of near (get x-of id))
                      :else x-of)))
            x-of (apply concat (rest rows)))))

(defn- lined-up
  "Where a line that can run straight down meets its cards, given its two places [o i] and the
  spans of its cards: halfway across their overlap when each card has only this line on that
  side, else at the place of the end whose card has other lines too, when the other card reaches
  it, else where they were."
  [[o i] from-span to-span from-alone? to-alone?]
  (let [inside? (fn [x [lo hi]] (<= (- lo 0.01) x (+ hi 0.01)))]
    (cond (and from-alone? to-alone?)
          (let [mid (/ (+ (max (first from-span) (first to-span)) (min (second from-span) (second to-span))) 2)] [mid mid])
          (and from-alone? (inside? i from-span)) [i i]
          (and to-alone? (inside? o to-span)) [o o]
          :else [o i])))

(defn- port-ends
  "Where each edge leaves its source and reaches its target, as {from {to [x x]}}: the lines leaving a
  card, and those arriving, evenly spaced and centred along its edge, in the order of where they
  go to or come from, so they don't cross. A line wants the place above the rail it runs down
  next, or a place within the span of a card it can run straight down to."
  [x-of routed vias size port-gap]
  (let [reach (fn [id] (- (/ (:w (size id)) 2) port-gap))
        span (fn [id] [(- (get x-of id) (reach id)) (+ (get x-of id) (reach id))])
        straight? (fn [{:keys [from to path]}]
                    (and (= 2 (count path))
                         (<= (max (first (span from)) (first (span to))) (min (second (span from)) (second (span to))))))
        outs (group-by :from routed)
        ins (group-by :to routed)
        alone? (fn [groups id] (= 1 (count (get groups id))))
        along (fn [groups id next-id partner partner-groups]
                (let [es (sort-by #(get x-of (next-id %)) (get groups id))
                      wants (into {} (keep-indexed (fn [i e]
                                                     (cond (contains? vias (next-id e)) [i [(get x-of (next-id e)) (get x-of (next-id e))]]
                                                           (and (straight? e) (alone? partner-groups (get e partner))) [i (span (get e partner))]))
                                                   es))]
                  (map vector es (ports (get x-of id) (count es) (reach id) port-gap wants))))
        by-ends (fn [placed] (reduce (fn [m [{:keys [from to]} x]] (assoc-in m [from to] x)) {} placed))
        out-x (by-ends (mapcat #(along outs % (fn [e] (second (:path e))) :to ins) (keys outs)))
        in-x (by-ends (mapcat #(along ins % (fn [e] (nth (:path e) (- (count (:path e)) 2))) :from outs) (keys ins)))]
    (reduce (fn [m {:keys [from to] :as e}]
              (let [both [(get-in out-x [from to]) (get-in in-x [from to])]]
                (assoc-in m [from to] (if (straight? e) (lined-up both (span from) (span to) (alone? outs from) (alone? ins to)) both))))
            {} routed)))

(defn layout
  "Coordinates for nodes {id {:w :h}} and edges [[from to]]: node centres, each edge's points
  from the bottom of its source to the top of its target and its SVG path, which stops arrow short
  of the target for an arrowhead, and the size of the whole. opts override defaults."
  [nodes edges opts]
  (let [{:keys [gap rank-gap via-width port-gap arrow] limit :snap} (merge defaults opts)
        ids (vec (keys nodes))
        ;; Each edge once, in order: distinct compares arrays by identity.
        edges (second (reduce (fn [[seen out] [a b]]
                                (if (or (get-in seen [a b]) (not (contains? nodes a)) (not (contains? nodes b)) (= a b))
                                  [seen out]
                                  [(assoc-in seen [a b] true) (conj out [a b])]))
                              [{} []] edges))
        layer (layers ids edges)
        routed (with-placeholders layer edges)
        vias (into {} (mapcat :vias routed))
        all-layer (merge layer vias)
        size (fn [id] (get nodes id {:w via-width :h 0}))
        depth (inc (apply max 0 (vals all-layer)))
        rows (order-layers (mapv (fn [l] (vec (sort (filter #(= l (get all-layer %)) (keys all-layer))))) (range depth))
                           (vec (mapcat (fn [{:keys [path]}] (map vector path (rest path))) routed)))
        row-height (mapv (fn [r] (apply max 0 (map #(:h (size %)) r))) rows)
        x-of (snap (place rows routed size gap) rows routed size gap limit)
        ends (port-ends x-of routed vias size port-gap)
        left (apply min (map (fn [[id x]] (- x (/ (:w (size id)) 2))) x-of))
        right (apply max (map (fn [[id x]] (+ x (/ (:w (size id)) 2))) x-of))
        ys (vec (reductions + (/ (first row-height) 2)
                            (map (fn [i] (+ (/ (nth row-height i) 2) rank-gap (/ (nth row-height (inc i)) 2)))
                                 (range (dec depth)))))
        at (fn [id] {:x (- (get x-of id) left) :y (nth ys (get all-layer id))})
        rows-at {:bottoms (map (fn [l] (+ (nth ys l) (/ (nth row-height l) 2))) (range depth))
                 :tops (map (fn [l] (- (nth ys l) (/ (nth row-height l) 2) arrow)) (range depth))}
        routes (vec (for [{:keys [from to path]} routed :let [[sx ex] (get-in ends [from to])]]
                      (route (assoc (update (at from) :y + (/ (:h (size from)) 2)) :x (- sx left))
                             (for [id (butlast (rest path)) :let [{:keys [x y]} (at id) h (nth row-height (get all-layer id))]]
                               {:x x :top (- y (/ h 2)) :bottom (+ y (/ h 2))})
                             (assoc (update (at to) :y - (/ (:h (size to)) 2)) :x (- ex left))
                             (for [id ids :when (not (contains? #{from to} id))] (merge (at id) (size id)))
                             rows-at)))
        ds (paths (map (fn [ps] (conj (vec (butlast ps)) (update (last ps) :y - arrow))) routes) rows-at)]
    {:nodes (into {} (map (fn [id] [id (at id)]) ids))
     :edges (vec (map (fn [{:keys [from to]} points d] {:from from :to to :points points :d d}) routed routes ds))
     :width (- right left)
     :height (+ (last ys) (/ (last row-height) 2))}))

(def ^:private clearance 4)

(defn route
  "The points of an edge from start to end that passes the rails {:x :top :bottom}, one for each
  layer it crosses: the line runs straight down a rail beside the cards in that layer, unless it
  can reach a later rail, or the end, in one piece that touches no card {:x :y :w :h}. rows has
  the rows' bottoms and tops, as paths takes them. A piece's height depends on every line across
  its band, so it is checked at heights across the middle half of the band, where levels puts it."
  [start rails end cards rows]
  (let [hits? (fn [{:keys [x y]}]
                (some (fn [c] (and (< (- (:x c) (/ (:w c) 2) clearance) x (+ (:x c) (/ (:w c) 2) clearance))
                                   (< (- (:y c) (/ (:h c) 2) clearance) y (+ (:y c) (/ (:h c) 2) clearance))))
                      cards))
        clear? (fn [a b]
                 (let [[top bottom :as k] (band rows a b) h (- bottom top)]
                   (not-any? (fn [i] (some hits? (traced a (jog a b k (+ top (* h (/ (+ 2 i) 8)))))))
                             (range 5))))]
    (loop [from start rails (vec rails) out [start]]
      (if (or (empty? rails) (clear? from end))
        (conj out end)
        (let [i (or (last (filter #(clear? from {:x (:x (nth rails %)) :y (:top (nth rails %))}) (range (count rails)))) 0)
              {:keys [x top bottom]} (nth rails i)]
          (recur {:x x :y bottom} (subvec rails (inc i)) (conj out {:x x :y top} {:x x :y bottom})))))))
