(ns layout-test
  (:require ["node:assert/strict" :as assert]
            ["./layout.mjs" :as layout]))

(def failures (atom 0))

(defn check [name f]
  (try (f) (println "ok  " name)
       (catch :default e (swap! failures inc) (println "FAIL" name "-" (.-message e)))))

(defn- samples
  "Points along an SVG path of M, L and C commands."
  [d]
  (let [tokens (re-seq #"[MLC]|-?[\d.]+(?:e-?\d+)?" d)]
    (loop [ts tokens at nil out []]
      (if (empty? ts)
        out
        (let [[c & more] ts
              n (fn [k] (mapv js/parseFloat (take k more)))]
          (case c
            "M" (let [[x y] (n 2)] (recur (drop 2 more) {:x x :y y} (conj out {:x x :y y})))
            "L" (let [[x y] (n 2) b {:x x :y y}]
                  (recur (drop 2 more) b (into out (for [i (range 1 21) :let [t (/ i 20)]]
                                                     {:x (+ (:x at) (* t (- x (:x at)))) :y (+ (:y at) (* t (- y (:y at))))}))))
            "C" (let [[x1 y1 x2 y2 x3 y3] (n 6)
                      bez (fn [a b c e t] (let [u (- 1 t)] (+ (* u u u a) (* 3 u u t b) (* 3 u t t c) (* t t t e))))]
                  (recur (drop 6 more) {:x x3 :y y3}
                         (into out (for [i (range 1 41) :let [t (/ i 40)]]
                                     {:x (bez (:x at) x1 x2 x3 t) :y (bez (:y at) y1 y2 y3 t)}))))))))))

(defn- cross [a b c] (- (* (- (:x b) (:x a)) (- (:y c) (:y b))) (* (- (:y b) (:y a)) (- (:x c) (:x b)))))
(defn- dist [a b] (js/Math.hypot (- (:x b) (:x a)) (- (:y b) (:y a))))

(defn- bends
  "The curvature at each sample of a path, from the circle through it and its neighbours."
  [ps]
  (let [ps (vec (keep-indexed (fn [i p] (when (or (zero? i) (> (dist p (nth ps (dec i))) 1e-6)) p)) ps))]
    (for [[a b c] (partition 3 1 ps)]
      (/ (* 2 (js/Math.abs (cross a b c))) (* (dist a b) (dist b c) (dist a c))))))

(defn- inside? [{:keys [x y]} {cx :x cy :y} {:keys [w h]}]
  (and (< (- cx (/ w 2)) x (+ cx (/ w 2))) (< (- cy (/ h 2)) y (+ cy (/ h 2)))))

(defn- crosses? [ps qs]
  (let [turn (fn [a b c] (js/Math.sign (cross a b c)))]
    (some (fn [[[a b] [c d]]]
            (and (not= (turn a b c) (turn a b d)) (not= (turn c d a) (turn c d b))))
          (for [s (partition 2 1 ps) t (partition 2 1 qs)] [s t]))))

(def card {:w 230 :h 80})

;; A blocker whose arrow passes the ticket it also blocks, on the way to the one below.
(def passing (layout/layout {"A" card "B" card "C" card "D" card} [["A" "B"] ["B" "C"] ["A" "C"] ["D" "C"]] {}))

(defn- arrival [{:keys [points]}] (:x (last points)))
(defn- departure [{:keys [points]}] (:x (first points)))

(def tall {:w 230 :h 98})

(def milestone
  ;; A copy of a real milestone's graph.
  [{"2891" tall "2826" card "2829" tall "2830" card "2916" card "2828" tall "2914" card "2913" card
    "2892" card "2887" card "2882" tall "2881" card}
   [["2891" "2826"] ["2891" "2829"] ["2891" "2830"] ["2829" "2916"] ["2829" "2828"] ["2916" "2828"]
    ["2828" "2914"] ["2913" "2914"] ["2892" "2913"] ["2892" "2914"] ["2887" "2882"] ["2887" "2881"]]])

(check "no line runs through a card it doesn't join"
  #(doseq [[nodes edges] [[{"A" card "B" card "C" card "D" card} [["A" "B"] ["B" "C"] ["A" "C"] ["D" "C"]]]
                          milestone
                          [{"A" card "B" card "C" card "D" card "E" card} [["A" "B"] ["B" "C"] ["C" "D"] ["A" "D"] ["E" "B"]]]]
           :let [{placed :nodes lines :edges} (layout/layout nodes edges {:arrow 8})]
           {:keys [from to d]} lines
           p (samples d)
           [k at] placed :when (not (contains? #{from to} k))]
     (assert/ok (not (inside? p at (get nodes k))) (str from "→" to " runs through " k " at " (:x p) "," (:y p)))))

(def rows-around {:bottoms [0 124] :tops [44 168] :widest 600})

(check "with nothing in the way, a long edge sweeps straight to its target"
  #(assert/deepEqual
    (layout/route {:x 0 :y 0} [{:x 140 :top 44 :bottom 124}] {:x 300 :y 168} [{:x -200 :y 84 :w 230 :h 80}] rows-around)
    [{:x 0 :y 0} {:x 300 :y 168}]))

(check "a long edge that can't sweep past a card takes the rail beside it"
  #(assert/deepEqual
    (layout/route {:x 0 :y 0} [{:x 140 :top 44 :bottom 124}] {:x 0 :y 168} [{:x 0 :y 84 :w 230 :h 80}] rows-around)
    [{:x 0 :y 0} {:x 140 :y 44} {:x 140 :y 124} {:x 0 :y 168}]))

