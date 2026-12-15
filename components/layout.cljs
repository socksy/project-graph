;; A minimal layered layout for small directed graphs, top to bottom, in the manner of Graphviz's
;; dot: layers by longest path, edges that span layers routed through placeholder points, order
;; within layers by averaging neighbours' positions, then positions pulled toward neighbours
;; without overlapping. Pure: ids and edges in, coordinates out.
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

(defn- jog
  "SVG commands from a down to b across the band [top bottom]: straight down, a corner, a straight
  at phi from vertical across the middle of the band, a corner, and straight down. Each corner
  reaches as far along its straights as the band allows, so it is as gentle as it can be. A corner
  is one cubic with both controls at the corner's point, so its bend grows from nothing where it
  leaves a straight, as a squircle's does."
  [a b [top bottom] phi]
  (let [dx (- (:x b) (:x a)) adx (js/Math.abs dx) s (js/Math.sign dx)
        ;; A jog too narrow for its corners at phi turns less, so they meet as one gentle S.
        phi (min phi (* 2 (js/Math.atan2 adx (- bottom top))))
        half (/ adx (* 2 (js/Math.tan phi)))
        l (min (- (/ (- bottom top) 2) half) (/ adx (* 2 (js/Math.sin phi))))
        mid (/ (+ top bottom) 2) y1 (- mid half) y2 (+ mid half)
        pt (fn [x y] (str x " " y))]
    (if (< adx 0.5)
      (str " L" (pt (:x b) (:y b)))
      (str " L" (pt (:x a) (- y1 l))
           " C" (pt (:x a) y1) " " (pt (:x a) y1) " " (pt (+ (:x a) (* s l (js/Math.sin phi))) (+ y1 (* l (js/Math.cos phi))))
           " L" (pt (- (:x b) (* s l (js/Math.sin phi))) (- y2 (* l (js/Math.cos phi))))
           " C" (pt (:x b) y2) " " (pt (:x b) y2) " " (pt (:x b) (+ y2 l))
           " L" (pt (:x b) (:y b))))))

