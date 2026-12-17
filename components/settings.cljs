;; The settings screen: every component's :settings as a form (see system.cljs), opened with Cmd+,
;; (Ctrl+, off macOS) or the header's button. A change is a fact on the "settings" entity, so it reaches the server
;; and every page as soon as it is made. Secrets go to the server alone.
(ns settings
  (:require ["../platform/system.mjs" :as system]))

(defn parse-pairs
  "A map from lines of \"key = value\", skipping lines without both."
  [text]
  (into {} (keep (fn [line]
                   (let [i (.indexOf line "=")
                         k (when (pos? i) (.trim (subs line 0 i)))
                         v (when (pos? i) (.trim (subs line (inc i))))]
                     (when (and (seq k) (seq v)) [k v])))
                 (.split (or text "") "\n"))))

(defn pairs-text [m] (.join (vec (map (fn [[k v]] (str k " = " v)) (or m {}))) "\n"))

(defn- record-setting! [ctx k v] ((:record! ctx) [{:e "settings" :a (system/setting-attribute k) :v v}]))

(defn- set-open! [ctx open] ((:record! ctx) [{:e "settings-ui" :a "settings/open" :v open}]))

(defn- value-of
  "What an input holds, as its setting's value; nil for empty, which goes back to the default."
  [type el]
  (case type
    "toggle" (.-checked el)
    "number" (let [n (js/parseFloat (.-value el))] (when-not (js/isNaN n) n))
    "pairs" (let [m (parse-pairs (.-value el))] (when (seq m) m))
    (let [s (.trim (.-value el))] (when (seq s) s))))

(defn- secret-input
  "A secret's value in the page is only where it was set: env, file, app, or nil."
  [ctx {:keys [key env]} set-in id]
  [:div {:class "secret"}
   [:span {:class (if set-in "set" "unset")}
    (case set-in "env" (str "Set by $" env) "file" "Set in secrets.edn" "app" "Saved" "Not set")]
   (when (not= "env" set-in)
     [:input {:type "password" :id id :data-focus-id id :autocomplete "off"
              :placeholder (if set-in "Paste a new key" "Paste the key")
              :on-change (fn [e] (let [v (.trim (.-value (.-currentTarget e)))]
                                   (when (seq v) ((:save-secret! ctx) key v))))}])
   (when (= "app" set-in)
     [:button {:type "button" :on-click (fn [] ((:save-secret! ctx) key nil))} "Forget"])])

