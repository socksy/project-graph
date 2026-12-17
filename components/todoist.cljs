;; Todoist: which task tracks each ticket, and your inbox project.
(ns todoist)

;; linear-todoist-sync writes this line into the description of each Todoist task it creates.
(defn- linear-id [description]
  (second (re-find #"Linear ID: ([a-f0-9-]+)" (or description ""))))

(def component
  {:name "todoist"
   :title "Todoist"
   :enabled-by "todoist"
   :settings [{:key "todoist" :type :toggle :label "Show Todoist tasks" :default (fn [setting] (some? (setting "todoist-key")))}
              {:key "todoist-key" :type :secret :label "API key" :env "todoist_api_key" :file [:todoist :api-key]
               :help "Todoist → Settings → Integrations → Developer"}
              {:key "inbox-name" :type :text :label "Inbox project" :help "The project g i opens"}]
   :commands {"open-in-todoist" {:when (fn [t] (:todoist t)) :why (fn [t] (str (:key t) " has no Todoist task")) :run (fn [t] [[:open (:todoist t)]])}
              "open-todoist-inbox" {:when (fn [_ ctx] ((:current ctx) "todoist" "todoist/inbox")) :why "Your Todoist inbox project wasn't found"
                                    :run (fn [_ ctx] [[:open ((:current ctx) "todoist" "todoist/inbox")]])}}
   :schema {"todoist/linear-id" {:audience :user}
            "todoist/inbox" {:audience :user}}
   :rules '[[(ticket-task ?k ?task) [?k :ticket/source-id ?lid] [?task :todoist/linear-id ?lid]]
]
   :server
   {:sources
    [{:name "todoist" :every 120
      :poll ^:async (fn [ctx]
              (let [res (js-await (js/fetch "https://api.todoist.com/api/v1/sync"
                                            #js {:method "POST"
                                                 :headers #js {"Authorization" (str "Bearer " (or ((:secret ctx) "todoist-key") (throw (js/Error. "No API key yet: add one in Settings"))))
                                                               "Content-Type" "application/x-www-form-urlencoded"}
                                                 :body "sync_token=*&resource_types=%5B%22items%22%2C%22projects%22%5D"}))
                    _ (when-not (.-ok res) (throw (js/Error. (str "Todoist: " (.-status res)))))
                    {:keys [items projects]} (js-await (.json res))
                    inbox (:id (first (filter #(= (:name %) ((:setting ctx) "inbox-name")) projects)))]
                {:scope "todoist"
                 :facts (concat (keep (fn [t] (when-let [lid (linear-id (:description t))]
                                                {:e (str "https://app.todoist.com/app/task/" (:id t)) :a "todoist/linear-id" :v lid}))
                                      items)
                                (when inbox [{:e "todoist" :a "todoist/inbox"
                                              :v (str "https://app.todoist.com/app/project/" inbox)}]))}))}]}})
