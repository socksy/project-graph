;; Menus and keys: a pie menu round a clicked ticket, keyboard rings (SPC, g, z) whose letters sit
;; where they are on a QWERTY keyboard, every command by name (SPC SPC or :), hjkl to move between
;; tickets, / to search, K for a ticket's description, and an echo of the keys typed. The
;; commands come from the components; this one says where each goes and carries out their effects.
(ns menus
  (:require ["./tickets.mjs" :as t]))

;; Where commands go

(def RAD (/ js/Math.PI 180))
(def SPAN (/ 360 7))
(defn- at [i] (+ -90 (* i SPAN)))
(defn- latest [t] (last (:sessions t)))
(defn- session-sub [tk] (if (seq (:sessions tk)) (str "latest " (t/short-date (:end (latest tk)))) "new session"))
(defn- pr-sub [t] (if (:pr t) (str "#" (get-in t [:pr :number]) " " (get-in t [:pr :state])) "no PR"))
(defn- linear-sub [t] (if (= "issue" (:kind t)) (:key t) "no issue"))
(defn- todoist-sub [t] (if (:todoist t) "task" "no task"))

;; A :name or :sub is a string, or a function of the ticket.
(def slices
  [{:name (fn [t] (if (seq (:sessions t)) "Resume" "Start")) :sub session-sub :cmd "agent-resume-or-start" :hotkey "r" :angle (at 0)}
   {:name "Explain" :sub "the PR" :cmd "pr-explain" :hotkey "e" :angle (at 1)}
   {:name "Todoist" :sub todoist-sub :cmd "open-in-todoist" :hotkey "t" :angle (at 2)}
   {:name "GitHub" :sub pr-sub :cmd "open-in-github" :hotkey "g" :angle (at 3)}
   {:name "Linear" :sub linear-sub :cmd "open-in-linear" :hotkey "l" :angle (at 4)}
   {:name "Details" :sub "description" :cmd "show-description" :hotkey "d" :angle (at 5)}
   {:name "Review" :sub "the PR" :cmd "pr-review" :hotkey "v" :angle (at 6)}])

(def spc-menu
  [{:key "a" :name "agent"
    :actions [{:key "r" :cmd "agent-resume-or-start" :name (fn [t] (if (seq (:sessions t)) "resume" "start")) :sub session-sub}
              {:key "n" :cmd "agent-new-session" :name "new" :sub "fresh session"}
              {:key "s" :cmd "agent-list-sessions" :name "sessions" :sub (fn [t] (if t (str (count (:sessions t))) ""))}
              {:key "v" :cmd "pr-review" :name "review" :sub "the PR"}
              {:key "e" :cmd "pr-explain" :name "explain" :sub "the PR"}
              {:key "a" :cmd "claude-in-repo" :name "chat" :sub (fn [t] (if t (:key t) "in the repo"))}]}
   {:key "o" :name "open"
    :actions [{:key "o" :cmd "open-ticket" :name "open it" :sub (fn [t] (if t (if (= "issue" (:kind t)) "Linear" "GitHub") "project"))}
              {:key "l" :cmd "open-in-linear" :name "Linear" :sub linear-sub}
              {:key "g" :cmd "open-in-github" :name "GitHub" :sub pr-sub}
              {:key "t" :cmd "open-in-todoist" :name "Todoist" :sub todoist-sub}
              {:key "d" :cmd "show-description" :name "description" :sub "K"}]}
   {:key "p" :name "project"
    :actions [{:key "p" :cmd "switch-project" :name "switch" :sub "project"}
              {:key "r" :cmd "refresh-project" :name "refresh" :sub "reload"}]}
   ;; A top-level entry with cmd instead of actions is a command of its own.
   {:key "m" :cmd "goto-mine" :name "mine"}
   {:key "t" :name "toggle" :actions [{:key "t" :cmd "toggle-theme" :name "theme" :sub "light / dark"}]}
   {:key "r" :cmd "show-related" :name "related"}])

;; g opens a ring of its own, of commands only.
(def go-menu [{:key "g" :cmd "goto-first-ticket" :name "first"} {:key "i" :cmd "open-todoist-inbox" :name "inbox"}
              {:key "p" :cmd "goto-parent" :name "parent"} {:key "r" :cmd "show-related" :name "related"}])
(def fold-menu [{:key "a" :cmd "toggle-fold" :name "toggle"} {:key "o" :cmd "open-fold" :name "open"} {:key "c" :cmd "close-fold" :name "close"}
                {:key "r" :cmd "open-all-folds" :name "open all"} {:key "m" :cmd "close-all-folds" :name "fold all"}])
(def rings {"SPC" spc-menu "g" go-menu "z" fold-menu})

(defn- mac? [] (some-> js/globalThis.navigator .-platform (.includes "Mac")))

;; ⌘⇧P and F1 open the command list as they do VS Code's command palette.
(defn- palette-shortcut? [e]
  (or (= "F1" (.-key e))
      (and (.-shiftKey e) (= "p" (.toLowerCase (.-key e))) (if (mac?) (.-metaKey e) (.-ctrlKey e)))))

(def bindings
  [["h" "move-left"] ["j" "move-down"] ["k" "move-up"] ["l" "move-right"] ["g" "open-go-ring"] ["G" "goto-last-ticket"] ["z" "open-fold-ring"]
   ["RET" "open-click-menu"] ["/" "search-tickets"] ["n" "search-next"] ["p" "search-previous"] ["N" "search-previous"]
   ["SPC" "open-command-ring"] ["SPC SPC" "execute-command"] [":" "execute-command"] ["K" "toggle-description"] ["` `" "jump-back"]
   ["?" "describe-bindings"] [(if (mac?) "⌘⇧P" "C-S-p") "execute-command"] ["F1" "execute-command"]])

(defn- label [v t] (if (fn? v) (v t) v))

;; The keyboard ring's geometry. Each letter starts at its spot on the keyboard wrapped round the
;; circle (top row along the top, bottom row along the bottom, home row on its side), then crowded
;; neighbours are pushed apart, never past each other.

(def WRAP (str "qwertyuiop" "hjkl" "mnbvcxz" "gfdsa"))
(def GAP 30)
(def GROUP-GAP 40)
(def HUB 50)
(def INNER [56 116])
(def OUTER [122 206])
(def SIZE 215)
(def RIM 140)

(defn- signed-gap [a b] (- (mod (+ (- b a) 540) 360) 180))

