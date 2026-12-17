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
;;               Types are :text, :number, :toggle, :select (with :options, pairs of value and label,
;;               or a function of ctx returning them), :pairs (a map edited as "key = value" lines),
;;               :secret (with :env, the variable that can set it instead, and :file, its path in
;;               secrets.edn) and :view (with :render, a function of the value and ctx, for what a
;;               server source finds out and records as the setting's value rather than anything typed). A setting is a fact on the "settings" entity, else the config file's
;;               value for its key, else :default, which may be a function of the setting lookup.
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
  "setting-fact ?key ?value, over every setting set in the app, and when a secret last changed."
  [settings]
  (conj (vec (for [{:keys [key]} settings]
               [(list "setting-fact" "?k" "?v") ["settings" (setting-attribute key) "?v"] [(list "str" key) "?k"]]))
        [(list "setting-fact" "?k" "?v") ["settings" "secrets/changed" "?v"] [(list "str" "secrets/changed") "?k"]]))

(defn combine
  "One database for all the components."
  [components]
  (let [settings (mapcat :settings components)
        schema (apply merge (into {"secrets/changed" {:audience :user}}
                                  (map (fn [{:keys [key]}] [(setting-attribute key) {:audience :user}]) settings))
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

(defn seen-by-scope
  "What each source's scope held at the end of the log: per scope, the entity and attribute pairs
  whose latest fact there has a value. A restarted source picks up where it left off."
  [facts]
  (reduce (fn [m {:keys [e a v scope]}]
            (if-not scope m
                    (let [k (js/JSON.stringify [e a])]
                      (update m scope (fn [seen] (if (some? v) (conj (or seen #{}) k) (disj (or seen #{}) k)))))))
          {} facts))

(defn run-every
  "Seconds until a source polls again, for its :every: fast for for-ms after any of the times it
  was asked to, until done? says so, and slow otherwise."
  [{:keys [fast slow for-ms]} now asked-at done?]
  (if (and (some #(< (- now %) for-ms) asked-at) (not (done?))) fast slow))

(defn scope-owners
  "Which source last wrote each scope, from the log."
  [facts]
  (reduce (fn [m {:keys [scope from]}] (if scope (assoc m scope from) m)) {} facts))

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
