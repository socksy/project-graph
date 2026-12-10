;; A minimal Datalog over [entity attribute value] facts, in Squint.
;;
;; Facts replace the current value of their entity and attribute. A fact that repeats the current
;; value changes nothing. Rules are Datomic-style data:
;;
;;   '[[(ticket-done ?t) [?t :ticket/state :done]]
;;     [(ticket-done ?t) [?t :ticket/pr ?p] [?p :pr/state :merged]]]
;;
;; Body clauses are patterns [?e :attr ?v] (the attribute is always a constant), rule calls
;; (name ?x ...), (not clause ...), predicates [(f ?x ...)] and bindings [(f ?x ...) ?out]. The binding
;; [(get-else ?e :attr default) ?v] reads an attribute that may be missing.
;; Several rules with one name are alternatives. Rules may recurse. A not may not reach back into
;; its rule's own recursion, and the variables it shares with its rule must be bound before it.
;;
;; Relations are worked out bottom-up: rules are put in dependency order once, and a relation is
;; computed only after everything it reads, so a rule call is a lookup into a finished relation.
;; A change re-computes only the relations that read a changed attribute.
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

;; Clauses

(defn- clause-kind [c]
  (cond (list? c) (case (first c) "not" :not "__absent__" :absent "__delta__" :delta :call)
        (list? (first c)) (if (= 2 (count c)) :bind :pred)
        :else :pattern))

(defn- vars-of [clause]
  (filter lvar? (flatten clause)))

;; Compiling rules

