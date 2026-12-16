;; Pinch, or Cmd/Ctrl with = - 0, to zoom the board in from its own size, leaving the header and
;; overlays as they are. Safari's WebKit sends a pinch as gesture events, Chrome as a wheel with
;; ctrlKey, and the Linux app as calls to window.pinch, since WebKitGTK keeps pinches to itself;
;; either way the point under the fingers stays put. The board is scaled rather than zoomed, so it
;; magnifies as it is instead of laying out again.
(ns zoom)

(def ^:private lo 1)
(def ^:private hi 3)

(defn- main [] (js/document.getElementById "slot-main"))

(defn- current [] (let [z (js/parseFloat (.. (main) -dataset -zoom))] (if (js/isNaN z) 1 z)))

(defn- scale! [z]
  (let [el (main)]
    (set! (.. el -dataset -zoom) z)
    (set! (.. el -style -transformOrigin) "0 0")
    (set! (.. el -style -transform) (str "scale(" z ")"))))

(defn- zoom-to! [z x y]
  (let [el (main) z0 (current) z (max lo (min hi z))
        r (.getBoundingClientRect el) dx (- x (.-left r)) dy (- y (.-top r))]
    (scale! z)
    (js/sessionStorage.setItem "zoom" z)
    (js/scrollBy (- (* dx (/ z z0)) dx) (- (* dy (/ z z0)) dy))))

;; Lasts until the window closes, so a reload after the server restarts keeps it.
(defn- start! [_]
  (when-let [z (js/sessionStorage.getItem "zoom")] (scale! (js/parseFloat z)))
  (let [from (atom 1)]
    (js/addEventListener "gesturestart" (fn [e] (.preventDefault e) (reset! from (current))))
    (js/addEventListener "gesturechange" (fn [e] (.preventDefault e) (zoom-to! (* @from (.-scale e)) (.-clientX e) (.-clientY e))))
    (js/addEventListener "gestureend" (fn [e] (.preventDefault e)))
    (set! js/window.pinch (fn [phase scale x y]
                            (if (= "begin" phase) (reset! from (current)) (zoom-to! (* @from scale) x y)))))
  (js/addEventListener "keydown"
                       (fn [e] (when-let [z (and (or (.-metaKey e) (.-ctrlKey e)) (not (.-altKey e))
                                                 (get {"=" (* (current) 1.25) "+" (* (current) 1.25) "-" (/ (current) 1.25) "0" lo} (.-key e)))]
                                 (.preventDefault e)
                                 (zoom-to! z (/ js/innerWidth 2) (/ js/innerHeight 2)))))
  (js/addEventListener "wheel"
                       (fn [e] (when (.-ctrlKey e)
                                 (.preventDefault e)
                                 (zoom-to! (* (current) (js/Math.exp (/ (- (.-deltaY e)) 100))) (.-clientX e) (.-clientY e))))
                       #js {:passive false}))

(def component
  {:name "zoom"
   :page {:sources [{:name "zoom" :start start!}]}})
