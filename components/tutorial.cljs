;; A short tour, started by name (SPC SPC tutorial): a Linear API key first, then the parts of the
;; page that aren't obvious, like holding the middle of the click menu and the SPC rings. Each step
;; marks what to click or press and moves on once it has been done. Until the tour is taken or
;; dismissed, a short note under the middle of the page says it's there.
(ns tutorial)

(def ^:private mac? (some-> js/globalThis.navigator .-platform (.includes "Mac")))
(defn- q [sel] (js/document.querySelector sel))
(defn- shown? [sel] (some? (q sel)))
(defn- key-set? [ctx] (some? ((:setting ctx) "linear-key")))
(defn- settings-open? [ctx] (true? ((:current ctx) "settings-ui" "settings/open")))

(defn- a-ticket []
  (or (q "#slot-main .card.focused") (q "#slot-main .yours .card") (q "#slot-main .card:not(.stub)")))

(defn- rect [el] (let [r (.getBoundingClientRect el)] {:left (.-left r) :top (.-top r) :right (.-right r) :bottom (.-bottom r)}))

(defn- beside-settings
  "The settings panel's sides at the height of an element in it, so the callout sits beside the panel, level with the element."
  [sel]
  (let [panel (q ".settings") el (q sel)]
    (when (and panel el) (assoc (rect el) :left (:left (rect panel)) :right (:right (rect panel))))))

(defn- picked-after-spc?
  "Whether the keys last typed were SPC and a key it took, such as a group, so the ring step stays up
  while it's being read and doesn't need a command to run."
  [_]
  (let [k (q "#keys:not([hidden])")]
    (and k (= "SPC" (some-> (.querySelector k "kbd") .-textContent))
         (< 1 (.-length (.querySelectorAll k "kbd"))) (nil? (.querySelector k ".bad")))))