(defn- field [ctx {:keys [key label type help options placeholder] :as s}]
  (let [v ((:setting ctx) key)
        id (str "setting-" key)
        default ((:setting-default ctx) key)
        same-as-default? (fn [x] (= (js/JSON.stringify x) (js/JSON.stringify default)))
        ;; Set to what it would be anyway, it follows the default from then on.
        set-here (and (some? ((:current ctx) "settings" (system/setting-attribute key))) (not (same-as-default? v)))
        commit (fn [e] (let [x (value-of type (.-currentTarget e))]
                         (record-setting! ctx key (when-not (same-as-default? x) x))))
        labelled (fn [control] (list [:label {:for id} label] control))
        choices (if (fn? options) (options ctx) options)
        help (if (fn? help) (help (:setting ctx)) help)]
    [:div {:class (str "field " type)}
     (case type
       "toggle" [:label [:input {:type "checkbox" :id id :data-focus-id id :checked (true? v) :on-change commit}] " " label]
       "view" ((:render s) v ctx)
       "secret" (labelled (secret-input ctx s v id))
       "select" (labelled [:select {:id id :data-focus-id id :on-change commit}
                           (for [[value text] choices]
                             [:option {:value value :selected (= value v)} text])])
       "radio" [:div {:role "radiogroup" :aria-label label}
                [:span label]
                (for [[value text] choices]
                  [:label [:input {:type "radio" :name id :id (str id "-" value) :data-focus-id (str id "-" value)
                                   :value value :checked (= value v) :on-change commit}] " " text])]
       "pairs" (labelled [:textarea {:id id :data-focus-id id :rows 3 :placeholder placeholder :on-change commit} (pairs-text v)])
       (labelled [:input {:id id :data-focus-id id :type (if (= "number" type) "number" "text") :value (if (some? v) v "")
                          :placeholder placeholder :on-change commit}]))
     (when (and set-here (not (contains? #{"secret" "view"} type)))
       [:button {:type "button" :class "reset" :title "Back to the default" :on-click (fn [] (record-setting! ctx key nil))} "Reset"])
     (when help [:small help])]))

(defn- mac? [] (.includes js/navigator.platform "Mac"))

(defn- on-key
  "Cmd+, on macOS, Ctrl+, elsewhere, opens the settings, as in most apps; Escape closes them."
  [ctx e]
  (cond (and (= "," (.-key e)) (if (mac?) (.-metaKey e) (.-ctrlKey e)))
        (do (.preventDefault e) (set-open! ctx true))
        (and (= "Escape" (.-key e)) (true? ((:current ctx) "settings-ui" "settings/open")))
        (set-open! ctx false)))

(defn- panel [ctx]
  [:section {:class "settings" :role "dialog" :aria-label "Settings" :data-keep-scroll "settings"}
   [:header [:h2 "Settings"] [:button {:type "button" :on-click (fn [] (set-open! ctx false))} "Done"]]
   (for [c (:components ctx) :when (seq (:settings c))]
     [:fieldset [:legend (or (:title c) (:name c))]
      (for [s (:settings c)] (field ctx s))])])

(def component
  {:name "settings"
   :commands {"open-settings" {:run (fn [_ ctx] (set-open! ctx true) nil)}}
   :rules '[[(settings-open ?o) [settings-ui :settings/open ?o]]]
   :page
   {:sources [{:name "settings-keys"
               :start (fn [ctx] (js/addEventListener "keydown" #(on-key ctx %)))}]
    :views [{:name "settings-button" :slot "controls" :watch "settings-open"
             :render (fn [_ ctx] [:button {:title (if (mac?) "⌘," "Ctrl+,") :on-click (fn [] (set-open! ctx true))} "Settings"])}
            {:name "settings" :slot "overlay" :watch ["settings-open" "setting-fact"]
             :render (fn [{open "settings-open"} ctx] (when (true? (first (first open))) (panel ctx)))}]}
   :css ".settings{position:fixed;inset:0 0 0 auto;width:min(30em,100vw);overflow:auto;z-index:50;padding:16px 20px 40px;background:var(--node);color:var(--ink);border-left:1px solid var(--line);box-shadow:-12px 0 32px rgb(0 0 0/.18)}
.settings>header{display:flex;align-items:center;justify-content:space-between;padding:0 0 8px;border:0}
.settings h2{margin:0;font-size:20px}
.settings fieldset{border:0;border-top:1px solid var(--line);margin:12px 0 0;padding:10px 0 0;display:grid;gap:12px}
.settings legend{font-weight:700;padding:0 6px 0 0}
.settings .field{display:grid;gap:4px}
.settings .field.toggle label{display:flex;gap:6px;align-items:center}.settings [role=radiogroup]{display:flex;flex-wrap:wrap;gap:4px 16px}.settings [role=radiogroup] span{flex-basis:100%}.settings [role=radiogroup] label{display:flex;gap:6px;align-items:center;white-space:nowrap}.settings [role=radiogroup] input{margin:0}
.settings small{color:var(--sub);font-size:12px}.settings small code{font:11.5px ui-monospace,Menlo,monospace;color:var(--ink);background:var(--canvas);border:1px solid var(--line);border-radius:4px;padding:0 4px}
.settings input:not([type=checkbox]):not([type=radio]),.settings select,.settings textarea{font:inherit;min-height:34px;padding:4px 8px;border-radius:8px;border:1px solid var(--line);background:var(--canvas);color:var(--ink);width:100%}.settings select{appearance:none;cursor:pointer;padding-right:28px;background-image:linear-gradient(45deg,transparent 50%,var(--sub) 50%),linear-gradient(135deg,var(--sub) 50%,transparent 50%);background-position:calc(100% - 15px) 50%,calc(100% - 10px) 50%;background-size:5px 5px;background-repeat:no-repeat}
.settings textarea{font-family:ui-monospace,monospace;font-size:13px}
.settings .secret{display:flex;gap:8px;align-items:center;flex-wrap:wrap}
.settings .secret .set{color:var(--sub)}.settings .secret .unset{color:var(--critical)}
.settings .secret input{flex:1 1 12em;width:auto}
.settings button{font:inherit;padding:4px 10px;border-radius:8px;border:1px solid var(--line);background:var(--canvas);color:var(--ink);cursor:pointer}
.settings .skills p{margin:0}.settings .skills .set{color:var(--sub)}.settings .skills .unset{color:var(--critical)}.settings .skills button{justify-self:start;margin-top:4px}
.settings .reset{justify-self:start;font-size:12px;padding:0 8px}"})