(check "cards that overlap side to side are joined by a straight line down"
  #(doseq [{:keys [from to d]} (:edges (layout/layout {"A" card "B" card "C" card} [["A" "B"] ["A" "C"]] {}))]
     (assert/equal (count (set (map (fn [p] (js/Math.round (:x p))) (samples d)))) 1 (str from "→" to " " d))))

(check "lines arriving at or leaving one card don't cross"
  #(let [{edges :edges} (layout/layout {"P" card "M" card "L" card "T" card "X" card}
                                       [["P" "M"] ["M" "T"] ["P" "T"] ["X" "L"] ["L" "T"]] {})]
     (doseq [e edges f edges :when (and (not= e f) (or (= (:to e) (:to f)) (= (:from e) (:from f))))]
       (assert/ok (not (crosses? (samples (:d e)) (samples (:d f)))) (str (:from e) "→" (:to e) " crosses " (:from f) "→" (:to f))))))

(defn- even-and-centred [xs centre]
  (let [xs (sort xs) steps (map - (rest xs) xs)]
    (assert/ok (every? #(< (js/Math.abs (- % (first steps))) 0.01) steps) (str "spaced " (js/JSON.stringify (vec steps))))
    (assert/ok (< (js/Math.abs (- (/ (reduce + xs) (count xs)) centre)) 0.01) (str (js/JSON.stringify (vec xs)) " not centred on " centre))))

(check "lines arriving at a card are evenly spaced and centred on it"
  #(let [{placed :nodes edges :edges} (layout/layout {"L" card "M" card "R" card "T" card} [["L" "T"] ["M" "T"] ["R" "T"]] {})]
     (even-and-centred (map arrival edges) (:x (get placed "T")))))

(check "lines leaving a card are evenly spaced and centred on it, the one to the card below it straight down"
  #(let [{placed :nodes edges :edges} (layout/layout {"A" card "L" card "M" card "R" card} [["A" "L"] ["A" "M"] ["A" "R"]] {})]
     (even-and-centred (map departure edges) (:x (get placed "A")))
     (let [{:keys [d]} (first (filter (fn [e] (= "M" (:to e))) edges))]
       (assert/equal (count (set (map (fn [p] (js/Math.round (:x p))) (samples d)))) 1))))

(check "places along a card spread out when that keeps lines straight"
  #(let [{placed :nodes edges :edges} (layout/layout {"L" card "M" card "R" card "T" {:w 600 :h 80}} [["L" "T"] ["M" "T"] ["R" "T"]] {})]
     (even-and-centred (map arrival edges) (:x (get placed "T")))
     (doseq [{:keys [from d]} edges]
       (assert/equal (count (set (map (fn [p] (js/Math.round (:x p))) (samples d)))) 1 (str from "→T bends")))))

(def band-rows {:bottoms [0] :tops [300]})

