;; A minimal Datalog over [entity attribute value] facts, in Squint.
;;
;; Facts replace the current value of their entity and attribute. A fact that repeats the current
;; value changes nothing. Rules are Datomic-style data:
;;
;;   '[[(ticket-done ?t) [?t :ticket/state :done]]
;;     [(ticket-done ?t) [?t :ticket/pr ?p] [?p :pr/state :merged]]]
;;
;; Body clauses are patterns [?e :attr ?v] (the attribute is always a constant), rule calls
;; (name ?x ...), (not clause ...), predicates [(f ?x ...)] and bindings [(f ?x ...) ?out].
;; Several rules with one name are alternatives. Rules may recurse; negation may not reach back
;; into a rule's own recursion.
;;
;; Speed comes from knowing, for each rule, which attributes it reads: a change re-computes only
;; the relations that read a changed attribute, and calls only their observers.
(ns datalog)

(defn lvar? [x] (and (string? x) (.startsWith x "?")))

(defn- vkey
  "A Map key that is equal for equal values."
  [v]
  (if (or (string? v) (number? v) (boolean? v) (nil? v)) v (str "\u0000" (js/JSON.stringify v))))

(def ^:private builtins
  {"=" = "not=" not= "<" < ">" > "<=" <= ">=" >= "str" str "contains?" contains? "some?" some? "nil?" nil?})

;; Current values

(defn- members [db a v]
  (if (and (contains? (:many db) a) (array? v)) v [v]))

(defn- index! [db e a v]
  (when (some? v)
    (let [{:keys [eav ae ave]} db]
      (when-not (.has eav e) (.set eav e (js/Map.)))
      (.set (.get eav e) a v)
      (when-not (.has ae a) (.set ae a (js/Set.)))
      (.add (.get ae a) e)
      (when-not (.has ave a) (.set ave a (js/Map.)))
      (doseq [m (members db a v)]
        (let [k (vkey m)]
          (when-not (.has (.get ave a) k) (.set (.get ave a) k (js/Set.)))
          (.add (.get (.get ave a) k) e))))))

(defn- unindex! [db e a v]
  (when (some? v)
    (let [{:keys [eav ae ave]} db]
      (.delete (.get eav e) a)
      (.delete (.get ae a) e)
      (doseq [m (members db a v)]
        (some-> (.get ave a) (.get (vkey m)) (.delete e))))))

(defn current [db e a]
  (some-> (.get (:eav db) e) (.get a)))

;; Rules

(defn- clause-kind [c]
  (cond (list? c) (if (= "not" (first c)) :not :call)
        (list? (first c)) (if (= 2 (count c)) :bind :pred)
        :else :pattern))

(defn- rule-name [rule] (first (first rule)))

(defn- reads
  "The attributes a clause reads directly, and the rules it calls, with whether through not."
  [c]
  (case (clause-kind c)
    :pattern {:attrs [(second c)] :calls []}
    :call {:attrs [] :calls [[(first c) false]]}
    :not (let [inner (map reads (rest c))]
           {:attrs (mapcat :attrs inner) :calls (map (fn [[n _]] [n true]) (mapcat :calls inner))})
    {:attrs [] :calls []}))

(defn- reads-all [clauses]
  (let [rs (map reads clauses)]
    {:attrs (mapcat :attrs rs) :calls (mapcat :calls rs)}))

