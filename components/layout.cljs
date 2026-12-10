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

(defn layout
  "Coordinates for nodes {id {:w :h}} and edges [[from to]]: node centres, each edge's points
  from the bottom of its source to the top of its target, and the size of the whole."
  [nodes edges {:keys [gap rank-gap via-width] :or {gap 24 rank-gap 44 via-width 12}}]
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
        ys (vec (reductions + (/ (first row-height) 2)
                            (map (fn [i] (+ (/ (nth row-height i) 2) rank-gap (/ (nth row-height (inc i)) 2)))
                                 (range (dec depth)))))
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
        left (apply min (map (fn [[id x]] (- x (/ (:w (size id)) 2))) x-of))
        right (apply max (map (fn [[id x]] (+ x (/ (:w (size id)) 2))) x-of))
        at (fn [id] {:x (- (get x-of id) left) :y (nth ys (get all-layer id))})]
    {:nodes (into {} (map (fn [id] [id (at id)]) ids))
     :edges (vec (for [{:keys [from to path]} routed]
                   {:from from :to to
                    :points (vec (concat [(update (at from) :y + (/ (:h (size from)) 2))]
                                         (map at (butlast (rest path)))
                                         [(update (at to) :y - (/ (:h (size to)) 2))]))}))
     :width (- right left)
     :height (+ (last ys) (/ (last row-height) 2))}))

(defn curve
  "An SVG path through points, as one smooth curve (Catmull-Rom, as cubic Béziers) that leaves its
  source and reaches its target vertically, as dot's splines do."
  [points]
  (let [ps (vec points)
        n (count ps)
        ;; At the ends the curve is pulled straight down, so it leaves and arrives vertically.
        tangent (fn [i] (if (or (zero? i) (= i (dec n)))
                          {:x 0 :y (* 1.5 (- (:y (nth ps (min (dec n) (inc i)))) (:y (nth ps (max 0 (dec i))))))}
                          {:x (/ (- (:x (nth ps (inc i))) (:x (nth ps (dec i)))) 2)
                           :y (/ (- (:y (nth ps (inc i))) (:y (nth ps (dec i)))) 2)}))]
    (str "M" (:x (first ps)) " " (:y (first ps))
         (apply str (for [i (range (dec n))
                          :let [a (nth ps i) b (nth ps (inc i)) ta (tangent i) tb (tangent (inc i))]]
                      (str " C" (+ (:x a) (/ (:x ta) 3)) " " (+ (:y a) (/ (:y ta) 3)) " "
                           (- (:x b) (/ (:x tb) 3)) " " (- (:y b) (/ (:y tb) 3)) " " (:x b) " " (:y b)))))))
