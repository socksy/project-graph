;; Linear: your projects, and the issues, milestones and blockers of the projects being viewed.
(ns linear)

(def ^:private projects-query
  "query { viewer { assignedIssues(first: 100, filter: { project: { null: false },
     state: { type: { nin: [\"completed\", \"canceled\"] } } }) { nodes { project { id name state } } } } }")

(def ^:private issue-fields
  "identifier title url branchName state { name type } assignee { isMe displayName } project { id }")

(def ^:private issues-query
  (str "query ProjectIssues($id: String!, $after: String) { project(id: $id) {
     id name url startedAt targetDate
     projectMilestones(first: 20) { nodes { id name sortOrder targetDate } }
     issues(first: 50, after: $after) {
       pageInfo { hasNextPage endCursor }
       nodes { id description updatedAt createdAt completedAt " issue-fields "
         projectMilestone { id } parent { identifier }
         relations(first: 10) { nodes { type relatedIssue { identifier } } }
         inverseRelations(first: 10) { nodes { type issue { " issue-fields " } } }
         attachments(first: 5) { nodes { url } } } } } }"))

(defn- ^:async graphql [ctx query variables]
  (let [res (js-await (js/fetch "https://api.linear.app/graphql"
                                #js {:method "POST"
                                     :headers #js {"Authorization" (get-in ctx [:secrets :linear])
                                                   "Content-Type" "application/json"}
                                     :body (js/JSON.stringify {:query query :variables variables})}))
        body (js-await (.json res))]
    (when (or (not (.-ok res)) (:errors body))
      (throw (js/Error. (str "Linear: " (or (:message (first (:errors body))) (.-status res))))))
    (:data body)))

(defn- facts [e attrs]
  (keep (fn [[a v]] (when (some? v) {:e e :a a :v v})) attrs))

(defn- issue-facts
  "What every issue says about itself, whichever project it was seen from."
  [i]
  (facts (:identifier i)
         {"ticket/title" (:title i)
          "ticket/url" (:url i)
          "ticket/branch" (:branchName i)
          "ticket/state" (get-in i [:state :type])
          "ticket/state-name" (get-in i [:state :name])
          "ticket/assignee" (get-in i [:assignee :displayName])
          "ticket/mine" (boolean (get-in i [:assignee :isMe]))
          "ticket/project" (get-in i [:project :id])}))

(defn- project-facts [{:keys [project milestones issues]}]
  (let [blocks (fn [i] (vec (sort (keep #(when (= "blocks" (:type %)) (get-in % [:relatedIssue :identifier]))
                                        (get-in i [:relations :nodes])))))
        ;; Issues elsewhere that block these, and which of these each one blocks
        outside (->> issues
                     (mapcat (fn [i] (keep #(when (and (= "blocks" (:type %))
                                                       (not= (:id project) (get-in % [:issue :project :id])))
                                              [(:issue %) (:identifier i)])
                                           (get-in i [:inverseRelations :nodes]))))
                     (group-by #(:identifier (first %))))]
    (concat
     (facts (:id project) {"project/name" (:name project) "project/url" (:url project)
                           "project/started" (:startedAt project) "project/target" (:targetDate project)})
     (mapcat (fn [m] (facts (:id m) {"milestone/name" (:name m) "milestone/project" (:id project)
                                     "milestone/order" (:sortOrder m) "milestone/target" (:targetDate m)}))
             milestones)
     (mapcat (fn [i] (concat (issue-facts i)
                             (facts (:identifier i)
                                    {"ticket/id" (:id i)
                                     "ticket/description" (:description i)
                                     "ticket/milestone" (get-in i [:projectMilestone :id])
                                     "ticket/parent" (get-in i [:parent :identifier])
                                     "ticket/blocks" (blocks i)
                                     "ticket/links" (vec (keep :url (get-in i [:attachments :nodes])))
                                     "ticket/created" (:createdAt i)
                                     "ticket/updated" (:updatedAt i)
                                     "ticket/completed" (:completedAt i)})))
             issues)
     (mapcat (fn [[k pairs]] (concat (issue-facts (first (first pairs)))
                                     (facts k {"ticket/blocks" (vec (sort (map second pairs)))})))
             outside))))

(defn- ^:async project! [ctx id]
  (loop [after nil issues []]
    (let [p (:project (js-await (graphql ctx issues-query {:id id :after after})))
          {:keys [hasNextPage endCursor]} (get-in p [:issues :pageInfo])
          issues (into issues (get-in p [:issues :nodes]))]
      (if hasNextPage
        (recur endCursor issues)
        {:project p :milestones (get-in p [:projectMilestones :nodes]) :issues issues}))))

(defn- viewed-projects [ctx]
  (map first ((:q ctx) ["?p"] '[(viewed-project ?p)])))

(def component
  {:name "linear"
   :schema (merge (into {} (map (fn [a] [a {:audience :user}])
                                ["project/name" "project/state" "project/url" "project/started" "project/target"
                                 "milestone/name" "milestone/project" "milestone/order"
                                 "milestone/target" "ticket/title" "ticket/url" "ticket/branch" "ticket/state"
                                 "ticket/state-name" "ticket/assignee" "ticket/mine" "ticket/project" "ticket/id"
                                 "ticket/description" "ticket/milestone" "ticket/parent" "ticket/created"
                                 "ticket/updated" "ticket/completed" "view/project" "source/error"
                                 "linear/default-project"]))
                  {"linear/my-projects" {:audience :user :many true}
                   "ticket/blocks" {:audience :user :many true}
                   "ticket/links" {:audience :user :many true}})
   :rules '[[(my-project ?p ?name) [linear :linear/my-projects ?p] [?p :project/name ?name]]
            ;; The project chosen in the page, or else your first started one
            [(viewed-project ?p) [view :view/project ?p]]
            [(viewed-project ?p) (not [view :view/project _]) [linear :linear/default-project ?p]]
            [(project-ticket ?k ?title ?state) (viewed-project ?p) [?k :ticket/project ?p]
             [?k :ticket/title ?title] [?k :ticket/state ?state]]
            [(source-error ?s ?message) [?s :source/error ?message]]]
   :server
   {:sources
    [{:name "linear-projects" :every 300
      :poll ^:async (fn [ctx]
              (let [ps (->> (get-in (js-await (graphql ctx projects-query {})) [:viewer :assignedIssues :nodes])
                            (map :project)
                            (remove #(= "canceled" (:state %)))
                            (distinct)
                            (sort-by :name)
                            (sort-by #(if (= "started" (:state %)) 0 1)))]
                {:scope "projects"
                 :facts (concat (mapcat (fn [p] (facts (:id p) {"project/name" (:name p) "project/state" (:state p)})) ps)
                                [{:e "linear" :a "linear/my-projects" :v (vec (distinct (map :id ps)))}
                                 {:e "linear" :a "linear/default-project" :v (:id (first ps))}])}))}
     {:name "linear-issues" :every 60 :watch "viewed-project"
      :poll ^:async (fn [ctx]
              (let [ids (viewed-projects ctx)
                    results (js-await (js/Promise.all (map #(project! ctx %) ids)))]
                {:scope (str "issues:" (.join (vec (sort ids)) ","))
                 :facts (mapcat project-facts results)}))}]}
   :page
   {:views
    [{:name "projects" :slot "header" :watch "my-project"
      :render (fn [tuples ctx]
                (let [viewed (first (first ((:q ctx) ["?p"] '[(viewed-project ?p)])))]
                  [:select {:aria-label "Project"
                            :on-change (fn [e] ((:record! ctx) [{:e "view" :a "view/project" :v (.-value (.-target e))}]))}
                   (for [[p n] tuples] [:option {:value p :selected (= p viewed)} n])]))}
     {:name "tickets" :watch "project-ticket"
      :render (fn [tuples _]
                [:ul (for [[k title state] (sort-by first tuples)] [:li [:b k] " " title " · " state])])}
     {:name "errors" :slot "header" :watch "source-error"
      :render (fn [tuples _] (for [[s m] tuples] [:p {:class "warn"} (str s ": " m)]))}]}
   :css "body{font:14px/1.4 Inter,system-ui,sans-serif;margin:24px}"})