(defn paths
  "SVG paths for routes, each a list of points going down that it leaves and reaches vertically.
  Between two points a line jogs across the band between the rows it leaves and enters, given as
  the bottoms and tops of the rows. Every jog across one band shares its angle, so they run
  parallel: the angle at which the widest jog's straight part takes half the band's height,
  leaving the other half for its corners."
  [routes {:keys [bottoms tops]}]
  (let [band (fn [a b] [(apply min (filter #(>= % (- (:y a) 0.5)) (conj (vec bottoms) (:y a))))
                        (apply max (filter #(<= % (+ (:y b) 0.5)) (conj (vec tops) (:y b))))])
        jogs (for [ps routes [a b] (partition 2 1 ps) :let [[top bottom] (band a b)]]
               {:key (str top "," bottom) :h (- bottom top) :dx (js/Math.abs (- (:x b) (:x a)))})
        angle (into {} (for [[k js] (group-by :key jogs)]
                         [k (js/Math.atan2 (* 2 (apply max (map :dx js))) (:h (first js)))]))]
    (vec (for [ps routes]
           (apply str "M" (:x (first ps)) " " (:y (first ps))
                  (for [[a b] (partition 2 1 ps) :let [[top bottom :as k] (band a b)]]
                    (jog a b k (get angle (str top "," bottom)))))))))

(defn- piece
  "The S from a to b as two cubics [p c c q], leaving a and reaching b vertically: close to how
  a jog between them is drawn, to check whether a route's pieces clear the cards."
  [a b]
  (let [k (/ (- (:y b) (:y a)) 4)
        mid {:x (/ (+ (:x a) (:x b)) 2) :y (/ (+ (:y a) (:y b)) 2)}
        ca (update a :y + k)
        cb (update b :y - k)]
    [[a ca ca mid] [mid cb cb b]]))

(defn layout
  "Coordinates for nodes {id {:w :h}} and edges [[from to]]: node centres, each edge's points
  from the bottom of its source to the top of its target and its SVG path, which stops arrow short
  of the target for an arrowhead, and the size of the whole."
  [nodes edges {:keys [gap rank-gap via-width port-gap arrow snap]
                :or {gap 24 rank-gap 44 via-width 12 port-gap 16 arrow 0 snap 40}}]
  (let [ids (vec (keys nodes))
        ;; Each edge once, keyed by its ends: distinct compares arrays by identity.
        edges (vec (vals (into {} (keep (fn [[a b]] (when (and (contains? nodes a) (contains? nodes b) (not= a b))
                                                      [(str a "\u0000" b) [a b]]))
                                        edges))))
        layer (layers ids edges)
        routed (with-placeholders layer edges)
        vias (into {} (mapcat :vias routed))
        all-layer (merge layer vias)
        size (fn [id] (get nodes id {:w via-width :h 0}))
        depth (inc (apply max 0 (vals all-layer)))
        rows (order-layers (mapv (fn [l] (vec (sort (filter #(= l (get all-layer %)) (keys all-layer))))) (range depth))
                           (vec (mapcat (fn [{:keys [path]}] (map vector path (rest path))) routed)))
        neighbours (reduce (fn [m {:keys [path]}]
                             (reduce (fn [m [a b]] (-> m (update a (fnil conj []) b) (update b (fnil conj []) a)))
                                     m (map vector path (rest path))))
                           {} routed)
        row-height (mapv (fn [r] (apply max 0 (map #(:h (size %)) r))) rows)
        place (fn [x-of]
                (reduce (fn [x-of r]
                          (let [wants (mapv (fn [id] (let [ns (keep #(get x-of %) (get neighbours id))]
                                                       (if (seq ns) (/ (apply + ns) (count ns)) (get x-of id 0))))
                                            r)]
                            (merge x-of (zipmap r (spread wants (mapv #(:w (size %)) r) gap)))))
                        x-of rows))
        start (into {} (mapcat (fn [r] (map vector r (spread (vec (repeat (count r) 0)) (mapv #(:w (size %)) r) gap))) rows))
        settled (nth (iterate place start) 4)
        ;; Long edges run straight: each placeholder aims for the line between its edge's ends,
        ;; then each row is spread again so nothing overlaps.
        straight (into {} (for [{:keys [from to path]} routed
                                :let [vias (butlast (rest path)) steps (inc (count vias))]
                                [i id] (map-indexed vector vias)]
                            [id (+ (get settled from) (* (/ (inc i) steps) (- (get settled to) (get settled from))))]))
        x-of (reduce (fn [x-of r]
                       (merge x-of (zipmap r (spread (mapv #(get straight % (get x-of %)) r) (mapv #(:w (size %)) r) gap))))
                     settled rows)
        ;; A card nearly under a card it's linked to lines up with it exactly, so their line runs
        ;; straight down between their centres: the lower card moves if its row has room, else
        ;; the upper one if its row has.
        above (reduce (fn [m {:keys [from to path]}] (if (= 2 (count path)) (update m to (fnil conj []) from) m)) {} routed)
        place-in (into {} (for [r rows [i id] (map-indexed vector r)] [id [r i]]))
        apart (fn [a b] (+ (/ (+ (:w (size a)) (:w (size b))) 2) gap))
        room? (fn [x-of id x]
                (let [[r i] (get place-in id)]
                  (and (or (zero? i) (>= (- x (get x-of (nth r (dec i)))) (apart (nth r (dec i)) id)))
                       (or (= i (dec (count r))) (>= (- (get x-of (nth r (inc i))) x) (apart id (nth r (inc i))))))))
        x-of (reduce (fn [x-of id]
                       (let [off (fn [k] (js/Math.abs (- (get x-of k) (get x-of id))))
                             near (first (sort-by off (filter #(< (off %) snap) (get above id))))]
                         (cond (nil? near) x-of
                               (room? x-of id (get x-of near)) (assoc x-of id (get x-of near))
                               (room? x-of near (get x-of id)) (assoc x-of near (get x-of id))
                               :else x-of)))
                     x-of (apply concat (rest rows)))
        left (apply min (map (fn [[id x]] (- x (/ (:w (size id)) 2))) x-of))
        right (apply max (map (fn [[id x]] (+ x (/ (:w (size id)) 2))) x-of))
        ;; Where each edge meets its cards: the lines leaving a card, and those arriving, evenly
        ;; spaced and centred along its edge, in the order of where they go to or come from, so
        ;; they don't cross. A line between neighbouring layers whose cards overlap side to side
        ;; runs straight down, the card with only that line moving its place to line up.
        reach (fn [id] (- (/ (:w (size id)) 2) port-gap))
        span (fn [id] [(- (get x-of id) (reach id)) (+ (get x-of id) (reach id))])
        straight? (fn [{:keys [from to path]}]
                    (and (= 2 (count path))
                         (<= (max (first (span from)) (first (span to))) (min (second (span from)) (second (span to))))))
        edge-key (fn [{:keys [from to]}] (str from ">" to))
        outs (group-by :from routed)
        ins (group-by :to routed)
        alone? (fn [groups id] (= 1 (count (get groups id))))
        ;; A line wants the place above the rail it runs down next, or within the span of the
        ;; card it can run straight down to.
        spread-out (fn [groups id next-id partner partner-groups]
                     (let [es (sort-by #(get x-of (next-id %)) (get groups id))
                           wants (into {} (keep-indexed (fn [i e]
                                                          (cond (contains? vias (next-id e)) [i [(get x-of (next-id e)) (get x-of (next-id e))]]
                                                                (and (straight? e) (alone? partner-groups (get e partner))) [i (span (get e partner))]))
                                                        es))]
                       (zipmap (map edge-key es) (ports (get x-of id) (count es) (reach id) port-gap wants))))
        out-x (apply merge (for [id (keys outs)] (spread-out outs id #(second (:path %)) :to ins)))
        in-x (apply merge (for [id (keys ins)] (spread-out ins id #(nth (:path %) (- (count (:path %)) 2)) :from outs)))
        within? (fn [x id] (let [[lo hi] (span id)] (<= (- lo 0.01) x (+ hi 0.01))))
        ends (into {} (for [{:keys [from to] :as e} routed
                            :let [k (edge-key e) o (get out-x k) i (get in-x k)
                                  [ox ix] (cond
                                            (not (straight? e)) [o i]
                                            (and (alone? outs from) (alone? ins to))
                                            (let [mid (/ (+ (max (first (span from)) (first (span to)))
                                                            (min (second (span from)) (second (span to)))) 2)]
                                              [mid mid])
                                            (and (alone? outs from) (within? i from)) [i i]
                                            (and (alone? ins to) (within? o to)) [o o]
                                            :else [o i])]]
                        [k [(- ox left) (- ix left)]]))
        ys (vec (reductions + (/ (first row-height) 2)
                            (map (fn [i] (+ (/ (nth row-height i) 2) rank-gap (/ (nth row-height (inc i)) 2)))
                                 (range (dec depth)))))
        at (fn [id] {:x (- (get x-of id) left) :y (nth ys (get all-layer id))})
        routes (vec (for [{:keys [from to path] :as e} routed :let [[sx ex] (get ends (edge-key e))]]
                      (route (assoc (update (at from) :y + (/ (:h (size from)) 2)) :x sx)
                             (for [id (butlast (rest path)) :let [{:keys [x y]} (at id) h (nth row-height (get all-layer id))]]
                               {:x x :top (- y (/ h 2)) :bottom (+ y (/ h 2))})
                             (assoc (update (at to) :y - (/ (:h (size to)) 2)) :x ex)
                             (for [id ids :when (not (contains? #{from to} id))] (merge (at id) (size id))))))
        ds (paths (map (fn [ps] (conj (vec (butlast ps)) (update (last ps) :y - arrow))) routes)
                  {:bottoms (map (fn [l] (+ (nth ys l) (/ (nth row-height l) 2))) (range depth))
                   :tops (map (fn [l] (- (nth ys l) (/ (nth row-height l) 2) arrow)) (range depth))})]
    {:nodes (into {} (map (fn [id] [id (at id)]) ids))
     :edges (vec (map (fn [{:keys [from to]} points d] {:from from :to to :points points :d d}) routed routes ds))
     :width (- right left)
     :height (+ (last ys) (/ (last row-height) 2))}))

(defn route
  "The points of an edge from start to end that passes the rails {:x :top :bottom}, one for each
  layer it crosses: the line runs straight down a rail beside the cards in that layer, unless it
  can reach a later rail, or the end, in one piece that touches no card {:x :y :w :h}."
  [start rails end cards]
  (let [clear? (fn [a b] (not-any? (fn [[[p c1 c2 q] t]]
                                     (let [u (- 1 t)
                                           at (fn [k] (+ (* u u u (get p k)) (* 3 u u t (get c1 k)) (* 3 u t t (get c2 k)) (* t t t (get q k))))]
                                       (some (fn [{:keys [x y w h]}]
                                               (and (< (- x (/ w 2) 4) (at :x) (+ x (/ w 2) 4))
                                                    (< (- y (/ h 2) 4) (at :y) (+ y (/ h 2) 4))))
                                             cards)))
                                   (for [c (piece a b) i (range 1 13)] [c (/ i 12)])))]
    (loop [from start rails (vec rails) out [start]]
      (if (or (empty? rails) (clear? from end))
        (conj out end)
        (let [i (or (last (filter #(clear? from {:x (:x (nth rails %)) :y (:top (nth rails %))}) (range (count rails)))) 0)
              {:keys [x top bottom]} (nth rails i)]
          (recur {:x x :y bottom} (subvec rails (inc i)) (conj out {:x x :y top} {:x x :y bottom})))))))
