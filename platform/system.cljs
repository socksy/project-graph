;; A system is a set of components combined: their schemas, rules and functions merged into one
;; database. Used the same way on the server and in the page.
;;
;; A component is a map:
;;   :name     what it is called
;;   :schema   {"attribute" {:audience :session|:user, :many true}}. :session facts stay in the page
;;             that made them; :user facts are kept by the server and sent to every page.
;;             Attributes a component does not declare are :session.
;;   :rules    Datalog rules (see datalog.cljs)
;;   :fns      functions the rules call by name
;;   :server   {:sources [...] :observers [...]}, run by the server
;;   :page     {:sources [...] :observers [...] :views [...]}, run in the page
;;   :commands {"name" {:when (fn [t ctx]) :why (string or fn of t) :run (fn [t ctx] effects)}}, run from the menus;
;;               :why says in words why :when refused
;;   :css      a string of CSS for the page
;;   :title    what the settings call it
;;   :settings what can be changed in the app's settings, as
;;               [{:key "code-dir" :label "Code folder" :type :text :default nil :help "..."}].
;;               Types are :text, :number, :toggle, :select and :radio (with :options, pairs of value and
;;               label, or a function of ctx returning them), :pairs (a map edited as "key = value" lines),
;;               :secret (with :env, the variable that can set it instead, and :file, its path in
;;               secrets.edn) and :view (with :render, a function of the value and ctx, for what a
;;               server source finds out and records as the setting's value rather than anything typed). A setting is a fact on the "settings" entity, else the config file's
;;               value for its key, else :default, which may be a function of the setting lookup. :help
;;               may be one too, and may be hiccup.
;;               A secret's value stays on the server; pages see only where it was set: env, app or file.
;;   :enabled-by the key of a :toggle setting that turns the component's sources and commands on and off
;;
;; A source is {:name, :every seconds, :watch "rule", :poll (fn [ctx] promise-of {:scope s :facts [...]})}
;; (polled every so often, and at once when the watched rule's tuples change; :every may be a
;; function of ctx, asked again at each poll) or, in
;; the page, {:name, :start (fn [ctx])}. A poll returns everything it currently sees for its scope:
;; the system records only what changed, and that what it saw before in that scope and no longer
;; sees has gone.
;; An observer is {:watch "rule", :added (fn [tuple ctx])}: called for each tuple that appears.
;; A view is {:slot "main", :watch "rule" or ["rule" ...], :render (fn [tuples ctx] hiccup)}.
(ns system
  (:require ["./datalog.mjs" :as d]))

(defn setting-attribute [k] (str "setting/" k))

(defn- setting-rules
  "setting-fact ?key ?value, over every setting set in the app."
  [settings]
  (for [{:keys [key]} settings]
    [(list "setting-fact" "?k" "?v") ["settings" (setting-attribute key) "?v"] [(list "str" key) "?k"]]))

(defn combine
  "One database for all the components. secrets-changed is when a secret was last saved, so what
  reads secrets polls again even when where the secret was set stays the same."
  [components]
  (let [settings (conj (vec (mapcat :settings components)) {:key "secrets-changed"})
        schema (apply merge (into {} (map (fn [{:keys [key]}] [(setting-attribute key) {:audience :user}]) settings))
                      (map :schema components))]
    {:schema schema
     :components components
     :db (d/create {:schema {:many (keep (fn [[a s]] (when (:many s) a)) schema)}
                    :rules (vec (concat (mapcat :rules components) (setting-rules settings)))
                    :fns (apply merge (map :fns components))})}))

(defn setting-lookup
  "A function from a setting's key to its value: set in the app, else in the config file, else its default."
  [components config current]
  (let [defaults (into {} (map (fn [s] [(:key s) (:default s)]) (mapcat :settings components)))]
    (fn lookup [k]
      (let [v (current "settings" (setting-attribute k))
            c (get config k)
            d (get defaults k)]
        (cond (some? v) v
              (some? c) c
              (fn? d) (d lookup)
              :else d)))))

(defn setting-default
  "What a setting would be if the app hadn't set it."
  [components config current k]
  ((setting-lookup components config (fn [e a] (when-not (= a (setting-attribute k)) (current e a)))) k))

(defn on-lookup
  "A function from a component's name to whether its sources and commands run."
  [components setting]
  (let [by-name (into {} (map (fn [c] [(:name c) c]) components))]
    (fn [n] (let [k (:enabled-by (get by-name n))] (if k (true? (setting k)) true)))))

(defn shared?
  "Whether facts with this attribute are kept by the server and sent to every page."
  [system a]
  (= "user" (get-in system [:schema a :audience])))

(defn facts
  "Facts saying an entity's attributes; a nil value says the attribute is absent, so it is left out."
  [e attrs]
  (keep (fn [[a v]] (when (some? v) {:e e :a a :v v})) attrs))

(defn context
  "What sources, observers, views and commands are given, on either side."
  [sys record! more]
  (let [db (:db sys)
        current (fn [e a] (d/current db e a))
        setting (setting-lookup (:components sys) (:config more) current)]
    (merge {:db db
            :record! record!
            :components (:components sys)
            :q (fn [find clauses] (d/q db find clauses))
            :current current
            :setting setting
            :setting-default (fn [k] (setting-default (:components sys) (:config more) current k))
            :on? (on-lookup (:components sys) setting)
            :relation (fn [n] (when (d/defined? db n) (:tuples (d/relation db n))))}
           more)))

(defn start-observers!
  "Runs each component's observers on one side, :server or :page."
  [sys side ctx]
  (doseq [c (:components sys)
          {:keys [watch added]} (get-in c [side :observers])]
    (watch! (:db sys) watch #(added % ctx))))

(defn watch!
  "Calls added with each tuple of a rule that was not there before, from now on."
  [db rule added]
  (let [seen (atom nil)]
    (d/observe! db rule
                (fn [tuples]
                  (let [before @seen
                        now (set (map #(js/JSON.stringify %) tuples))]
                    (reset! seen now)
                    (when before
                      (doseq [t tuples]
                        (when-not (contains? before (js/JSON.stringify t)) (added t)))))))))

(defn seen-by-source
  "What each source's scopes held at the end of the log: per source, per scope, the entity and
  attribute pairs whose latest fact there has a value. A restarted source picks up where it left off."
  [facts]
  (reduce (fn [m {:keys [e a v scope from]}]
            (if-not scope m
                    (let [k (js/JSON.stringify [e a])]
                      (update-in m [from scope] (fn [seen] (if (some? v) (conj (or seen #{}) k) (disj (or seen #{}) k)))))))
          {} facts))

(defn own-retractions
  "A source's facts, less the removals of values another source wrote: two sources may say the
  same thing, and one no longer seeing it doesn't make it untrue."
  [source written-by facts]
  (vec (remove (fn [{:keys [e a v]}] (and (nil? v) (not= source (written-by e a)))) facts)))

(defn run-every
  "Seconds until a source polls again, for its :every: fast for a while (:for seconds) after any
  of the times it was asked to (:asked-at, in ms), until done? says so, and slow otherwise."
  [{:keys [fast slow for asked-at]} now done?]
  (if (and (some #(< (- now %) (* 1000 for)) asked-at) (not (done?))) fast slow))

(defn diff-scope
  "Facts that record a source's new view of its scope: what changed, plus nil for every entity
  and attribute it saw last time and no longer sees."
  [before facts]
  (let [now (set (map (fn [{:keys [e a]}] (js/JSON.stringify [e a])) facts))
        gone (keep (fn [ea] (when-not (contains? now ea)
                              (let [[e a] (js/JSON.parse ea)] {:e e :a a :v nil})))
                   (or before []))]
    {:facts (concat facts gone)
     :seen now}))
