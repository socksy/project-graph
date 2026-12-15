(ns layout-test
  (:require ["node:assert/strict" :as assert]
            ["./layout.mjs" :as layout]))

(def failures (atom 0))

(defn check [name f]
  (try (f) (println "ok  " name)
       (catch :default e (swap! failures inc) (println "FAIL" name "-" (.-message e)))))

(defn- samples
  "Points along an SVG path of cubics, as curve draws it."
  [d]
  (let [nums (mapv js/parseFloat (re-seq #"-?[\d.]+(?:e-?\d+)?" d))
        cubics (partition 6 (drop 2 nums))]
    (vec (mapcat (fn [[x0 y0] [x1 y1 x2 y2 x3 y3]]
                   (for [i (range 0 20) :let [t (/ i 20) u (- 1 t)
                                              at (fn [a b c e] (+ (* u u u a) (* 3 u u t b) (* 3 u t t c) (* t t t e)))]]
                     {:x (at x0 x1 x2 x3) :y (at y0 y1 y2 y3)}))
                 (cons (take 2 nums) (map (fn [c] (drop 4 c)) cubics))
                 cubics))))

(defn- inside? [{:keys [x y]} {cx :x cy :y} {:keys [w h]}]
  (and (< (- cx (/ w 2)) x (+ cx (/ w 2))) (< (- cy (/ h 2)) y (+ cy (/ h 2)))))

(def card {:w 230 :h 80})

;; A blocker whose arrow passes the ticket it also blocks, on the way to the one below.
(def passing (layout/layout {"A" card "B" card "C" card "D" card} [["A" "B"] ["B" "C"] ["A" "C"] ["D" "C"]] {}))

(check "an edge that skips a layer curves round the card in that layer, not through it"
  #(let [{placed :nodes edges :edges} passing]
     (doseq [{:keys [from to points]} edges
             p (samples (layout/curve points))
             [k at] placed :when (not (contains? #{from to} k))]
       (assert/ok (not (inside? p at card)) (str from "→" to " runs through " k " at " (:x p) "," (:y p))))))

(check "with nothing in the way, a long edge sweeps straight to its target"
  #(assert/deepEqual
    (layout/route {:x 0 :y 0} [{:x 140 :top 44 :bottom 124}] {:x 300 :y 168} [{:x -200 :y 84 :w 230 :h 80}])
    [{:x 0 :y 0} {:x 300 :y 168}]))

(check "a long edge that can't sweep past a card takes the rail beside it"
  #(assert/deepEqual
    (layout/route {:x 0 :y 0} [{:x 140 :top 44 :bottom 124}] {:x 0 :y 168} [{:x 0 :y 84 :w 230 :h 80}])
    [{:x 0 :y 0} {:x 140 :y 44} {:x 140 :y 124} {:x 0 :y 168}]))

(defn- cubics [d]
  (let [nums (mapv js/parseFloat (re-seq #"-?[\d.]+(?:e-?\d+)?" d))]
    (map (fn [[x0 y0] [x1 y1 x2 y2 x3 y3]] [{:x x0 :y y0} {:x x1 :y y1} {:x x2 :y y2} {:x x3 :y y3}])
         (cons (take 2 nums) (map (fn [c] (drop 4 c)) (partition 6 (drop 2 nums))))
         (partition 6 (drop 2 nums)))))

(defn- cross [a b c] (- (* (- (:x b) (:x a)) (- (:y c) (:y b))) (* (- (:y b) (:y a)) (- (:x c) (:x b)))))

(def wiggly (layout/curve [{:x 0 :y 0} {:x 100 :y 60} {:x 100 :y 140} {:x 40 :y 200}]))

(check "a curve leaves and reaches every point it passes through vertically"
  #(let [cs (vec (cubics wiggly))]
     (doseq [[_ c1] (take-nth 2 cs)] (assert/ok (contains? #{0 100} (:x c1))))
     (assert/equal (:x (second (first cs))) 0)
     (assert/equal (:x (nth (last cs) 2)) 40)))

(check "the curve's bend grows from nothing wherever pieces meet, so straight runs ease into curves"
  #(doseq [[p0 p1 p2 p3] (cubics wiggly)]
     (assert/ok (< (js/Math.abs (cross p0 p1 p2)) 1e-6) "bend at the start of a piece")
     (assert/ok (< (js/Math.abs (cross p1 p2 p3)) 1e-6) "bend at the end of a piece")))

(check "cards that overlap side to side are joined by a straight line down"
  #(doseq [{:keys [from to points]} (:edges (layout/layout {"A" card "B" card "C" card} [["A" "B"] ["A" "C"]] {}))]
     (assert/equal (count (set (map :x points))) 1 (str from "→" to " " (js/JSON.stringify points)))))

(defn- crosses? [ps qs]
  (let [turn (fn [a b c] (js/Math.sign (cross a b c)))]
    (some (fn [[[a b] [c d]]]
            (and (not= (turn a b c) (turn a b d)) (not= (turn c d a) (turn c d b))))
          (for [s (partition 2 1 ps) t (partition 2 1 qs)] [s t]))))

(check "lines arriving at or leaving one card each have their own place on its edge, and don't cross"
  #(let [{edges :edges} (layout/layout {"P" card "M" card "L" card "T" card "X" card}
                                       [["P" "M"] ["M" "T"] ["P" "T"] ["X" "L"] ["L" "T"]] {})]
     (doseq [e edges f edges :when (and (not= e f) (or (= (:to e) (:to f)) (= (:from e) (:from f))))]
       (assert/ok (not (crosses? (samples (layout/curve (:points e))) (samples (layout/curve (:points f)))))
                  (str (:from e) "→" (:to e) " crosses " (:from f) "→" (:to f))))))

(when (pos? @failures) (js/process.exit 1))