(defn- without-nots
  "Rules with every (not ...) replaced by (__absent__ aux ?shared ...), where aux is a new rule whose
  body is the not's. Nested nots are unfolded by working through a queue of rules."
  [rules]
  (loop [todo (vec rules) done [] n 0]
    (if (empty? todo)
      done
      (let [[head & body] (first todo)
            i (first (keep-indexed (fn [i c] (when (= :not (clause-kind c)) i)) body))]
        (if (nil? i)
          (recur (subvec todo 1) (conj done (first todo)) n)
          (let [inner (rest (nth body i))
                before (set (mapcat vars-of (take i body)))
                after (set (mapcat vars-of (drop (inc i) body)))
                shared (vec (distinct (filter #(contains? before %) (mapcat vars-of inner))))
                late (first (filter #(and (not (contains? before %)) (contains? after %))
                                    (mapcat vars-of inner)))
                aux (str "not." (first head) "." n)
                body* (vec body)]
            (when late
              (throw (js/Error. (str "In " (first head) ", bind " late " before the not that uses it"))))
            (aset body* i (apply list "__absent__" aux shared))
            (recur (into (subvec todo 1) [(into [head] body*) (into [(apply list aux shared)] inner)])
                   done (inc n))))))))

(defn- reads
  "The attributes a rule body reads, and the rules it calls, each with whether it is negated."
  [body]
  {:attrs (keep #(case (clause-kind %)
                   :pattern (second %)
                   :bind (when (= "get-else" (first (first %))) (nth (first %) 2))
                   nil)
                body)
   :calls (keep #(case (clause-kind %) :call [(first %) false] :absent [(second %) true] nil) body)})

(defn- reachable [graph from]
  (loop [todo [from] seen #{}]
    (if (empty? todo)
      seen
      ;; Eager: loop variables are reassigned, so a lazy sequence would see later values.
      (let [more (vec (remove #(contains? seen %) (get graph (first todo) [])))]
        (recur (into (vec (rest todo)) more) (into seen more))))))

(defn- dependency-order
  "Groups of rules that reach each other, each after every group it reads."
  [names closure]
  (let [group-of (fn [n] (sort (cons n (filter #(contains? (get closure %) n) (get closure n)))))
        groups (distinct (map group-of names))]
    (loop [order [] placed #{} left groups]
      (if (empty? left)
        order
        (let [ready? (fn [g] (every? #(or (contains? (set g) %) (contains? placed %))
                                     (mapcat #(get closure %) g)))
              next-g (first (filter ready? left))]
          (recur (conj order next-g) (into placed next-g) (vec (remove #(= % next-g) left))))))))

(defn- compile-rules
  "Rules grouped by name and in dependency order, with what each relation reads, directly and
  through the rules it calls. Rejects negation inside a recursion, which has no single meaning."
  [rules]
  (let [by-name (group-by #(first (first %)) (without-nots rules))
        direct (into {} (map (fn [[n rs]] [n (map #(reads (rest %)) rs)]) by-name))
        calls (into {} (map (fn [[n rs]] [n (distinct (map first (mapcat :calls rs)))]) direct))
        closure (into {} (map (fn [n] [n (reachable calls n)]) (keys by-name)))]
    (doseq [[n rs] direct
            [called negated?] (mapcat :calls rs)]
      (when-not (contains? by-name called)
        (throw (js/Error. (str "Rule " n " calls " called ", which has no definition"))))
      (when (and negated? (contains? (get closure called) n))
        (throw (js/Error. (str "Rule " n " negates " called ", which depends on " n)))))
    {:rules by-name
     :closure closure
     :order (dependency-order (keys by-name) closure)
     :attrs (into {} (map (fn [n] [n (set (mapcat (fn [m] (mapcat :attrs (get direct m)))
                                                   (conj (get closure n) n)))])
                          (keys by-name)))}))

;; Solving one rule body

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

(defn- step [db b c]
  (case (clause-kind c)
    :pattern (pattern-step db b c)
    :call (call-step b (.get (:cache db) (first c)) (rest c))
    :delta (call-step b (.get (:delta db) (second c)) (drop 2 c))
    :absent (let [tuple (mapv #(resolve-term b %) (drop 2 c))]
              (if (.has (:keys (.get (:cache db) (second c))) (vkey tuple)) [] [b]))
    :pred (let [[f & args] (first c)]
            (if (apply (function db f) (map #(resolve-term b %) args)) [b] []))
    :bind (let [[f & args] (first c)
                v (if (= "get-else" f)
                    (let [[e a default] args
                          cur (current db (resolve-term b e) a)]
                      (if (nil? cur) default cur))
                    (apply (function db f) (map #(resolve-term b %) args)))]
            (if-let [b* (match b (second c) v)] [b*] []))))

(defn- solve
  "Every binding of variables that satisfies all the clauses. Every rule they call is worked out."
  [db clauses]
  (reduce (fn [bs c] (.flatMap bs (fn [b] (vec (step db b c))))) [{}] clauses))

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
  (map (fn [b] (mapv #(resolve-term b %) args)) (solve db body)))

(defn- calls-into? [group c]
  (and (= :call (clause-kind c)) (contains? group (first c))))

(defn- delta-variants
  "A rule body once for each call into its own recursion, with that call reading only the tuples
  that were new in the last round."
  [group body]
  (keep-indexed (fn [i c] (when (calls-into? group c)
                            (let [b (vec body)] (aset b i (apply list "__delta__" c)) b)))
                body))

(defn- solve-group!
  "Works out one group of rules, whose dependencies are already worked out. A group that recurses
  is worked out semi-naively: the rules without recursion first, then rounds that each join only
  against the previous round's new tuples, until a round adds nothing."
  [db group]
  (let [rules (:rules (:program db))
        cache (:cache db)
        deltas (:delta db)
        members (set group)
        recursive? (fn [rule] (some #(calls-into? members %) (rest rule)))]
    (doseq [m group]
      (.set cache m (empty-index))
      (let [d (empty-index)]
        (doseq [[head & body] (remove recursive? (get rules m))
                t (head-tuples db head body)]
          (when (add-tuple! (.get cache m) t) (add-tuple! d t)))
        (.set deltas m d)))
    (loop [round (some recursive? (mapcat #(get rules %) group))]
      (when round
        (let [news (mapv (fn [m]
                           (let [n (empty-index)]
                             (doseq [[head & body] (filter recursive? (get rules m))
                                     variant (delta-variants members body)
                                     t (head-tuples db head variant)]
                               (when-not (.has (:keys (.get cache m)) (vkey t)) (add-tuple! n t)))
                             [m n]))
                         group)]
          (doseq [[m n] news]
            (doseq [t (:tuples n)] (add-tuple! (.get cache m) t))
            (.set deltas m n))
          (recur (some (fn [[_ n]] (pos? (count (:tuples n)))) news)))))))

(defn- ensure!
  "Works out, in dependency order, every relation that the named ones read and that is not
  already worked out."
  [db names]
  (let [{:keys [closure order]} (:program db)
        needed (set (mapcat #(conj (get closure %) %) names))
        cache (:cache db)]
    (doseq [group order]
      (when (and (some #(contains? needed %) group)
                 (some #(not (.has cache %)) group))
        (solve-group! db group)))))

(defn defined? [db n] (contains? (:rules (:program db)) n))

(defn relation
  "The tuples of a rule, worked out once and kept until a fact it reads changes."
  [db n]
  (ensure! db [n])
  (.get (:cache db) n))

(defn q
  "Tuples of the find variables for every solution of the clauses. Clauses may call rules but not
  use not; put a not in a rule."
  [db find clauses]
  (ensure! db (keep #(when (= :call (clause-kind %)) (first %)) clauses))
  (let [out (js/Map.)]
    (doseq [b (solve db clauses)]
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
   :delta (js/Map.)
   :observers #js []})

(defn all-facts
  "Every current value, as facts."
  [db]
  (let [out #js []]
    (doseq [[e attrs] (:eav db)
            [a v] attrs]
      (.push out {:e e :a a :v v}))
    out))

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
  "Records the facts {:e :a :v} that change a current value, and calls the observers of rules that
  read a changed attribute and whose tuples changed. Returns the facts that changed something."
  [db facts]
  (let [changed (js/Set.)
        fresh #js []]
    (doseq [{:keys [e a v] :as fact} facts]
      (let [old (current db e a)]
        (when (not= (vkey old) (vkey v))
          (.push fresh fact)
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
    fresh))