(def key-angles
  "Each ring's angle for each letter. A letter keeps its angle in both circles, and is pushed
  apart only from letters shown with it: the groups in the inner circle (GROUP-GAP apart), or one
  group's actions in the outer one (GAP apart)."
  (into {}
        (for [[leader menu] rings]
          (let [shown-together (cons [GROUP-GAP (map :key menu)] (keep #(when (seq (:actions %)) [GAP (map :key (:actions %))]) menu))
                ks (vec (distinct (mapcat second shown-together)))
                natural (fn [k] (mod (+ 270 (* (- (.indexOf WRAP k) 4.5) (/ 360 (count WRAP)))) 360))
                pairs (vec (for [[gap group] shown-together a group b group :when (< (.indexOf ks a) (.indexOf ks b))] [a b gap]))
                at (atom (into {} (map (fn [k] [k (natural k)]) ks)))]
            (loop [pass 0]
              (let [moved (atom false)]
                (doseq [[a b gap] pairs]
                  (let [d (signed-gap (get @at a) (get @at b))
                        dir (if (zero? d) (if (< (natural a) (natural b)) 1 -1) (js/Math.sign d))]
                    (when (< (js/Math.abs d) (- gap 1e-6))
                      (let [push (/ (- gap (js/Math.abs d)) 2)]
                        (swap! at update a - (* dir push))
                        (swap! at update b + (* dir push))
                        (reset! moved true)))))
                (when (and @moved (< pass 500)) (recur (inc pass)))))
            [leader (into {} (map (fn [[k v]] [k (mod v 360)]) @at))]))))

(defn- angle-gap [a b] (js/Math.abs (signed-gap b a)))
(defn- pt [a r] (str (.toFixed (* (js/Math.cos (* a RAD)) r) 1) " " (.toFixed (* (js/Math.sin (* a RAD)) r) 1)))
(defn- arc [r0 r1 a0 a1]
  (str "M" (pt a0 r0) "L" (pt a0 r1) "A" r1 " " r1 " 0 0 1 " (pt a1 r1) "L" (pt a1 r0) "A" r0 " " r0 " 0 0 0 " (pt a0 r0) "Z"))
(defn- spot [angles k r] [(* (js/Math.cos (* (get angles k) RAD)) r) (* (js/Math.sin (* (get angles k) RAD)) r)])

(defn- esc [s] (-> (str s) (.replaceAll "&" "&amp;") (.replaceAll "<" "&lt;") (.replaceAll ">" "&gt;") (.replaceAll "\"" "&quot;")))

;; The running menus: one value, replaced by show!

(def state (atom {:mode "idle"}))
(def env (atom nil))
(def els (atom {}))

(defn- el [id] (get @els id))
(defn- ticket [k] (when k (get-in (:model @env) [:nodes k])))
(defn- command [name] (get (:commands @env) name))

(defn- turned-off? [c] (and (:component c) (not ((:on? (:ctx @env)) (:component c)))))

(defn- applies? [name t]
  (let [c (command name)]
    (and c (not (turned-off? c)) (or (nil? (:when c)) (boolean ((:when c) t (:ctx @env)))))))

(defn- toast [m]
  (let [e (el "toast")]
    (set! (.-textContent e) m) (.add (.-classList e) "on")
    (js/clearTimeout (:toast-timer @env))
    (swap! env assoc :toast-timer (js/setTimeout #(.remove (.-classList e) "on") 3200))))

(defn- echo [keys result status]
  (let [e (el "keys")]
    (js/clearTimeout (:keys-timer @env)) (.remove (.-classList e) "fading")
    (if (empty? keys)
      (set! (.-hidden e) true)
      (do (.replaceChildren e)
          (doseq [k keys] (let [kb (js/document.createElement "kbd")] (set! (.-textContent kb) k) (.append e kb)))
          (when result
            (let [r (js/document.createElement "span")]
              (set! (.-textContent r) (str (if (= status "bad") "✗ " "→ ") result))
              (when (= status "bad") (set! (.-className r) "bad"))
              (.append e r)))
          (set! (.-hidden e) false)
          (when status
            (swap! env assoc :keys-timer
                   (js/setTimeout (fn [] (.add (.-classList e) "fading")
                                    (swap! env assoc :keys-timer (js/setTimeout #(set! (.-hidden e) true) 300)))
                                  1400)))))))

;; Tickets on screen

(defn- cards [] (js/Array.from (js/document.querySelectorAll "#slot-main .card")))
(defn- key-of [e] (.getAttribute e "data-key"))
(defn- current [] (let [e js/document.activeElement] (when (and e (.matches e ".card")) e)))

(defn- upstream [k]
  (let [blockers (reduce (fn [m [a b]] (update m b (fnil conj []) a)) {} (:edges (:model @env)))]
    (loop [seen #{k} todo [k]]
      (if (empty? todo) seen
          (let [more (vec (remove #(contains? seen %) (get blockers (last todo))))]
            (recur (into seen more) (into (vec (butlast todo)) more)))))))

(defn- highlight! [k]
  (let [main (js/document.getElementById "slot-main")]
    (.toggle (.-classList main) "focus" (boolean k))
    (when k
      (let [on (upstream k)]
        (doseq [c (cards)] (.toggle (.-classList c) "on" (contains? on (key-of c))))
        (doseq [p (js/Array.from (.querySelectorAll main ".edge,.head"))]
          (.toggle (.-classList p) "on" (and (contains? on (.getAttribute p "data-from")) (contains? on (.getAttribute p "data-to")))))))))

(defn- navigable
  "Tickets in reading order on screen: rows top to bottom, then left to right. Folded ones are skipped."
  []
  (->> (cards)
       (filter #(and (pos? (.-length (.getClientRects %))) (not (.closest % "details:not([open])"))))
       (map (fn [e] (let [r (.getBoundingClientRect e)]
                      {:el e :row (js/Math.round (/ (+ (.-top r) (/ (.-height r) 2) js/scrollY) 12)) :x (+ (.-left r) js/scrollX)})))
       (sort-by (fn [p] (+ (* 1e6 (:row p)) (:x p))))
       (mapv :el)))

;; The description card

(defn- inline-md [text]
  (-> (esc text)
      (.replace (js/RegExp. "`([^`]+)`" "g") "<code>$1</code>")
      (.replace (js/RegExp. "\\*\\*([^*]+)\\*\\*" "g") "<b>$1</b>")
      (.replace (js/RegExp. "\\[([^\\]]+)\\]\\((?:&lt;)?(https?://[^)\\s]+?)(?:&gt;)?\\)" "g") "<a href=\"$2\" target=\"_blank\" rel=\"noopener\">$1</a>")
      (.replace (js/RegExp. "&lt;(https?://[^\\s]+?)&gt;" "g") "<a href=\"$1\" target=\"_blank\" rel=\"noopener\">$1</a>")))

(defn- markdown [src]
  (let [out #js [] code (atom false) lst (atom false)
        end-list (fn [] (when @lst (.push out "</ul>") (reset! lst false)))]
    (doseq [line (.split src "\n")]
      (let [item (.match line (js/RegExp. "^\\s*(?:[-*]|\\d+\\.)\\s+(.*)"))
            heading (.match line (js/RegExp. "^#{1,6}\\s+(.*)"))]
        (cond (.startsWith (.trimStart line) "```") (do (end-list) (.push out (if @code "</code></pre>" "<pre><code>")) (swap! code not))
              @code (.push out (str (esc line) "\n"))
              item (do (when-not @lst (.push out "<ul>") (reset! lst true)) (.push out (str "<li>" (inline-md (aget item 1)) "</li>")))
              :else (do (end-list)
                        (cond heading (.push out (str "<h4>" (inline-md (aget heading 1)) "</h4>"))
                              (seq (.trim line)) (.push out (str "<p>" (inline-md line) "</p>")))))))
    (end-list) (when @code (.push out "</code></pre>"))
    (.join out "")))

(defn- hide-peek! [] (set! (.-hidden (el "peek")) true))

(defn- show-peek! [card]
  (when-let [tk (ticket (key-of card))]
    (let [peek (el "peek")
          desc ((:current (:ctx @env)) (:key tk) "ticket/description")]
      (set! (.-innerHTML peek)
            (str "<div class=\"meta\"><b>" (esc (t/heading tk)) "</b><span>" (esc (:state tk)) "</span><span>" (esc (or (:owner tk) "unassigned")) "</span>"
                 (when (:pr tk) (str "<span>PR #" (get-in tk [:pr :number]) " " (esc (get-in tk [:pr :state])) "</span>")) "</div>"
                 "<h3>" (esc (:title tk)) "</h3>"
                 (if (seq (some-> desc .trim)) (markdown desc) "<p class=\"none\">No description.</p>")))
      (set! (.-hidden peek) false) (set! (.-scrollTop peek) 0)
      (let [r (.getBoundingClientRect card) w (.-offsetWidth peek) h (.-offsetHeight peek)
            right (< (+ (.-right r) 12 w) js/innerWidth)
            x (if right (+ (.-right r) 12) (max 12 (- (.-left r) 12 w)))
            below (and (not right) (< (- (.-left r) 12 w) 12))]
        (set! (.. peek -style -left) (str (+ (if below (max 12 (min (.-left r) (- js/innerWidth w 12))) x) js/scrollX) "px"))
        (set! (.. peek -style -top) (str (+ (if below (+ (.-bottom r) 8) (max 12 (min (.-top r) (- js/innerHeight h 12)))) js/scrollY) "px"))))))

(defn- home-of
  "For a ticket drawn in another milestone's graph, the ticket in its own milestone."
  [card]
  (when (.matches card ".stub")
    (first (filter #(= (key-of %) (key-of card))
                   (js/document.querySelectorAll "#slot-main .view-milestones .card:not(.stub):not(.copy)")))))

(defn- home-card
  "A ticket's own card: in its milestone, else wherever it is drawn but as a stub or a copy."
  [k]
  (let [own (filter #(and (= k (key-of %)) (not (.matches % ".stub,.copy"))) (cards))]
    (or (first (filter #(.closest % ".view-milestones") own)) (first own))))

(declare jump!)

(defn- jump-home!
  "To k's own card, from the card from, or says it isn't on this page."
  [from k]
  (if-let [h (home-card k)] (jump! (or from h) h) (toast (str k " isn't on this page"))))

(defn- jump! [card home]
  (swap! env update :jumps (fnil conj []) {:card card :key (key-of card) :x js/scrollX :y js/scrollY})
  (some-> (.closest home "details:not([open])") (.setAttribute "open" ""))
  (.focus home #js {:preventScroll true})
  (.scrollIntoView home #js {:block "center" :inline "nearest"}))

(defn- jump-back!
  "Back to where the last jump left from: the same scroll, and the same ticket selected."
  []
  (if-let [{:keys [card key x y]} (peek (:jumps @env))]
    (do (swap! env update :jumps pop)
        (some-> (if (.-isConnected card) card
                    (first (filter #(and (= key (key-of %)) (.contains (.-classList %) "stub")) (cards))))
                (.focus #js {:preventScroll true}))
        (js/scrollTo x y))
    (toast "No jump to go back from")))

(defn- with-ticket [f] (if-let [c (current)] (f c) (toast "Pick a ticket first: hjkl to move, / to jump")))

(defn- focus-ticket! [card]
  (when card
    (.focus card #js {:preventScroll true})
    (.scrollIntoView card #js {:block "nearest" :inline "nearest"})
    (when-not (.-hidden (el "peek")) (show-peek! card))))

(def axes {"h" [-1 0] "j" [0 1] "k" [0 -1] "l" [1 0]})

(defn- move!
  "To the nearest ticket in a direction. Tickets sharing the current row (h, l) or column (j, k)
  always win; only when none does is the nearest diagonal one taken."
  [dir]
  (let [all (navigable) from (current)]
    (if-not from
      (let [{:keys [focus-id key]} (:last-selected @env)]
        (focus-ticket! (or (some #(when (= (.getAttribute % "data-focus-id") focus-id) %) all)
                           (some #(when (= (key-of %) key) %) all)
                           (first all))))
      (let [[ax ay] (get axes dir)
            f (.getBoundingClientRect from) cx (+ (.-left f) (/ (.-width f) 2)) cy (+ (.-top f) (/ (.-height f) 2))
            cands (keep (fn [e] (when (not= e from)
                                  (let [r (.getBoundingClientRect e)
                                        dx (- (+ (.-left r) (/ (.-width r) 2)) cx) dy (- (+ (.-top r) (/ (.-height r) 2)) cy)
                                        c {:el e :along (+ (* dx ax) (* dy ay)) :across (js/Math.abs (+ (* dx ay) (* dy ax)))
                                           :lined (if (not= 0 ax) (and (< (.-top r) (.-bottom f)) (> (.-bottom r) (.-top f)))
                                                      (and (< (.-left r) (.-right f)) (> (.-right r) (.-left f))))}]
                                    (when (> (:along c) 4) c))))
                        all)
            lined (filter :lined cands)
            score (if (seq lined) :along #(+ (:along %) (* 2 (:across %))))
            best (first (sort-by score (if (seq lined) lined cands)))]
        (focus-ticket! (:el best))))))

(defn- family-head [fam] (.querySelector fam ":scope > .card"))

(defn- keep-in-place!
  "After a redraw, the card that had focus id id, found again, back at top on screen and focused."
  [id top]
  (when-let [h (js/document.querySelector (str "[data-focus-id=\"" id "\"]"))]
    (js/scrollBy 0 (- (.-top (.getBoundingClientRect h)) top))
    (.focus h #js {:preventScroll true})))

(defn- folded-height
  "How tall a family would be folded at width w, measured on a hidden copy."
  [fam w]
  (let [ghost (.cloneNode fam true)]
    (.removeAttribute (.querySelector ghost ":scope > details") "open")
    (set! (.. ghost -style -cssText) (str "position:absolute;visibility:hidden;width:" w "px"))
    (.append (.-parentElement fam) ghost)
    (let [h (.-height (.getBoundingClientRect ghost))] (.remove ghost) h)))

(defn- fold!
  "Opens or closes the family a ticket is in or heads, as vim's za, zo and zc do: open? true or
  false, or nil to toggle. The frame grows from the parent's card, its children sliding and
  fading out from under it, or shrinks back to it as they slide and fade under it, so the open
  and folded family read as one thing. The parent's card keeps the focus and its place on screen."
  [card open?]
  (if-let [fam (.closest card ".family")]
    (let [d (.querySelector fam ":scope > details")
          id (.getAttribute d "data-fold")
          head (family-head fam)
          now (if (nil? open?) (not (.-open d)) open?)
          ;; Recording the fact redraws the view on the next frame, with new elements, so the
          ;; opening is animated on those, found again by their ids, before that frame is drawn.
          record! (fn [] ((:record! (:ctx @env)) [{:e id :a "fold/open" :v now}]))
          settle (let [head-id (.getAttribute head "data-focus-id") top (.-top (.getBoundingClientRect head))]
                   #(keep-in-place! head-id top))
          from (.getBoundingClientRect fam)
          px (fn [n] (str n "px"))
          size (fn [w h] #js {:flexBasis (px w) :height (px h)})
          pin! (fn [kids] (set! (.. kids -style -width) (px (.-width (.getBoundingClientRect kids)))))
          shown #js {:opacity 1 :transform "none"}
          under #js {:opacity 0 :transform "translateY(-12px)"}
          timing #js {:duration 180 :easing "cubic-bezier(.2,0,0,1)"}
          held (js/Object.assign #js {:fill "forwards"} timing)]
      (cond
        (= now (.-open d)) (settle)
        (calm?) (do (record!) (js/requestAnimationFrame settle))
        now (do (record!)
                (js/requestAnimationFrame
                 (fn []
                   (settle)
                   (when-let [f (some-> (js/document.querySelector (str "[data-fold=\"" id "\"]")) (.closest ".family"))]
                     (let [to (.getBoundingClientRect f)
                           kids (.querySelector f ":scope > details > .cards")]
                       ;; The children keep their final places while the frame grows over them.
                       (pin! kids)
                       (-> (.animate f #js [(size (.-width from) (.-height from)) (size (.-width to) (.-height to))] timing)
                           .-finished (.then #(set! (.. kids -style -width) "")))
                       (.animate kids #js [under shown] timing))))))
        :else (let [w (min 270 (.-width from))
                    h (folded-height fam w)
                    kids (.querySelector d ":scope > .cards")]
                ;; The children keep their places and slide under the parent as the frame closes over them.
                (pin! kids)
                (.animate kids #js [shown under] held)
                (-> (.animate fam #js [(size (.-width from) (.-height from)) (size w h)] held)
                    .-finished
                    (.then (fn [] (record!) (js/requestAnimationFrame settle)))))))
    (toast "Only tickets that share a parent fold")))

(defn- fold-all!
  "Opens or closes every family on the page, as vim's zr and zm do. The selected ticket, or its
  parent when its family closes, keeps the focus and its place on screen."
  [open?]
  (let [c (current)
        anchor (if-let [fam (and c (not open?) (.closest c ".family"))] (family-head fam) c)
        id (some-> anchor (.getAttribute "data-focus-id"))
        top (some-> anchor .getBoundingClientRect .-top)
        changes (vec (for [d (js/Array.from (js/document.querySelectorAll ".family > details")) :when (not= open? (.-open d))]
                       {:e (.getAttribute d "data-fold") :a "fold/open" :v open?}))]
    (if (empty? changes)
      (toast (if open? "Every family is open" "Every family is folded"))
      (do ((:record! (:ctx @env)) changes)
          (when id (js/requestAnimationFrame #(keep-in-place! id top)))))))

;; Search: every word typed must appear in a ticket's key, title or description

(defn- search-words [] (filter seq (.split (.toLowerCase (.-value (el "find"))) (js/RegExp. "\\s+"))))
(defn- matches? [k words]
  (let [text (.toLowerCase (str k " " (:title (ticket k)) " " ((:current (:ctx @env)) k "ticket/description")))]
    (every? #(.includes text %) words)))

(defn- show-matches! []
  (let [words (search-words) main (js/document.getElementById "slot-main")]
    (.remove (.-classList (el "find")) "none")
    (if (empty? words)
      (highlight! nil)
      (let [n (count (filter (fn [c] (let [on (matches? (key-of c) words)] (.toggle (.-classList c) "on" on) on)) (cards)))]
        (.add (.-classList main) "focus")
        (doseq [p (js/Array.from (.querySelectorAll main ".edge,.head"))] (.remove (.-classList p) "on"))
        (.toggle (.-classList (el "find")) "none" (zero? n))))))

(defn- next-match! [step]
  (let [words (search-words)]
    (when (seq words)
      (show-matches!)
      (doseq [c (cards)] (when (matches? (key-of c) words) (some-> (.closest c "details:not([open])") (.setAttribute "open" ""))))
      ;; One stop per ticket: its place in a milestone, or the Mine strip when that's the only place it is.
      ;; A copy of a parent's card over its family is never a stop, as the parent has its own place.
      (let [hits (filter #(and (not (.matches % ".stub,.copy")) (matches? (key-of %) words)) (navigable))
            outside (set (map key-of (remove #(.closest % ".yours") hits)))
            stops (vec (filter #(or (not (.closest % ".yours")) (not (contains? outside (key-of %)))) hits))]
        (if (empty? stops)
          (toast (str "No ticket matching " (.-value (el "find"))))
          (let [i (.indexOf stops (current))
                target (nth stops (if (neg? i) (if (pos? step) 0 (dec (count stops))) (mod (+ i step (count stops)) (count stops))))]
            (.focus target #js {:preventScroll true})
            (.scrollIntoView target #js {:block "center" :inline "nearest"})))))))

;; Drawing the menus

(defn- wedge [c] (arc HUB RIM (+ (- c (/ SPAN 2)) 1.43) (- (+ c (/ SPAN 2)) 1.43)))

(defn- highlight-class [ok hi?] (cond (and hi? ok) " hi" ok "" :else " off"))
(defn- n-sessions [n] (str n " session" (when (not= 1 n) "s")))

(defn- slice-at [dx dy]
  (if (< (js/Math.hypot dx dy) HUB) -1
      (let [a (/ (js/Math.atan2 dy dx) RAD)]
        (first (sort-by #(angle-gap a (:angle (nth slices %))) (range (count slices)))))))

(defn- with-hotkey
  "A slice's name with the first letter that is its key marked, like a menu accelerator."
  [name k]
  (let [i (.indexOf (.toLowerCase name) k)]
    (if (neg? i) (esc name)
        (str (esc (subs name 0 i)) "<tspan class=\"hk\">" (esc (subs name i (inc i))) "</tspan>" (esc (subs name (inc i)))))))

(defn- pie-svg [tk hi]
  (let [n (count (:sessions tk))]
    (str (apply str (map-indexed
                     (fn [i s] (let [c (highlight-class (applies? (:cmd s) tk) (= i hi))
                                     x (.toFixed (* (js/Math.cos (* (:angle s) RAD)) 96) 1) y (* (js/Math.sin (* (:angle s) RAD)) 96)]
                                 (str "<path class=\"w" c "\" d=\"" (wedge (:angle s)) "\"/>"
                                      "<text class=\"" c "\" x=\"" x "\" y=\"" (.toFixed (- y 7) 1) "\">" (with-hotkey (label (:name s) tk) (:hotkey s)) "</text>"
                                      "<text class=\"sub" c "\" x=\"" x "\" y=\"" (.toFixed (+ y 9) 1) "\">" (esc (label (:sub s) tk)) "</text>")))
                     slices))
         "<circle class=\"hub\" r=\"" (- HUB 4) "\"/><text class=\"t\" y=\"-5\">" (esc (t/heading tk)) "</text>"
         "<text class=\"sub\" y=\"10\">hold: " (n-sessions n) "</text>")))

(defn- hit-at [dx dy leader group]
  (let [menu (get rings leader) angles (get key-angles leader)
        r (js/Math.hypot dx dy) a (mod (+ (/ (js/Math.atan2 dy dx) RAD) 360) 360)
        near (fn [items gap] (first (filter #(<= (angle-gap a (get angles (:key %))) (/ gap 2)) items)))]
    (cond (< r HUB) {:hub true}
          (<= r (+ (second INNER) 3)) {:group (near menu GROUP-GAP)}
          :else (let [g (first (filter #(= group (:key %)) menu))]
                  (if (and (:actions g) (<= r (+ (second OUTER) 60))) {:action (near (:actions g) GAP)} {})))))

(defn- ring-svg [tk leader group hi]
  (let [menu (get rings leader) angles (get key-angles leader)]
  (str (apply str (for [g menu :let [on (= group (:key g)) c (get angles (:key g))
                                       cls (cond on " on" (and (:cmd g) (not (applies? (:cmd g) tk))) " off" :else "")
                                       [x y] (spot angles (:key g) 86)]]
                    (str "<path class=\"w grp" cls "\" d=\"" (arc (first INNER) (second INNER) (+ (- c (/ GROUP-GAP 2)) 3) (- (+ c (/ GROUP-GAP 2)) 3)) "\"/>"
                         "<text class=\"k" cls "\" x=\"" (.toFixed x 1) "\" y=\"" (.toFixed (- y 6) 1) "\">" (:key g) "</text>"
                         "<text class=\"" cls "\" x=\"" (.toFixed x 1) "\" y=\"" (.toFixed (+ y 10) 1) "\">" (esc (:name g)) "</text>")))
       (apply str (for [a (:actions (first (filter #(= group (:key %)) menu)))
                        :let [cls (highlight-class (applies? (:cmd a) tk) (= a hi))
                              c (get angles (:key a)) [x y] (spot angles (:key a) 164)]]
                    (str "<path class=\"w" cls "\" d=\"" (arc (first OUTER) (second OUTER) (+ (- c (/ GAP 2)) 1) (- (+ c (/ GAP 2)) 1)) "\"/>"
                         "<text class=\"k" (if (= cls " hi") "" cls) "\" x=\"" (.toFixed x 1) "\" y=\"" (.toFixed (- y 14) 1) "\">" (:key a) "</text>"
                         "<text class=\"" (if (= cls " hi") "" cls) "\" x=\"" (.toFixed x 1) "\" y=\"" (.toFixed (+ y 2) 1) "\">" (esc (label (:name a) tk)) "</text>"
                         "<text class=\"s" (if (= cls " off") cls "") "\" x=\"" (.toFixed x 1) "\" y=\"" (.toFixed (+ y 16) 1) "\">" (esc (or (label (:sub a) tk) "")) "</text>")))
       "<circle class=\"hub\" r=\"" (- (first INNER) 7) "\"/><text class=\"t\" y=\"-6\">" (esc (if tk (t/heading tk) "project")) "</text>"
       "<text class=\"s\" y=\"10\">" (if tk (n-sessions (count (:sessions tk))) "no ticket") "</text>")))

(defn- when-text [s]
  (let [end (js/Date. (:end s))]
    (str (.toLocaleDateString end js/undefined #js {:month "short" :day "numeric"}) " "
         (.toLocaleTimeString end js/undefined #js {:hour "2-digit" :minute "2-digit"}))))

(declare palette-matches idle!)

(defn- light!
  "Lights the menu's ticket and what blocks it, else the search's matches, else nothing."
  [ui]
  (let [k (when-not (and (= "ring" (:mode ui)) (not (:visible ui))) (:key ui))]
    (if (and (nil? k) (seq (search-words))) (show-matches!) (highlight! k))))

(defn- place-list!
  "The list where it was asked for, kept on screen, with its chosen row, else its first, focused.
  An empty list closes."
  [lst ui]
  (let [r (.getBoundingClientRect lst)]
    (set! (.. lst -style -left) (str (max (+ js/scrollX 8) (min (- (:click-x ui) 24) (- (+ js/scrollX js/innerWidth) (.-width r) 8))) "px"))
    (set! (.. lst -style -top) (str (max (+ js/scrollY 8) (min (- (:click-y ui) 24) (- (+ js/scrollY js/innerHeight) (.-height r) 8))) "px")))
  (let [bs (.querySelectorAll lst "button:not(.drop)")]
    (if (zero? (.-length bs)) (idle!) (.focus (or (aget bs (min (or (:sel ui) 0) (dec (.-length bs)))) (aget bs 0))))))

(defn- show!
  "The menus as they should be for a state value."
  [next]
  (let [prev @state]
    (reset! state next)
    (let [ui next tk (ticket (:key ui)) pie (el "pie") ring (el "ring") lst (el "list") palette (el "palette")]
      (.toggle (.-classList pie) "on" (= "pie" (:mode ui)))
      (.toggle (.-classList ring) "on" (and (= "ring" (:mode ui)) (:visible ui)))
      (set! (.-hidden lst) (not (contains? #{"list" "related"} (:mode ui))))
      (set! (.-hidden palette) (not= "palette" (:mode ui)))
      (when (and (= "palette" (:mode prev)) (not= "palette" (:mode ui)))
        (some-> (:el prev) (.focus #js {:preventScroll true})))
      (light! ui)
      (case (:mode ui)
        "pie" (do (set! (.. pie -style -left) (str (:x ui) "px")) (set! (.. pie -style -top) (str (:y ui) "px"))
                  (set! (.-innerHTML (el "pie-body")) (pie-svg tk (:hi ui))))
        "ring" (do (set! (.. ring -style -left) (str (:x ui) "px")) (set! (.. ring -style -top) (str (:y ui) "px"))
                   (.setProperty (.-style ring) "--s" (:scale ui))
                   (set! (.-innerHTML (el "ring-body")) (ring-svg tk (:leader ui) (:group ui) (:hi ui))))
        "list" (do (set! (.-innerHTML lst)
                         (str (when (:can-start tk) "<button data-new><b>New session</b></button>")
                              (apply str (let [mixed-agents? (< 1 (count (distinct (map :agent (:sessions tk)))))]
                                           (for [[i s] (reverse (map-indexed vector (:sessions tk)))]
                                           (str "<div class=\"row\"><button data-i=\"" i "\"><b>" (esc (if (seq (:title s)) (:title s) "Untitled session")) "</b><small>" (esc (str (when-text s) (when mixed-agents? (str " · " (:agent s))) (when (seq (:branch s)) (str " · " (:branch s))))) "</small></button>"
                                                "<button class=\"drop\" tabindex=\"-1\" data-drop=\"" i "\" title=\"Not about this ticket (x)\">×</button></div>"))))
                              (when (seq (:sessions tk)) "<p class=\"hint\">x: not about this ticket</p>")))
                   (place-list! lst ui))
        "related" (do (set! (.-innerHTML lst)
                            (apply str (for [[label ks] (t/related (:model @env) (:key tk))]
                                         (str "<h6>" (esc label) (when (> (count ks) 1) (str " · " (count ks))) "</h6>"
                                              (apply str (for [k ks :let [n (ticket k)]]
                                                           (str "<button data-jump=\"" (esc k) "\"><b>" (esc (or (:title n) k)) "</b><small>"
                                                                (esc (str (if n (t/heading n) k) " · " (get t/state-names (:state n) (:state n)) " · " (cond (:mine? n) "you" (:owner n) (:owner n) :else "unassigned")))
                                                                "</small></button>")))))))
                      (place-list! lst ui))
        "palette" (let [cs (palette-matches)]
                    (set! (.-textContent (el "palette-for")) (if tk (str "For " (t/heading tk) " · " (:title tk)) "No ticket selected"))
                    (set! (.-innerHTML (el "palette-list"))
                          (if (seq cs)
                            (apply str (map-indexed (fn [i c] (str "<button data-i=\"" i "\" class=\"" (when (= i (:sel ui)) "sel") (when-not (applies? (:cmd c) tk) " off") "\">"
                                                                   (esc (:cmd c)) "<small>" (esc (.join (vec (:keys c)) " · ")) "</small></button>"))
                                                    cs))
                            "<p class=\"none\">No command matches</p>"))
                    (some-> (.querySelector (el "palette-list") ".sel") (.scrollIntoView #js {:block "nearest"})))
        nil))))

(defn- idle! [] (show! {:mode "idle"}))

;; Doing things

(defn- list-position
  "Where a ticket's session list opens: where the menu it was chosen from was clicked, else at
  that menu, else at the focused ticket."
  [from]
  (or (when (:click-x from) [(:click-x from) (:click-y from)])
      (when (:x from) [(- (:x from) 120) (- (:y from) 120)])
      (when-let [c (current)] (let [r (.getBoundingClientRect c)] [(+ (.-left r) js/scrollX) (+ (.-bottom r) js/scrollY)]))
      [(+ js/scrollX 40) (+ js/scrollY 40)]))

(defn- perform!
  "Carries out a command's effects, as data. from is the menu state it was chosen in."
  [effects tk from]
  (doseq [[kind & args] effects]
    (case kind
      "open" (js/window.open (first args) "_blank" "noopener")
      "request" (let [[verb k session] args id (str "request:" (js/crypto.randomUUID))]
                  (swap! env update :asked assoc id {:verb verb :key k})
                  ((:record! (:ctx @env)) (keep (fn [[a v]] (when (some? v) {:e id :a a :v v}))
                                                [["request/verb" verb] ["request/ticket" k] ["request/session" session]
                                                 ["request/at" (js/Date.now)]])))
      "sessions" (let [[x y] (list-position from)]
                   (show! {:mode "list" :key (:key tk) :click-x x :click-y y}))
      "describe" (with-ticket show-peek!)
      (toast (str "Unknown effect " kind)))))

(defn- unrelated!
  "Records that a ticket's i-th session isn't about it. The list redraws when the model catches up,
  keeping focus on the same row."
  [tk i]
  (let [s (:id (nth (:sessions tk) i)) x (str "unrelated:" (:key tk) ":" s)]
    (swap! state assoc :sel (- (count (:sessions tk)) 1 i (if (:can-start tk) -1 0)))
    ((:record! (:ctx @env)) [{:e x :a "unrelated/session" :v s} {:e x :a "unrelated/ticket" :v (:key tk)}])
    (toast (str "Hid a session from " (:key tk)))))

(defn- refusal
  "Why a command can't run for a ticket, or nil when it can."
  [cmd tk]
  (when-not (applies? cmd tk)
    (let [why (:why (command cmd))]
      (cond (turned-off? (command cmd)) "That's turned off in Settings"
            (string? why) why
            (and why tk) (why tk)
            tk (str cmd " doesn't apply to " (:key tk))
            :else "Pick a ticket first: click one, or move with hjkl"))))

(defn- run!
  "Runs a command for a ticket, or says why it can't. Closes the menus first."
  [cmd tk]
  (if-let [why (refusal cmd tk)]
    (toast why)
    (let [from @state
          effects (do (idle!) ((:run (command cmd)) tk (:ctx @env)))]
      (when (seq effects) (perform! effects tk from)))))

(defn- choose! [item] (run! (:cmd item) (ticket (:key @state))))

(defn- focused-ticket [] (some-> (current) key-of ticket))

(defn- calm? [] (.-matches (js/matchMedia "(prefers-reduced-motion: reduce)")))
(def RING-DELAY-MS 400)
(def HOLD-MS 200)

(defn- menu-scale [] (min 1.3 (/ (- js/innerWidth 16) (* SIZE 2)) (/ (- js/innerHeight 16) (* SIZE 2))))

(defn- open-ring!
  "The keyboard ring, mid-window. It only shows after a pause, so a shortcut typed quickly never
  flashes a menu; with no pause it shows at once, so a dimmed page never flickers undimmed."
  ([k] (open-ring! k "SPC" RING-DELAY-MS))
  ([k leader delay]
   (let [s (menu-scale) ring (el "ring")
         pop (fn [] (when-not (calm?)
                      (.animate ring #js [#js {:opacity 0 :transform "translateY(8px)"} #js {:opacity 1 :transform "none"}]
                                #js {:duration 160 :easing "cubic-bezier(.2,0,0,1)"})))]
     (js/clearTimeout (:ring-timer @env))
     (show! {:mode "ring" :key k :leader leader :group nil :hi nil :scale s :visible (zero? delay) :typed [leader]
             :x (+ (/ js/innerWidth 2) js/scrollX) :y (+ (/ js/innerHeight 2) js/scrollY)})
     (echo [leader])
     (if (zero? delay)
       (pop)
       (swap! env assoc :ring-timer (js/setTimeout (fn [] (when (= "ring" (:mode @state)) (show! (assoc @state :visible true)) (pop))) delay))))))

(defn- open-ring-here! [leader] (let [c (current)] (open-ring! (some-> c key-of) leader RING-DELAY-MS)))

(defn- open-pie! [k x y drag card]
  (show! {:mode "pie" :key k :el card :hi -1 :drag drag :click-x (+ x js/scrollX) :click-y (+ y js/scrollY)
          :x (+ (max 145 (min x (- js/innerWidth 145))) js/scrollX) :y (+ (max 145 (min y (- js/innerHeight 145))) js/scrollY)})
  (when-not (calm?)
    (.animate (el "pie") #js [#js {:opacity 0 :transform "scale(.75)"} #js {:opacity 1 :transform "none"}]
              #js {:duration 260 :easing "cubic-bezier(.34,1.7,.6,1)"})))

(defn- open-at! [card] (let [r (.getBoundingClientRect card)]
                         (open-pie! (key-of card) (+ (.-x r) (/ (.-width r) 2)) (+ (.-y r) (/ (.-height r) 2)) nil card)))

;; The page's own commands

(defn- command-list
  "Every command once, with every key that runs it."
  []
  (let [ks (atom {})
        add (fn [c k] (swap! ks update c (fnil conj []) k))]
    (doseq [[leader menu] rings g menu]
      (when (:cmd g) (add (:cmd g) (str leader " " (:key g))))
      (doseq [a (:actions g)] (add (:cmd a) (str leader " " (:key g) " " (:key a)))))
    (doseq [[k c] bindings] (add c k))
    (mapv (fn [c] {:cmd c :keys (get @ks c [])}) (sort (keys (:commands @env))))))

(defn palette-matches []
  (let [words (filter seq (.split (.toLowerCase (.-value (el "palette-input"))) (js/RegExp. "[\\s-]+")))]
    (filter (fn [c] (every? #(.includes (:cmd c) %) words)) (command-list))))

(defn- help-sections
  "Every key, grouped as the menus group them, then the commands with no key."
  []
  (let [keyed (set (mapcat (fn [[leader menu]] (mapcat (fn [g] (if (:cmd g) [(:cmd g)] (map :cmd (:actions g)))) menu)) rings))]
    (concat
     [["Keys" (concat (map (fn [[k c]] [k c]) bindings) [["Esc / C-g" "cancel, then deselect"] ["⌫" "back a level in a ring"]
                                                                   ["→ / ←" "open-fold / close-fold, in a family"] ["⌥-click" "a family's strip opens or folds them all"]])]
      ["Click menu" (map (fn [s] [(:hotkey s) (:cmd s)]) slices)]]
     (for [[leader menu] rings]
       [leader (for [g menu :when (:cmd g)] [(:key g) (:cmd g)])])
     (for [[leader menu] rings g menu :when (:actions g)]
       [(str leader " " (:key g) " · " (:name g)) (for [a (:actions g)] [(:key a) (:cmd a)])])
     [["By name only (:)" (for [c (command-list) :when (and (empty? (:keys c)) (not (contains? keyed (:cmd c))))] ["" (:cmd c)])]])))

(defn- show-all-keys! []
  (let [w (el "whichkey")]
    (set! (.-hidden w) false)
    (set! (.-innerHTML w)
          (apply str (for [[title items] (help-sections) :when (seq items)]
                       (str "<section><h5>" (esc title) "</h5>"
                            (apply str (for [[k l] items] (str "<span>" (when (seq k) (str "<kbd>" (esc k) "</kbd> ")) (esc l) "</span>")))
                            "</section>"))))))

(def page-commands
  {"toggle-description" {:run (fn [] (if (.-hidden (el "peek")) (with-ticket show-peek!) (hide-peek!)) nil)}
   "refresh-project" {:run (fn [] (js/location.reload) nil)}
   "goto-mine" {:run (fn [] (focus-ticket! (js/document.querySelector ".yours .card")) nil)}
   "goto-first-ticket" {:run (fn [] (focus-ticket! (first (navigable))) nil)}
   "goto-last-ticket" {:run (fn [] (focus-ticket! (last (navigable))) nil)}
   "move-left" {:run (fn [] (move! "h") nil)}
   "move-down" {:run (fn [] (move! "j") nil)}
   "move-up" {:run (fn [] (move! "k") nil)}
   "move-right" {:run (fn [] (move! "l") nil)}
   "jump-back" {:run (fn [] (jump-back!) nil)}
   "open-click-menu" {:run (fn [] (with-ticket #(if-let [h (home-of %)] (jump! % h) (open-at! %))) nil)}
   "search-tickets" {:run (fn [] (.focus (el "find")) (.select (el "find")) nil)}
   "search-next" {:run (fn [] (next-match! 1) nil)}
   "search-previous" {:run (fn [] (next-match! -1) nil)}
   "open-command-ring" {:run (fn [] (if-let [h (some-> (current) home-of)] (jump! (current) h) (open-ring-here! "SPC")) nil)}
   "open-go-ring" {:run (fn [] (open-ring-here! "g") nil)}
   "open-fold-ring" {:run (fn [] (open-ring-here! "z") nil)}
   "goto-parent" {:run (fn [] (with-ticket (fn [c]
                                             ;; On a family's label, the parent meant is the one it names.
                                             (let [p (if (.matches c ".copy") (key-of c) (:parent (ticket (key-of c))))]
                                               (if (nil? p) (toast (str (key-of c) " has no parent")) (jump-home! c p)))))
                    nil)}
   "show-related" {:when (fn [tk] (and tk (seq (t/related (:model @env) (:key tk)))))
                   :why (fn [tk] (str (:key tk) " has no parent, children or blockers"))
                   :run (fn [] (with-ticket (fn [c]
                                              (let [r (.getBoundingClientRect c)]
                                                (show! {:mode "related" :key (key-of c) :el c
                                                        :click-x (+ (.-left r) js/scrollX 24) :click-y (+ (.-bottom r) js/scrollY 28)}))))
                     nil)}
   "toggle-fold" {:run (fn [] (with-ticket #(fold! % nil)) nil)}
   "open-fold" {:run (fn [] (with-ticket #(fold! % true)) nil)}
   "close-fold" {:run (fn [] (with-ticket #(fold! % false)) nil)}
   "open-all-folds" {:run (fn [] (fold-all! true) nil)}
   "close-all-folds" {:run (fn [] (fold-all! false) nil)}
   "execute-command" {:run (fn [] (set! (.-value (el "palette-input")) "")
                             (let [c (current)] (show! {:mode "palette" :key (some-> c key-of) :el c :sel 0}))
                             (.focus (el "palette-input")) nil)}
   "describe-bindings" {:run (fn [] (show-all-keys!) nil)}})

;; Pointer and keys

(defn- ticket-at [e]
  (let [c (some-> (.-target e) (.closest ".card"))]
    (when (and c (.contains (js/document.getElementById "slot-main") c)) c)))

(defn- ring-hit [e]
  (let [ui @state]
    (if-not (:visible ui) {}
            (hit-at (/ (- (.-pageX e) (:x ui)) (:scale ui)) (/ (- (.-pageY e) (:y ui)) (:scale ui)) (:leader ui) (:group ui)))))

(defn- hold-for-sessions! [k]
  (swap! env assoc :hold (js/setTimeout (fn [] (swap! env assoc :hold nil :list-armed false)
                                           (run! "agent-list-sessions" (ticket k)))
                                         HOLD-MS)))

(defn- on-pointerdown [e]
  (let [peek (el "peek") card (ticket-at e) ui @state]
    (when (and (not (.-hidden peek)) (not (.contains peek (.-target e)))) (hide-peek!))
    (case (:mode ui)
      ("list" "related") (when-not (.contains (el "list") (.-target e)) (idle!))
      ;; Inside the palette, only the input and the list's scrollbar take the pointer, so typing keeps going to the input.
      "palette" (do (when (and (not= (.-target e) (el "palette-input")) (not= (.-target e) (el "palette-list"))) (.preventDefault e))
                    (when-not (.contains (el "palette") (.-target e)) (idle!)))
      "pie" (let [dx (- (.-pageX e) (:x ui)) dy (- (.-pageY e) (:y ui))]
              (cond (<= (js/Math.hypot dx dy) RIM)
                    (do (.preventDefault e)
                        (let [i (slice-at dx dy)]
                          ;; The centre needs a hold to open the session list; a quick click there just closes the menu.
                          (if (neg? i) (hold-for-sessions! (:key ui)) (choose! (nth slices i)))))
                    ;; A click that only closes the menu keeps the selected ticket.
                    (nil? card) (do (.preventDefault e) (idle!))
                    :else (do (.preventDefault e) (.focus card #js {:preventScroll true})
                              (open-pie! (key-of card) (.-clientX e) (.-clientY e) {:x (.-pageX e) :y (.-pageY e)} card))))
      "ring" (let [hit (ring-hit e)]
               (.preventDefault e)
               (cond (:hub hit) (if (:key ui) (hold-for-sessions! (:key ui)) (idle!))
                     (:group hit) (if (:cmd (:group hit)) (choose! (:group hit)) (show! (assoc ui :group (:key (:group hit)) :hi nil)))
                     (:action hit) (choose! (:action hit))
                     ;; A click anywhere else only closes the ring, selecting the ticket it lands on, if any.
                     :else (do (idle!) (some-> card (.focus #js {:preventScroll true})))))
      (when card
        (.preventDefault e)
        (if-let [h (or (home-of card) (when (.closest (.-target e) ".copy .jump") (home-card (key-of card))))]
          (jump! card h)
          ;; Focus for the keyboard too.
          (do (.focus card #js {:preventScroll true})
              (open-pie! (key-of card) (.-clientX e) (.-clientY e) {:x (.-pageX e) :y (.-pageY e)} card)))))))

(defn- on-pointermove [e]
  (let [ui @state]
    (case (:mode ui)
      "pie" (let [hi (slice-at (- (.-pageX e) (:x ui)) (- (.-pageY e) (:y ui)))] (when (not= hi (:hi ui)) (show! (assoc ui :hi hi))))
      ;; Passing over a group opens its actions; passing over an action marks it.
      "ring" (let [hit (ring-hit e)]
               (cond (and (:actions (:group hit)) (not= (:key (:group hit)) (:group ui))) (show! (assoc ui :group (:key (:group hit)) :hi nil))
                     (and (not= (:action hit) (:hi ui)) (not (:group hit))) (show! (assoc ui :hi (:action hit)))))
      nil)))

(defn- on-pointerup [e]
  ;; The release that ends a hold lands on the list that just opened; it mustn't count as a pick.
  (when (false? (:list-armed @env)) (js/setTimeout #(swap! env assoc :list-armed true)))
  (if (:hold @env)
    (do (js/clearTimeout (:hold @env)) (swap! env assoc :hold nil) (idle!))
    (let [ui @state]
      (when (and (= "pie" (:mode ui)) (:drag ui))
        ;; Press on a ticket, flick toward a slice, let go: that slice runs.
        (if (and (> (js/Math.hypot (- (.-pageX e) (:x (:drag ui))) (- (.-pageY e) (:y (:drag ui)))) HUB) (>= (:hi ui) 0))
          (choose! (nth slices (:hi ui)))
          (show! (assoc ui :drag nil)))))))

(defn- token [e] (get {" " "SPC" "Enter" "RET"} (.-key e) (.-key e)))

(defn- refuse! [ui typed k why]
  (show! (assoc ui :group nil :hi nil :typed (conj typed k)))
  (echo (conj typed k) why "bad")
  (when-not (calm?)
    (.animate (el "ring") (vec (map (fn [x] {:transform (str "translateX(" x "px)")}) [0 -8 7 -5 3 0]))
              #js {:duration 280 :easing "ease-out"})))

(defn- ring-key [e]
  (let [ui @state menu (get rings (:leader ui)) g (first (filter #(= (:group ui) (:key %)) menu)) typed (:typed ui)
        k (token e) tk (ticket (:key ui))]
    (.preventDefault e)
    (cond
      (= "Backspace" (.-key e)) (if g (do (show! (assoc ui :group nil :hi nil :typed [(:leader ui)])) (echo [(:leader ui)]))
                                    (do (js/clearTimeout (:ring-timer @env)) (idle!) (echo [])))
      ;; After a refused key, SPC starts the sequence again, so retyping SPC o l from habit still works.
      (and (not g) (= "SPC" (:leader ui)) (> (count typed) 1) (= " " (.-key e))) (do (show! (assoc ui :typed ["SPC"])) (echo ["SPC"]))
      :else
      (let [top (when-not g (first (filter #(= (first %) (str (:leader ui) " " k)) bindings)))
            ;; In a group, its own letters win (so SPC a a is agent, then claude); other group letters switch group.
            action (first (filter #(= (.-key e) (:key %)) (:actions g)))
            next (first (filter #(= (.-key e) (:key %)) menu))
            cmd (or action (when (:cmd next) next))]
        (cond top (do (js/clearTimeout (:ring-timer @env)) (echo (.split (first top) " ") (second top) "done") (run! (second top) (focused-ticket)))
              (and cmd (refusal (:cmd cmd) tk)) (refuse! ui typed k (refusal (:cmd cmd) tk))
              cmd (do (js/clearTimeout (:ring-timer @env)) (echo (conj typed k) (:cmd cmd) "done") (choose! cmd))
              next (do (show! (assoc ui :group (:key next) :hi nil :typed [(:leader ui) (:key next)])) (echo [(:leader ui) (:key next)]))
              (not= "Shift" (.-key e)) (refuse! ui typed k "not in this menu"))))))

(defn- on-keydown [e]
  (let [ui @state]
    (cond
      (and (.-metaKey e) (= "g" (.toLowerCase (.-key e))) (seq (search-words)))
      (do (.preventDefault e) (next-match! (if (.-shiftKey e) -1 1)))
      (palette-shortcut? e)
      (do (.preventDefault e) (run! "execute-command" (focused-ticket)))
      ;; Handled here, so a fullscreen app window doesn't also take Esc as "leave fullscreen".
      (or (= "Escape" (.-key e)) (and (.-ctrlKey e) (= "g" (.-key e))))
      (do (.preventDefault e)
          ;; Only once there is nothing else to cancel, so closing a menu keeps your place.
          (when (and (= "idle" (:mode ui)) (.-hidden (el "peek")) (.-hidden (el "whichkey")) (= "" (.-value (el "find"))))
            (some-> (current) (.blur)))
          (js/clearTimeout (:ring-timer @env)) (set! (.-hidden (el "whichkey")) true)
          (set! (.-value (el "find")) "") (.remove (.-classList (el "find")) "none")
          (idle!) (echo []) (hide-peek!)
          (when (.matches js/document.activeElement "input,select") (.blur js/document.activeElement)))
      (and (= "list" (:mode ui)) (= "x" (.-key e)))
      (when-let [i (some-> js/document.activeElement .-dataset .-i)]
        (.preventDefault e)
        (unrelated! (ticket (:key ui)) (js/parseInt i)))
      (contains? #{"list" "related"} (:mode ui))
      (when-let [step (get {"j" 1 "ArrowDown" 1 "k" -1 "ArrowUp" -1} (.-key e))]
        (.preventDefault e)
        (let [bs (js/Array.from (.querySelectorAll (el "list") "button:not(.drop)")) i (.indexOf bs js/document.activeElement)]
          (some-> (nth bs (max 0 (min (dec (count bs)) (+ i step))) nil) (.focus))))
      (= "palette" (:mode ui))
      (let [step (or (get {"ArrowDown" 1 "ArrowUp" -1} (.-key e)) (when (.-ctrlKey e) (get {"n" 1 "p" -1} (.-key e))))]
        (cond step (do (.preventDefault e) (show! (assoc ui :sel (max 0 (min (dec (count (palette-matches))) (+ (:sel ui) step))))))
              (= "Enter" (.-key e)) (do (.preventDefault e)
                                        (when-let [c (nth (vec (palette-matches)) (:sel ui) nil)]
                                          (when (applies? (:cmd c) (ticket (:key ui))) (echo [":"] (:cmd c) "done"))
                                          (choose! c)))))
      (= "pie" (:mode ui))
      (when-not (or (.-metaKey e) (.-ctrlKey e) (.-altKey e))
        (if (= " " (.-key e))
          ;; A menu is already showing, so the ring replaces it without the usual pause.
          (do (.preventDefault e) (open-ring! (:key ui) "SPC" 0))
          (when-let [s (first (filter #(= (:hotkey %) (.toLowerCase (.-key e))) slices))]
            (.preventDefault e)
            (echo [(.-key e)] (:cmd s) (if (applies? (:cmd s) (ticket (:key ui))) "done" "bad"))
            (choose! s))))
      (= "ring" (:mode ui)) (when-not (or (.-metaKey e) (.-ctrlKey e) (.-altKey e)) (ring-key e))
      (or (not= "idle" (:mode ui)) (.-metaKey e) (.-ctrlKey e) (.-altKey e) (some-> (.-target e) (.matches "input,select,textarea"))) nil
      ;; → and ← open and close a family, as in a file tree; elsewhere they scroll as usual.
      (and (contains? #{"ArrowRight" "ArrowLeft"} (.-key e)) (some-> (current) (.closest ".family")))
      (let [open? (= "ArrowRight" (.-key e))]
        (.preventDefault e)
        (echo [(if open? "→" "←")] (if open? "open-fold" "close-fold") "done")
        (fold! (current) open?))
      (and (> (count (.-key e)) 1) (not= "Enter" (.-key e))) nil
      ;; Two backticks in a row jump back, as in vim.
      (= "`" (.-key e)) (let [again (< (- (.-timeStamp e) (get @env :backtick (- js/Infinity))) 1000)]
                          (.preventDefault e)
                          (swap! env assoc :backtick (if again (- js/Infinity) (.-timeStamp e)))
                          (if again (do (echo ["`" "`"] "jump-back" "done") (jump-back!)) (echo ["`"])))
      :else
      (do (set! (.-hidden (el "whichkey")) true)
          (when-let [[k c] (first (filter #(= (first %) (token e)) bindings))]
            (.preventDefault e)
            ;; A binding that opens a ring echoes its own keys, replacing this.
            (echo [k] c (if (refusal c (focused-ticket)) "bad" "done"))
            (run! c (focused-ticket)))))))

(def overlay
  (str "<input id=\"find\" placeholder=\"Search… ( / )\" aria-label=\"Search tickets by key or title\" autocomplete=\"off\">"
       "<svg id=\"ring\" viewBox=\"-215 -215 430 430\" aria-hidden=\"true\"><g id=\"ring-body\"></g></svg>"
       "<svg id=\"pie\" viewBox=\"-145 -145 290 290\" aria-hidden=\"true\"><defs><filter id=\"pie-shadow\" x=\"-30%\" y=\"-30%\" width=\"160%\" height=\"160%\"><feDropShadow dx=\"0\" dy=\"8\" stdDeviation=\"10\" flood-color=\"#000\" flood-opacity=\".25\"/></filter></defs><g id=\"pie-body\" filter=\"url(#pie-shadow)\"></g></svg>"
       "<div id=\"keys\" aria-live=\"polite\" hidden></div><aside id=\"peek\" hidden></aside><div id=\"list\" hidden></div>"
       "<div id=\"palette\" hidden><input id=\"palette-input\" placeholder=\"Run a command…\" aria-label=\"Command\" autocomplete=\"off\"><p id=\"palette-for\"></p><div id=\"palette-list\"></div></div>"
       "<div id=\"whichkey\" hidden></div><div id=\"toast\" role=\"status\"></div>"))

(defn- start! [ctx]
  (let [slot (js/document.getElementById "slot-overlay")
        ;; Each command knows its component, so it is refused while that component is turned off.
        commands (merge (into {} (for [c (:components ctx) [n cmd] (:commands c)] [n (assoc cmd :component (:name c))]))
                        page-commands)]
    (.insertAdjacentHTML slot "beforeend" overlay)
    ;; The search box belongs in the header.
    (.append (js/document.getElementById "slot-header") (js/document.getElementById "find"))
    (reset! els (into {} (map (fn [id] [id (js/document.getElementById id)])
                              ["find" "ring" "ring-body" "pie" "pie-body" "keys" "peek" "list" "palette" "palette-input"
                               "palette-for" "palette-list" "whichkey" "toast"])))
    (reset! env {:ctx ctx :commands commands :model {:nodes {} :edges []} :asked {}})
    ;; Script errors would otherwise be invisible inside the desktop app.
    (js/addEventListener "error" (fn [e] (toast (str "Page error: " (.-message e)))))
    (js/addEventListener "unhandledrejection"
                         (fn [e] (let [m (str (or (some-> (.-reason e) .-message) (.-reason e)))]
                                   ;; Chrome and WebKit's words for a request that never reached the server.
                                   (toast (if (contains? #{"Failed to fetch" "Load failed"} m)
                                            "Couldn't reach the server, so that change wasn't saved"
                                            (str "Page error: " m))))))
    ;; A view redraw replaces its cards, so whatever was lit is lit again on the new ones.
    (.observe (js/MutationObserver. (fn [] (light! @state))) (js/document.getElementById "slot-main") #js {:childList true :subtree true})
    ;; The focused ticket carries a class, as WebKit doesn't always repaint :focus-visible.
    (js/document.addEventListener "focusin" (fn [e] (when (some-> (.-target e) (.matches ".card")) (.add (.-classList (.-target e)) "focused"))))
    (js/document.addEventListener "focusout" (fn [e] (when (some-> (.-target e) (.matches ".card"))
                                                       (.remove (.-classList (.-target e)) "focused")
                                                       (swap! env assoc :last-selected {:focus-id (.getAttribute (.-target e) "data-focus-id")
                                                                                        :key (key-of (.-target e))}))))
    (js/addEventListener "pointerdown" on-pointerdown true)
    (js/addEventListener "pointermove" on-pointermove)
    (js/addEventListener "pointerup" on-pointerup)
    (js/addEventListener "keydown" on-keydown)
    ;; The parent's key in an open family's corner jumps to the parent's own card, as its label's ↗ does.
    (js/document.addEventListener "click" (fn [e] (when-let [b (some-> (.-target e) (.closest ".family > .fam-key"))]
                                                    (let [from (family-head (.-parentElement b))]
                                                      (jump-home! from (key-of from))))))
    ;; A family's strip, or anywhere round its children but on a card, folds it as za does, so a
    ;; click and the keys move things the same way.
    (js/document.addEventListener "click" (fn [e] (when-let [sm (let [tgt (.-target e)]
                                                                  (when-not (.closest tgt ".card") (some-> tgt (.closest ".family > details") (.querySelector ":scope > summary"))))]
                                                    (.preventDefault e)
                                                    (if (.-altKey e)
                                                      (fold-all! (not (.-open (.-parentElement sm))))
                                                      (fold! sm nil)))))
    (.addEventListener (el "find") "input" show-matches!)
    (.addEventListener (el "find") "keydown" (fn [e] (when (= "Enter" (.-key e)) (.preventDefault e) (next-match! (if (.-shiftKey e) -1 1)))))
    (.addEventListener (el "palette-input") "input" (fn [] (show! (assoc @state :sel 0))))
    (.addEventListener (el "palette-list") "click"
                       (fn [e] (when-let [b (.closest (.-target e) "button")] (choose! (nth (vec (palette-matches)) (js/parseInt (.-i (.-dataset b))))))))
    (.addEventListener (el "list") "click"
                       (fn [e] (when-let [b (.closest (.-target e) "button")]
                                 (cond
                                   (.hasAttribute b "data-jump") (let [from (:el @state) k (.-jump (.-dataset b))]
                                                                   (idle!)
                                                                   (jump-home! from k))
                                   (.hasAttribute b "data-drop")
                                   (unrelated! (ticket (:key @state)) (js/parseInt (.-drop (.-dataset b))))
                                   :else
                                   (when-not (false? (:list-armed @env))
                                     (let [tk (ticket (:key @state))]
                                       (idle!)
                                       (if (.hasAttribute b "data-new")
                                         (perform! [["request" "start" (:key tk)]] tk nil)
                                         (perform! [["request" "resume" (:key tk) (:id (nth (:sessions tk) (js/parseInt (.-i (.-dataset b)))))]] tk nil))))))))))

(def component
  {:name "menus"
   :page
   {:sources [{:name "menus" :start start!}]
    ;; The menus read tickets through the same model the board draws.
    :views [{:name "menus-model" :slot "overlay" :watch t/watched
             :render (fn [rows _]
                       (swap! env assoc :model (t/model rows (js/Date.now)))
                       ;; The session list is drawn from the model, so it follows it.
                       (when (= "list" (:mode @state)) (show! @state))
                       nil)}]
    :observers [{:watch "request-outcome"
                 :added (fn [[r outcome] ctx]
                          (when-let [{:keys [verb key]} (get-in @env [:asked r])]
                            (toast (if (= outcome "launched")
                                     (str "Opened " verb (when key (str " for " key))
                                          (some->> ((:current ctx) r "request/note") (str ". ")))
                                       (.replace outcome "error: " "")))))}]}})
