;; Linear, as a source of tickets: your projects, and the issues, milestones and blockers of the
;; projects being viewed, written in the shape tickets.cljs describes.
(ns linear
  (:require ["../platform/system.mjs" :refer [facts]]))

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
  (let [key (or ((:secret ctx) "linear-key") (throw (js/Error. "No API key yet: add one in Settings (SPC s)")))
        res (js-await (js/fetch "https://api.linear.app/graphql"
                                #js {:method "POST"
                                     :headers #js {"Authorization" key
                                                   "Content-Type" "application/json"}
                                     :body (js/JSON.stringify {:query query :variables variables})}))
        body (js-await (.json res))]
    (when (or (not (.-ok res)) (:errors body))
      (throw (js/Error. (str "Linear: " (or (:message (first (:errors body))) (.-status res))))))
    (:data body)))

(defn- status
  "Linear's state, as the board's status."
  [{:keys [type name]}]
  (case type
    "completed" "done"
    "canceled" "canceled"
    "started" (if (.includes (.toLowerCase (or name "")) "review") "review" "progress")
    "todo"))

(defn- issue-facts
  "What every issue says about itself, whichever project it was seen from."
  [i]
  (facts (:identifier i)
         {"ticket/title" (:title i)
          "ticket/url" (:url i)
          "ticket/branch" (:branchName i)
          "ticket/status" (status (:state i))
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
     (facts (:id project) {"project/name" (:name project) "project/url" (:url project) "project/source" "linear"
                           "project/started" (:startedAt project) "project/target" (:targetDate project)})
     (mapcat (fn [m] (facts (:id m) {"milestone/name" (:name m) "milestone/project" (:id project)
                                     "milestone/order" (:sortOrder m) "milestone/target" (:targetDate m)}))
             milestones)
     (mapcat (fn [i] (concat (issue-facts i)
                             (facts (:identifier i)
                                    {"ticket/source-id" (:id i)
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

(def component
  {:name "linear"
   :title "Linear"
   :settings [{:key "linear-key" :type :secret :label "API key" :env "linear_api_key" :file [:linear :api-key]
               :help "Linear → Settings → Security & access → Personal API keys"}]
   :commands {"open-in-linear" {:when (fn [t] (= "issue" (:kind t))) :why "A PR has no Linear issue" :run (fn [t] [[:open (:url t)]])}}
   :server
   {:sources
    [{:name "linear-projects" :every 300
      :poll ^:async (fn [ctx]
              (let [ps (->> (get-in (js-await (graphql ctx projects-query {})) [:viewer :assignedIssues :nodes])
                            (map :project)
                            (remove #(= "canceled" (:state %)))
                            (group-by :id)
                            (vals)
                            (map first)
                            (sort-by :name)
                            (sort-by #(if (= "started" (:state %)) 0 1)))]
                {:scope "projects"
                 :facts (mapcat (fn [i p] (facts (:id p) {"project/name" (:name p) "project/source" "linear"
                                                          "project/mine" true "project/rank" i}))
                                (range) ps)}))}
     {:name "linear-issues" :every 60 :watch "viewed-project"
      :poll ^:async (fn [ctx]
              (let [ids (map first ((:q ctx) ["?p"] '[(viewed-project ?p) [?p :project/source "linear"]]))
                    results (js-await (js/Promise.all (map #(project! ctx %) ids)))]
                ;; One scope for every viewed project, so a project no longer viewed is cleared away.
                {:scope "issues"
                 :facts (mapcat project-facts results)}))}]}})
