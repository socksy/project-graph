;; GitHub, through its API with a token from the settings, else the gh CLI: the state of PRs linked
;; from tickets, and PRs waiting on your review.
(ns github
  (:require ["../platform/system.mjs" :refer [facts]]))

(defn pr-url? [u] (boolean (and (string? u) (re-matches #"https://github\.com/[^/]+/[^/]+/pull/\d+" u))))

(defn- pr-repo [u] (second (re-find #"https://github\.com/([^/]+/[^/]+)/pull/" u)))

(def ^:private pr-fields
  "url number title state isDraft createdAt mergedAt closedAt headRefName author { login } repository { nameWithOwner }
   commits(last: 1) { nodes { commit { statusCheckRollup { state } } } }")

(defn- query [urls]
  (str "query { rr: search(query: \"is:pr is:open archived:false user-review-requested:@me\", type: ISSUE, first: 30) { nodes { ... on PullRequest { " pr-fields " } } }\n"
       (.join (vec (map-indexed
                    (fn [i [repo us]]
                      (let [[owner name] (.split repo "/")]
                        (str "r" i ": repository(owner: " (js/JSON.stringify owner) ", name: " (js/JSON.stringify name) ") { "
                             (.join (vec (for [u us :let [n (re-find #"\d+$" u)]]
                                           (str "p" n ": pullRequest(number: " n ") { " pr-fields " }")))
                                    " ")
                             " }")))
                    (group-by pr-repo urls)))
              "\n")
       " }"))

(defn- pr-facts [pr]
  (facts (:url pr)
          {"pr/number" (:number pr)
           "pr/title" (:title pr)
           "pr/state" (cond (:isDraft pr) "draft" (= "OPEN" (:state pr)) "open" (= "MERGED" (:state pr)) "merged" :else "closed")
           "pr/checks" (case (get-in pr [:commits :nodes 0 :commit :statusCheckRollup :state])
                         "SUCCESS" "pass" ("FAILURE" "ERROR") "fail" ("PENDING" "EXPECTED") "pending" nil)
           "pr/created" (:createdAt pr)
           "pr/merged" (:mergedAt pr)
           "pr/closed" (:closedAt pr)
           "pr/head" (:headRefName pr)
           "pr/author" (get-in pr [:author :login])
           "pr/repo" (get-in pr [:repository :nameWithOwner])}))

(defn- ^:async gh [q]
  (let [{:keys [execFile]} (js-await (js/import "node:child_process"))]
    (js-await (js/Promise.
               (fn [ok fail]
                 (execFile "gh" #js ["api" "graphql" "-f" (str "query=" q)] #js {:maxBuffer 20000000}
                           (fn [err out stderr]
                             (let [data (when (seq out) (:data (js/JSON.parse out)))]
                               (cond (and err (= "ENOENT" (.-code err)))
                                     (fail (js/Error. "Add a GitHub token in Settings, or install gh and run gh auth login"))
                                     (and err (nil? data)) (fail (js/Error. (str "gh: " (.trim (str stderr out)))))
                                     :else (ok data))))))))))

(defn- ^:async api [token q]
  (let [res (js-await (js/fetch "https://api.github.com/graphql"
                                #js {:method "POST"
                                     :headers #js {"Authorization" (str "Bearer " token) "Content-Type" "application/json"}
                                     :body (js/JSON.stringify {:query q})}))
        body (js-await (.json res))]
    ;; Like gh, partial data counts: a PR that's gone shouldn't hide the others.
    (when (or (not (.-ok res)) (and (:errors body) (nil? (:data body))))
      (throw (js/Error. (str "GitHub: " (or (:message (first (:errors body))) (:message body) (.-status res))))))
    (:data body)))

(defn- graphql [ctx q]
  (if-let [token ((:secret ctx) "github-token")] (api token q) (gh q)))

(def component
  {:name "github"
   :title "GitHub"
   :enabled-by "github"
   :settings [{:key "github" :type :toggle :label "Show PRs and review requests" :default true}
              {:key "github-token" :type :secret :label "Token" :env "GITHUB_TOKEN" :file [:github :token]
               :help (list "Not needed if " [:code "gh"] " is installed and set up. Otherwise GitHub → Settings → Developer settings → "
                          "Fine-grained tokens, with read-only access to pull requests")}]
   :commands {"open-in-github" {:when (fn [t] (:pr t)) :why (fn [t] (str (:key t) " has no PR")) :run (fn [t] [[:open (get-in t [:pr :url])]])}}
   :schema (merge (into {} (map (fn [a] [a {:audience :user}])
                                ["pr/number" "pr/title" "pr/state" "pr/checks" "pr/created" "pr/merged" "pr/closed"
                                 "pr/head" "pr/author" "pr/repo"]))
                  {"github/review-requests" {:audience :user :many true}})
   :fns {"pr-url?" pr-url?}
   :rules '[[(linked-pr ?k ?u) [?k :ticket/links ?u] [(pr-url? ?u)]]
            [(ticket-pr ?k ?u ?number ?state) (linked-pr ?k ?u) [?u :pr/number ?number] [?u :pr/state ?state]]
            [(review-request ?u) [github :github/review-requests ?u]]
            [(pr-row ?u ?number ?title ?state ?checks ?created ?merged ?closed ?head ?author ?repo)
             [?u :pr/number ?number] [?u :pr/state ?state] [(get-else ?u :pr/title "") ?title]
             [(get-else ?u :pr/checks nil) ?checks] [(get-else ?u :pr/created nil) ?created]
             [(get-else ?u :pr/merged nil) ?merged] [(get-else ?u :pr/closed nil) ?closed]
             [(get-else ?u :pr/head nil) ?head] [(get-else ?u :pr/author nil) ?author] [(get-else ?u :pr/repo nil) ?repo]]]
   :server
   {:sources
    [{:name "github" :every 60 :watch "linked-pr"
      :poll ^:async (fn [ctx]
              (let [urls (vec (distinct (map second ((:q ctx) ["?k" "?u"] '[(linked-pr ?k ?u)]))))
                    data (js-await (graphql ctx (query urls)))
                    requested (keep #(when (:url %) %) (get-in data [:rr :nodes]))
                    linked (for [[k repo] data :when (not= k "rr") [_ pr] repo :when pr] pr)]
                {:scope "github"
                 :facts (concat (mapcat pr-facts (vals (into {} (map (juxt :url identity) (concat requested linked)))))
                                [{:e "github" :a "github/review-requests" :v (vec (map :url requested))}])}))}]}})