(def steps
  [{:spot #(q ".view-settings-button button")
    :text (list "Add your Linear key: click " [:b "Settings"] " (" [:kbd (if mac? "⌘," "Ctrl+,")] ").")
    :done? #(or (key-set? %) (settings-open? %))}
   {:spot #(q "#setting-linear-key") :near #(beside-settings "#setting-linear-key") :sides [:left]
    :text (list "Paste a Linear API key, from Linear's " [:b "Settings → Security & access"] ".")
    :done? key-set?}
   {:spot #(q ".settings > header button")
    :text (list "Saved. Click " [:b "Done"] ".")
    :done? #(not (settings-open? %))}
   {:spot #(q ".view-projects select")
    :text "Pick a project."
    :done? #(shown? "#slot-main .card")}
   {:spot a-ticket
    :text "Click a ticket to open its menu."
    :done? #(shown? "#pie.on")}
   ;; A hold that's refused (no sessions, nothing to start one on) says why in a toast, and the tour goes on.
   {:spot #(q "#pie.on .hub") :near #(some-> (q "#pie.on") rect)
    :text (list [:b "Press and hold"] " the middle to see its agent sessions.")
    :done? #(or (shown? "#list:not([hidden])") (shown? "#toast.on"))
    :gone? #(not (shown? "#pie.on"))}
   ;; The list focuses its first button, which Space would press, so it closes before the next step.
   {:spot #(q "#list:not([hidden])")
    :text (list [:kbd "Esc"] " closes it.")
    :done? #(not (shown? "#list:not([hidden])"))
    :gone? #(not (shown? "#list:not([hidden])"))}
   {:text (list "Press " [:kbd "Space"] ", then " [:kbd "o"] ": the group for opening things.")
    :done? picked-after-spc?}
   {:text (list [:kbd "Esc"] " closes it. " [:kbd "SPC"] " " [:kbd "SPC"] " finds any command by name.")
    :done? #(shown? "#palette:not([hidden])")}
   {:text (list "Done. " [:kbd "?"] " shows every key.")
    :done? (constantly false)}])

(defn past
  "From step j, the first step that pred doesn't hold for, stopping at the last."
  [steps j pred]
  (if (and (< j (dec (count steps))) (pred (nth steps j))) (recur steps (inc j) pred) j))

(defn advance
  "The step to show after step i: past every step that is already done; or back one when what
  step i needs has gone, such as the menu it's about having been closed."
  [steps i done? gone?]
  (let [j (past steps i done?)]
    (if (and (= i j) (pos? i) (gone? (nth steps i))) (dec i) j)))

(defn skip
  "The step Next goes to from step i: the next one, passing any whose need has already gone, such as a menu that isn't open."
  [steps i gone?]
  (past steps (inc i) gone?))

(defn back
  "The step Back goes to from step i: the one before, passing any whose need has gone, but never before from."
  [steps i from gone?]
  (loop [j (dec i)] (if (and (> j from) (gone? (nth steps j))) (recur (dec j)) j)))

(defn place
  "Where a w by h box goes beside a rect so that it doesn't cover it: below, above, left or right,
  the first of sides (all four when nil) that fits a vw by vh window; nil when none does."
  [{:keys [left top right bottom]} w h vw vh sides]
  (let [m 12
        clamp (fn [v hi] (max m (min v hi)))
        x (clamp (- (/ (+ left right) 2) (/ w 2)) (- vw w m))
        y (clamp (- (/ (+ top bottom) 2) (/ h 2)) (- vh h m))
        fits {:below (when (<= (+ bottom m h m) vh) [x (+ bottom m)])
              :above (when (>= (- top m h) m) [x (- top m h)])
              :left (when (>= (- left m w) m) [(- left m w) y])
              :right (when (<= (+ right m w m) vw) [(+ right m) y])}]
    (some #(get fits %) (or sides [:below :above :left :right]))))

(defn- step-of [ctx] ((:current ctx) "tutorial" "tutorial/step"))
;; A step gone back to is held: it stays up, done or not, until Next.
(defn- go!
  ([ctx i] (go! ctx i false))
  ([ctx i held] ((:record! ctx) [{:e "tutorial" :a "tutorial/step" :v i} {:e "tutorial" :a "tutorial/held" :v (when held true)}])))

(defn- position!
  "The callout beside what its step points at, and the ring round it. With nothing to point at, it sits
  beside the keyboard ring or command list when one is open, else just under the middle, where the ring opens."
  [{:keys [spot near sides]}]
  (when-let [box (q "#tour")]
    (let [target (when spot (spot))
          anchor (or (when near (near)) (some-> (or target (q "#ring.on") (q "#palette:not([hidden])")) rect))
          ring (q "#tour-spot")
          w (.-offsetWidth box) h (.-offsetHeight box) vw js/innerWidth vh js/innerHeight
          [x y] (or (when anchor (place anchor w h vw vh sides)) [(/ (- vw w) 2) (+ (/ vh 2) 24)])]
      (set! (.. box -style -left) (str x "px")) (set! (.. box -style -top) (str y "px"))
      (.add (.-classList box) "placed")
      (when ring
        (set! (.-hidden ring) (nil? target))
        (when target
          (let [{:keys [left top right bottom]} (rect target)]
            (set! (.-cssText (.-style ring)) (str "left:" (- left 5) "px;top:" (- top 5) "px;width:" (+ (- right left) 10) "px;height:" (+ (- bottom top) 10) "px"))))))))

(defn- done [ctx] #((:done? %) ctx))
(defn- gone [ctx] #(when-let [g (:gone? %)] (g ctx)))

(def ^:private running (atom false))

(defn- tick!
  "Each frame while the tour runs: on past what's been done, unless the step is held, then the callout where it belongs."
  [ctx]
  (if-let [i (step-of ctx)]
    (let [j (if ((:current ctx) "tutorial" "tutorial/held") i (advance steps i (done ctx) (gone ctx)))]
      (when (not= i j) (go! ctx j))
      (position! (nth steps j))
      (js/requestAnimationFrame #(tick! ctx)))
    (reset! running false)))

;; Steps already done when the tour starts, such as a key already set, aren't counted.
(defn- start! [ctx]
  (let [from (past steps 0 (done ctx))]
    ((:record! ctx) [{:e "tutorial" :a "tutorial/seen" :v true} {:e "tutorial" :a "tutorial/from" :v from}
                     {:e "tutorial" :a "tutorial/step" :v from} {:e "tutorial" :a "tutorial/held" :v nil}]))
  (when-not @running (reset! running true) (tick! ctx)))

(defn- stop! [ctx] (go! ctx nil))

;; Buttons that keep focus where it was, so the selected ticket stays selected.
(defn- button [attrs label] [:button (merge {:type "button" :on-mousedown (fn [e] (.preventDefault e))} attrs) label])

(defn- callout [ctx i]
  (let [{:keys [text]} (nth steps i) last? (= i (dec (count steps)))
        from (min i (or ((:current ctx) "tutorial" "tutorial/from") 0))]
    (list [:div {:id "tour-spot" :hidden true}]
          [:aside {:id "tour" :role "dialog" :aria-label "Tutorial"}
           [:p text]
           [:footer
            [:small (str (inc (- i from)) " of " (- (count steps) from))]
            (when-not last? (button {:class "quiet" :on-click #(stop! ctx)} "End tour"))
            (when (> i from) (button {:class "quiet" :on-click #(go! ctx (back steps i from (gone ctx)) true)} "Back"))
            (button {:on-click #(if last? (stop! ctx) (go! ctx (skip steps i (gone ctx))))} (if last? "Done" "Next"))]])))

(defn- hint [ctx]
  [:aside {:class "tour-hint"}
   [:span "New here? Press " [:kbd "SPC"] " " [:kbd "SPC"] " and pick " [:b "tutorial"] " for a short tour."]
   (button {:on-click #(start! ctx)} "Start")
   (button {:class "quiet" :title "Hide this" :aria-label "Hide this" :on-click #((:record! ctx) [{:e "tutorial" :a "tutorial/seen" :v true}])} "×")])

(def component
  {:name "tutorial"
   :schema {"tutorial/seen" {:audience :user}}
   :rules '[[(tutorial-seen ?v) [tutorial :tutorial/seen ?v]]
            [(tutorial-step ?i) [tutorial :tutorial/step ?i]]]
   :commands {"tutorial" {:run (fn [_ ctx] (start! ctx) nil)}}
   :page
   {:views [{:name "tutorial" :slot "overlay" :watch ["tutorial-seen" "tutorial-step"]
             :render (fn [{seen "tutorial-seen" step "tutorial-step"} ctx]
                       (cond (seq step) (callout ctx (first (first step)))
                             (empty? seen) (hint ctx)))}]}
   :css "#tour,.tour-hint{z-index:60;background:var(--ink);color:var(--canvas);border-radius:12px;box-shadow:0 14px 40px rgb(0 0 0/.3),0 0 0 1px color-mix(in oklch,var(--canvas) 12%,transparent);font:14px/1.45 Inter,system-ui,sans-serif}
#tour{position:fixed;left:0;top:0;width:min(330px,calc(100vw - 24px));padding:12px 14px 10px}
#tour:not(.placed){visibility:hidden}
#tour p{margin:0 0 10px}
#tour footer,.tour-hint{display:flex;align-items:center;gap:8px}
#tour footer small{opacity:.65;margin-right:auto}
#tour kbd,.tour-hint kbd{font:600 12px ui-monospace,Menlo,monospace;padding:1px 5px;border-radius:5px;border:1px solid color-mix(in oklch,var(--canvas) 35%,transparent);background:color-mix(in oklch,var(--canvas) 12%,transparent)}
#tour button,.tour-hint button{font:inherit;font-weight:600;padding:3px 12px;border-radius:8px;border:0;background:var(--canvas);color:var(--ink);cursor:pointer}
#tour button.quiet,.tour-hint button.quiet{background:none;color:inherit;font-weight:400;opacity:.7}
#tour button.quiet:hover,.tour-hint button.quiet:hover{opacity:1}
#tour-spot{position:fixed;z-index:60;border:2px solid var(--hot);border-radius:10px;pointer-events:none;box-shadow:0 0 0 4px color-mix(in oklch,var(--hot) 25%,transparent);animation:tour-pulse 1.6s ease-in-out infinite}
@keyframes tour-pulse{50%{box-shadow:0 0 0 9px color-mix(in oklch,var(--hot) 0%,transparent)}}
@media (prefers-reduced-motion:reduce){#tour-spot{animation:none}}
.tour-hint{position:fixed;left:50%;top:calc(50% + 24px);transform:translateX(-50%);z-index:11;max-width:calc(100vw - 32px);padding:8px 8px 8px 16px}
body:has(#ring.on,#palette:not([hidden])) .tour-hint{display:none}"})