(check "lines crossing a gap between rows run level across it, each at its own height, without crossing"
  #(let [[a b] (layout/paths [[{:x 0 :y 0} {:x 400 :y 300}] [{:x 60 :y 0} {:x 460 :y 300}]] band-rows)
         level (fn [d] (let [ys (map :y (filter (fn [p] (<= 180 (:x p) 280)) (samples d)))]
                         (assert/ok (< (- (apply max ys) (apply min ys)) 0.5) (str "not level in " d))
                         (first ys)))]
     (assert/ok (> (level a) (level b)) (str "the line starting left must cross below: " (level a) " vs " (level b)))))

;; Two lines going left: they start 100 apart and end 40 apart.
(check "two lines crossing a gap together are as far apart across it as at their closest ends"
  #(let [level (fn [d] (:y (first (filter (fn [p] (<= 150 (:x p) 250)) (samples d)))))
         [a b] (map level (layout/paths [[{:x 400 :y 0} {:x 40 :y 300}] [{:x 300 :y 0} {:x 0 :y 300}]] band-rows))]
     (assert/equal (js/Math.round (js/Math.abs (- a b))) 40)))

(check "a line from a card shorter than its row crosses the same gap as the others"
  #(let [level (fn [d] (:y (first (filter (fn [p] (<= 150 (:x p) 250)) (samples d)))))
         [a b] (map level (layout/paths [[{:x 400 :y -20} {:x 40 :y 300}] [{:x 300 :y 0} {:x 0 :y 300}]] band-rows))]
     (assert/equal (js/Math.round (js/Math.abs (- a b))) 40)))

(check "a line turns the same across a tall gap as across a short one"
  #(let [sharpest (fn [rows] (apply max (bends (samples (first (layout/paths [[{:x 0 :y 0} {:x 300 :y (first (:tops rows))}]] rows))))))
         tall (sharpest band-rows) short (sharpest {:bottoms [0] :tops [36]})]
     (assert/ok (< (js/Math.abs (- tall short)) (* 0.05 short)) (str "radius " (/ 1 tall) " vs " (/ 1 short)))))

(check "every bend eases in from straight"
  #(doseq [d (concat (layout/paths [[{:x 0 :y 0} {:x 300 :y 300}] [{:x 0 :y 0} {:x -40 :y 300}]] band-rows)
                     (map :d (:edges passing)))
           :let [ks (vec (bends (samples d))) most (apply max 0 ks)]]
     (assert/ok (every? (fn [[a b]] (<= (js/Math.abs (- a b)) (* 0.25 most))) (partition 2 1 ks)) (str "sudden bend in " d))))

(check "a long edge leaves its card straight above the rail beside the card it passes, so it hardly jogs"
  #(let [{:keys [points]} (first (filter (fn [e] (= ["A" "C"] [(:from e) (:to e)])) (:edges passing)))]
     (assert/ok (every? (fn [[p q]] (< (js/Math.abs (- (:x q) (:x p))) 16)) (partition 2 1 points)) (js/JSON.stringify points))))

(def dispatch
  ;; The shape of a real milestone: a blocker over three tickets, the middle one over a ticket
  ;; that both it and the one between them block.
  (layout/layout {"T1" card "T2" card "T3" card "T4" card "T5" card "T6" card}
                 [["T1" "T2"] ["T1" "T3"] ["T1" "T4"] ["T3" "T5"] ["T3" "T6"] ["T5" "T6"]] {}))

(check "a card nearly under a card it's linked to lines up with it exactly"
  #(let [{placed :nodes} dispatch]
     (assert/ok (< (js/Math.abs (- (:x (get placed "T3")) (:x (get placed "T1")))) 0.01)
                (str "T1 at " (:x (get placed "T1")) ", T3 at " (:x (get placed "T3"))))))

(check "lining cards up never crowds them"
  #(let [{placed :nodes} dispatch
         rows (vals (group-by :y (vals placed)))]
     (doseq [r rows [a b] (partition 2 1 (sort-by :x r))]
       (assert/ok (>= (- (:x b) (:x a)) (+ 230 24 -0.01)) (str (:x a) " and " (:x b))))))

(when (pos? @failures) (js/process.exit 1))