(defn- reachable [graph from]
  (loop [todo [from] seen #{}]
    (if (empty? todo)
      seen
      (let [n (first todo) more (remove #(contains? seen %) (get graph n []))]
        (recur (concat (rest todo) more) (into seen more))))))

(defn- compile-rules
  "Groups rules by name, and works out what each relation reads, directly and through the rules it
  calls. Rejects negation inside a recursion, which has no single meaning."
  [rules]
  (let [by-name (group-by rule-name rules)
        direct (into {} (map (fn [[n rs]] [n (map #(reads-all (rest %)) rs)]) by-name))
        calls (into {} (map (fn [[n rs]] [n (distinct (map first (mapcat :calls rs)))]) direct))
        closure (into {} (map (fn [n] [n (reachable calls n)]) (keys by-name)))]
    (doseq [[n rs] direct
            [called negated?] (mapcat :calls rs)]
      (when-not (contains? by-name called)
        (throw (js/Error. (str "Rule " n " calls " called ", which has no definition"))))
      (when (and negated? (contains? (get closure called) n))
        (throw (js/Error. (str "Rule " n " negates " called ", which depends on " n)))))
    {:rules by-name
     ;; Rules that reach each other recurse together, and are worked out together.
     :recursion (into {} (keep (fn [n] (when (contains? (get closure n) n)
                                         [n (set (filter #(contains? (get closure %) n) (get closure n)))]))
                               (keys by-name)))
     :attrs (into {} (map (fn [n] [n (set (mapcat (fn [m] (mapcat :attrs (get direct m)))
                                                   (conj (get closure n) n)))])
                          (keys by-name)))}))

;; Solving

(declare relation)

(defn- resolve-term [b t]
  (if (and (lvar? t) (contains? b t)) (get b t) t))

(defn- match [b t v]
  (cond (= "_" t) b
        (and (lvar? t) (not (contains? b t))) (assoc b t v)
        (= (vkey (resolve-term b t)) (vkey v)) b
        :else nil))

(defn- pattern-step [db b [e a v]]
  (let [e* (resolve-term b e)
        v* (resolve-term b v)
        e-bound (not (or (= "_" e) (lvar? e*)))
        v-bound (not (or (= "_" v) (lvar? v*)))]
    (cond
      e-bound (let [cur (current db e* a)]
                (if (nil? cur) [] (keep #(match b v %) (members db a cur))))
      v-bound (let [es (some-> (.get (:ave db) a) (.get (vkey v*)))]
                (if es (keep #(match b e %) (js/Array.from es)) []))
      :else (let [es (.get (:ae db) a)]
              (if es
                (mapcat (fn [ent] (keep #(some-> (match b e ent) (match v %))
                                        (members db a (current db ent a))))
                        (js/Array.from es))
                [])))))

(defn- call-step [b {:keys [tuples by-first]} args]
  (let [first-arg (resolve-term b (first args))
        candidates (if (and (some? first-arg) (not (lvar? first-arg)) (not= "_" first-arg))
                     (or (.get by-first (vkey first-arg)) [])
                     tuples)]
    (keep (fn [tuple] (reduce (fn [b* [t v]] (if b* (match b* t v) (reduced nil)))
                              b (map vector args tuple)))
          candidates)))

(defn- function [db f]
  (or (get (:fns db) f) (get builtins f)
      (throw (js/Error. (str "Unknown function " f)))))

(declare solve)

(defn- step [db b c]
  (case (clause-kind c)
    :pattern (pattern-step db b c)
    :call (call-step b (relation db (first c)) (rest c))
    :not (if (empty? (solve db (rest c) [b])) [b] [])
    :pred (let [[f & args] (first c)]
            (if (apply (function db f) (map #(resolve-term b %) args)) [b] []))
    :bind (let [[f & args] (first c)]
            (if-let [b* (match b (second c) (apply (function db f) (map #(resolve-term b %) args)))]
              [b*] []))))

(defn solve
  "Every binding of variables that satisfies all the clauses, starting from the given bindings."
  [db clauses bindings]
  (reduce (fn [bs c] (.flatMap bs (fn [b] (vec (step db b c))))) (vec bindings) clauses))

;; Relations, each kept as its tuples plus an index by first value

(defn- empty-index [] {:tuples #js [] :by-first (js/Map.) :keys (js/Map.)})

(defn- add-tuple!
  "Adds a tuple unless it is already there; true when it was new."
  [{:keys [tuples by-first keys]} t]
  (let [k (vkey t)]
    (when-not (.has keys k)
      (.set keys k t)
      (.push tuples t)
      (let [f (vkey (first t))]
        (when-not (.has by-first f) (.set by-first f #js []))
        (.push (.get by-first f) t))
      true)))

(defn- head-tuples [db [_ & args] body]
  (map (fn [b] (mapv #(resolve-term b %) args)) (solve db body [{}])))

(defn- solve-group!
  "Works out rules that recurse together: start from nothing, and repeat until a round adds no
  tuple. Each round reads what the rounds before it found."
  [db group]
  (let [{:keys [rules]} (:program db)
        cache (:cache db)]
    (doseq [m group] (.set cache m (empty-index)))
    (loop []
      (let [found (mapv (fn [m] [m (vec (mapcat (fn [[head & body]] (head-tuples db head body))
                                                 (get rules m)))])
                        group)
            added (count (filter true? (mapcat (fn [[m ts]] (map #(add-tuple! (.get cache m) %) ts))
                                               found)))]
        (when (pos? added) (recur))))))

(defn relation
  "The tuples of a rule, worked out once and kept until a fact it reads changes."
  [db n]
  (let [cache (:cache db)]
    (or (.get cache n)
        (let [{:keys [rules recursion]} (:program db)]
          (if-let [group (get recursion n)]
            (do (solve-group! db group) (.get cache n))
            (let [idx (empty-index)]
              (doseq [[head & body] (get rules n)
                      t (head-tuples db head body)]
                (add-tuple! idx t))
              (.set cache n idx)
              idx))))))

(defn q
  "Tuples of the find variables for every solution of the clauses."
  [db find clauses]
  (let [out (js/Map.)]
    (doseq [b (solve db clauses [{}])]
      (let [tuple (mapv #(resolve-term b %) find)]
        (.set out (vkey tuple) tuple)))
    (js/Array.from (.values out))))

;; The database

(defn create
  "A database. schema: {:many #{attributes whose value is an array of members}}; fns: functions
  named in predicate and binding clauses."
  [{:keys [schema rules fns]}]
  {:eav (js/Map.) :ae (js/Map.) :ave (js/Map.)
   :many (set (:many schema))
   :fns (or fns {})
   :program (compile-rules (or rules []))
   :cache (js/Map.)
   :observers #js []
   :log #js []})

(defn- observed-key [db {:keys [rule first-arg]}]
  (let [{:keys [tuples by-first]} (relation db rule)
        ts (if (some? first-arg) (or (.get by-first (vkey first-arg)) []) tuples)]
    [(js/JSON.stringify (.sort (mapv vkey ts))) ts]))

(defn observe!
  "Calls f with a rule's tuples now and whenever they change. With first-arg, only the tuples
  whose first value is first-arg, so an observer of one ticket ignores changes to others."
  ([db rule f] (observe! db rule nil f))
  ([db rule first-arg f]
   (let [o {:rule rule :first-arg first-arg :f f :last nil}
         [k ts] (observed-key db o)]
     (.push (:observers db) (assoc o :last k))
     (f ts))))

(defn transact!
  "Adds facts {:e :a :v} to the log, updates current values, and calls the observers of rules
  that read a changed attribute and whose tuples changed. Returns the changed attributes."
  [db facts]
  (let [changed (js/Set.)]
    (doseq [{:keys [e a v] :as fact} facts]
      (.push (:log db) fact)
      (let [old (current db e a)]
        (when (not= (vkey old) (vkey v))
          (unindex! db e a old)
          (index! db e a v)
          (.add changed a))))
    (when (pos? (.-size changed))
      (let [attrs (:attrs (:program db))
            stale? (fn [n] (some #(.has changed %) (get attrs n)))]
        (doseq [n (js/Array.from (.keys (:cache db)))]
          (when (stale? n) (.delete (:cache db) n)))
        (let [observers (:observers db)]
          (dotimes [i (.-length observers)]
            (let [o (aget observers i)]
              (when (stale? (:rule o))
                (let [[k ts] (observed-key db o)]
                  (when (not= k (:last o))
                    (aset observers i (assoc o :last k))
                    ((:f o) ts)))))))))
    changed))
