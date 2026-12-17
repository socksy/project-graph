;; Hiccup to DOM: [:tag {attributes} children...], with strings and numbers as text, nil skipped,
;; and nested lists of children flattened. Attributes starting with on- are event handlers.
(ns html)

(def ^:private svg-ns "http://www.w3.org/2000/svg")

(defn- element? [h] (and (array? h) (not (list? h)) (string? (first h))))

(defn- children-of [h]
  (let [[_ attrs & more] h]
    (if (and (some? attrs) (not (array? attrs)) (object? attrs)) more (rest h))))

(defn- attrs-of [h]
  (let [attrs (second h)]
    (when (and (some? attrs) (not (array? attrs)) (object? attrs)) attrs)))

(defn- set-attr! [el k v]
  (cond (.startsWith k "on-") (.addEventListener el (subs k 3) v)
        (= k "style") (if (string? v) (.setAttribute el "style" v)
                          (doseq [[p x] v] (.setProperty (.-style el) p x)))
        (true? v) (.setAttribute el k "")
        (or (false? v) (nil? v)) nil
        :else (.setAttribute el k (str v))))

(defn node
  "A DOM node for some hiccup. ns is the parent's namespace, so children of svg are SVG."
  ([h] (node h nil))
  ([h ns]
   (cond
     (nil? h) (js/document.createTextNode "")
     (or (string? h) (number? h)) (js/document.createTextNode (str h))
     (element? h)
     (let [tag (first h)
           ns* (if (= tag "svg") svg-ns ns)
           el (if ns* (js/document.createElementNS ns* tag) (js/document.createElement tag))]
       (doseq [[k v] (attrs-of h)] (set-attr! el k v))
       (doseq [c (children-of h)] (.append el (node c ns*)))
       el)
     :else (let [frag (js/document.createDocumentFragment)]
             (doseq [c h] (.append frag (node c ns)))
             frag))))

(defn render!
  "Replaces el's content with the hiccup, keeping keyboard focus on the element with the same
  data-focus-id, else the same data-key, if there was one, and the scroll position of each element
  with the same data-keep-scroll."
  [el h]
  (let [active js/document.activeElement
        had-focus (.contains el active)
        scrolls (vec (map (fn [e] [(.getAttribute e "data-keep-scroll") (.-scrollTop e)])
                          (.querySelectorAll el "[data-keep-scroll]")))]
    (.replaceChildren el (node h))
    (doseq [[k top] scrolls]
      (when-let [e (.querySelector el (str "[data-keep-scroll=\"" (js/CSS.escape k) "\"]"))]
        (set! (.-scrollTop e) top)))
    (when had-focus
      (some-> (some (fn [attr] (when-let [v (.getAttribute active attr)]
                                 (.querySelector el (str "[" attr "=\"" (js/CSS.escape v) "\"]"))))
                    ["data-focus-id" "data-key"])
              (.focus #js {:preventScroll true})))))
