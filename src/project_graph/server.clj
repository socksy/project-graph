(ns linear-todoist-sync.graph-server
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [babashka.http-client :as http]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [linear-todoist-sync.core :as core]
            [linear-todoist-sync.graph :as g]
            [org.httpkit.server :as server]))

;; Credentials and config

(defn- secrets []
  (let [file (when (fs/exists? "secrets.edn") (edn/read-string (slurp "secrets.edn")))]
    {:linear (or (not-empty (System/getenv "linear_api_key")) (get-in file [:linear :api-key]))
     :todoist (or (not-empty (System/getenv "todoist_api_key")) (get-in file [:todoist :api-key]))}))

(defn- graph-config []
  (let [config (core/config)]
    (merge {:port 8787
            :code-dir (str (fs/home) "/code")
            :philosophy-file (str (fs/home) "/code/clojure-talks/PHILOSOPHY_SYNTHESIS.md")
            :repos {}
            :inbox-name (get-in config [:todoist :project-name])}
           (:graph config))))

;; Linear

(defn- linear! [api-key query variables]
  (let [resp (http/post "https://api.linear.app/graphql"
                        {:headers {"Authorization" api-key "Content-Type" "application/json"}
                         :body (json/generate-string {:query query :variables variables})
                         :throw false})
        body (json/parse-string (:body resp) true)]
    (when (or (not= 200 (:status resp)) (:errors body))
      (throw (ex-info (str "Linear: " (or (some-> body :errors first :message) (:status resp))) {})))
    (:data body)))

(def ^:private my-projects-query (slurp (io/resource "my-projects.graphql")))
(def ^:private project-issues-query (slurp (io/resource "project-issues.graphql")))

(defn- my-projects! [api-key]
  (->> (linear! api-key my-projects-query {})
       :viewer :assignedIssues :nodes
       (map :project)
       distinct
       (remove #(= "canceled" (:state %)))
       (sort-by (juxt #(if (= "started" (:state %)) 0 1) :name))))

(defn- project! [api-key project-id]
  (loop [after nil issues []]
    (let [project (:project (linear! api-key project-issues-query {:id project-id :after after}))
          {:keys [hasNextPage endCursor]} (-> project :issues :pageInfo)
          issues (into issues (-> project :issues :nodes))]
      (if hasNextPage
        (recur endCursor issues)
        {:project (select-keys project [:id :name :url :startedAt :targetDate])
         :milestones (-> project :projectMilestones :nodes)
         :issues issues}))))

;; GitHub

(def ^:private pr-fields
  "url number title state isDraft createdAt mergedAt closedAt headRefName author { login } repository { nameWithOwner }
   commits(last: 1) { nodes { commit { statusCheckRollup { state } } } }")

(defn- pr-status [pr]
  {:url (:url pr)
   :number (:number pr)
   :title (:title pr)
   :state (cond (:isDraft pr) :draft
                (= "OPEN" (:state pr)) :open
                (= "MERGED" (:state pr)) :merged
                :else :closed)
   :checks (case (get-in pr [:commits :nodes 0 :commit :statusCheckRollup :state])
             "SUCCESS" :pass
             ("FAILURE" "ERROR") :fail
             ("PENDING" "EXPECTED") :pending
             nil)
   :created (:createdAt pr)
   :merged-at (:mergedAt pr)
   :closed-at (:closedAt pr)
   :head (:headRefName pr)
   :author (get-in pr [:author :login])
   :repo (get-in pr [:repository :nameWithOwner])})

(defn- github-query [pr-urls]
  (let [by-repo (group-by g/pr-repo pr-urls)]
    (str "query { rr: search(query: \"is:pr is:open archived:false user-review-requested:@me\", type: ISSUE, first: 30) { nodes { ... on PullRequest { " pr-fields " } } }\n"
         (str/join "\n"
                   (map-indexed
                    (fn [i [repo urls]]
                      (let [[owner name] (str/split repo #"/")]
                        (str "r" i ": repository(owner: " (json/generate-string owner) ", name: " (json/generate-string name) ") { "
                             (str/join " " (for [u urls :let [n (re-find #"\d+$" u)]]
                                             (str "p" n ": pullRequest(number: " n ") { " pr-fields " }")))
                             " }")))
                    by-repo))
         " }")))

(defn- github! [pr-urls]
  (let [{:keys [exit out err]} (p/shell {:out :string :err :string :continue true}
                                        "gh" "api" "graphql" "-f" (str "query=" (github-query pr-urls)))
        data (:data (json/parse-string out true))]
    (when (and (not= 0 exit) (nil? data))
      (throw (ex-info (str "gh: " (str/trim (str err out))) {})))
    (let [rr (keep #(when (:url %) (pr-status %)) (-> data :rr :nodes))
          attached (for [[k repo] data :when (not= :rr k), [_ pr] repo :when pr] (pr-status pr))]
      {:prs (into {} (map (juxt :url identity)) (concat rr attached))
       :review-request-urls (mapv :url rr)})))

;; Claude Code sessions

(defonce ^:private session-cache (atom {}))

(defn- grab [re line] (second (re-find re line)))

(defn- scan-session [path]
  (with-open [r (io/reader (str path))]
    (reduce (fn [acc line]
              (let [b (when (str/includes? line "\"gitBranch\":\"") (grab #"\"gitBranch\":\"([^\"]+)\"" line))
                    t (grab #"\"timestamp\":\"([^\"]+)\"" line)]
                (cond-> acc
                  b (update-in [:branch-counts b] (fnil inc 0))
                  (and t (nil? (:start acc))) (assoc :start t)
                  t (assoc :end t)
                  (str/starts-with? line "{\"type\":\"ai-title\"") (assoc :title (:aiTitle (json/parse-string line true)))
                  (str/starts-with? line "{\"type\":\"custom-title\"") (assoc :name (:customTitle (json/parse-string line true)))
                  (and (nil? (:cwd acc)) (str/includes? line "\"cwd\":\"")) (assoc :cwd (grab #"\"cwd\":\"([^\"]+)\"" line)))))
            {:id (str (fs/strip-ext (fs/file-name path))) :branch-counts {}}
            (line-seq r))))

(defn- sessions! []
  (let [paths (fs/glob (str (fs/home) "/.claude/projects") "*/*.jsonl")]
    (->> paths
         (mapv (fn [path]
                 (let [stamp [(fs/size path) (str (fs/last-modified-time path))]
                       cached (get @session-cache (str path))]
                   (if (= stamp (:stamp cached))
                     (:data cached)
                     (let [data (scan-session path)]
                       (swap! session-cache assoc (str path) {:stamp stamp :data data})
                       data)))))
         (filterv :cwd))))

(defn- read-log [file]
  (if (fs/exists? file)
    (->> (str/split-lines (slurp file)) (remove str/blank?) (mapv edn/read-string))
    []))

(defn- append-log! [file entry]
  (fs/create-dirs (fs/parent file))
  (spit file (str (pr-str entry) "\n") :append true))

(def ^:private launches-file
  (str (fs/xdg-state-home) "/linear-todoist-sync/launches.edn"))

(defn- launches! [] (read-log launches-file))

(defn- record-launch! [entry] (append-log! launches-file entry))

;; Todoist

(defn- todoist! [api-key]
  (let [resp (http/post "https://api.todoist.com/api/v1/sync"
                        {:headers {"Authorization" (str "Bearer " api-key)
                                   "Content-Type" "application/x-www-form-urlencoded"}
                         :body "sync_token=*&resource_types=%5B%22items%22%2C%22projects%22%5D"
                         :throw false})]
    (when (>= (:status resp) 400)
      (throw (ex-info (str "Todoist: " (:status resp)) {})))
    (select-keys (json/parse-string (:body resp) true) [:items :projects])))

;; Assembling

(defn- repo-dirs [{:keys [repos code-dir]} repo-names]
  (into {}
        (keep (fn [repo]
                (let [dir (or (get repos repo)
                              (first (filter fs/directory? [(str code-dir "/" repo)
                                                            (str code-dir "/" (second (str/split repo #"/")))])))]
                  (when dir [repo (str dir)]))))
        repo-names))

(defn- attempt [label f fallback]
  (try {:value (f)}
       (catch Exception e
         {:value fallback :warning (str label ": " (ex-message e))})))

(defn- load-model! [{:keys [linear todoist]} cfg project-id]
  (let [{:keys [project milestones issues]} (project! linear project-id)
        pr-urls (->> issues (mapcat #(-> % :attachments :nodes)) (map :url) (filter g/pr-url?) distinct)
        gh (future (attempt "GitHub" #(github! pr-urls) {:prs {} :review-request-urls []}))
        todo (future (if todoist (attempt "Todoist" #(todoist! todoist) {}) {:value {}}))
        sessions (future (sessions!))
        {:keys [prs review-request-urls]} (:value @gh)]
    (assoc (g/model {:project project
                     :milestones milestones
                     :issues issues
                     :prs prs
                     :review-request-urls review-request-urls
                     :sessions @sessions
                     :launches (launches!)
                     :todoist-tasks (:items (:value @todo))
                     :repo-dirs (repo-dirs cfg (distinct (keep :repo (vals prs))))
                     :now (System/currentTimeMillis)})
           :todoist-inbox (some->> (core/find-project-id (:projects (:value @todo)) (:inbox-name cfg))
                                  (str "https://app.todoist.com/app/project/"))
           :warnings (vec (keep :warning [@gh @todo]))
           :loaded-at (System/currentTimeMillis))))

;; Page

(def ^:private dot-bin
  (delay (or (some-> (fs/which "dot") str)
             (let [{:keys [exit out]} (p/shell {:out :string :continue true}
                                               "nix" "build" "--no-link" "--print-out-paths" "nixpkgs#graphviz")]
               (when (zero? exit) (str (str/trim (last (str/split-lines out))) "/bin/dot")))
             (throw (ex-info "Graphviz not found: install it or make nix available" {})))))

(defn- svg [dot-src]
  (let [{:keys [exit out err]} (p/shell {:in dot-src :out :string :err :string :continue true} @dot-bin "-Tsvg")]
    (when-not (zero? exit) (throw (ex-info (str "dot: " err) {})))
    (subs out (str/index-of out "<svg"))))

(defn- client-node [{:keys [key kind title description url state owner mine? pr sessions todoist-id repo-dir branch]}]
  {:key key :kind kind :title title :description description :url url
   :state (g/state-names state) :owner (if mine? "you" owner)
   :pr (when pr (select-keys pr [:url :number :state]))
   :sessions (mapv (fn [s] {:id (:id s) :start (:start s) :end (:end s) :title (or (:title s) (:name s))}) sessions)
   :todoist (when todoist-id (str "https://app.todoist.com/app/task/" todoist-id))
   :canStart (boolean (and (= :issue kind) branch repo-dir))})

(defn- esc-html [s]
  (-> (str s) (str/replace "&" "&amp;") (str/replace "<" "&lt;") (str/replace ">" "&gt;") (str/replace "\"" "&quot;")))

(defn- card-html [m {:keys [with-state?]} node]
  (str "<button class=\"card " (g/node-classes node) "\" data-key=\"" (esc-html (:key node)) "\" title=\"" (esc-html (:title node)) "\">"
       "<b>" (esc-html (g/heading node)) (when with-state? (str " · " (esc-html (str/lower-case (g/state-names (:state node)))))) "</b>"
       "<span>" (esc-html (:title node)) "</span>"
       (when-let [sub (g/subline node)] (str "<small>" (esc-html sub) "</small>"))
       (when-let [blocked (g/blocked-line m node)] (str "<small class=\"blocked\">" (esc-html blocked) "</small>"))
       "</button>"))

(defn- lane-html [m opts label tickets]
  (str "<div class=\"lane\"><h3>" (esc-html label) "</h3><div class=\"cards\">"
       (str/join (map #(card-html m opts %) tickets)) "</div></div>"))

(defn- tickets-html [m tickets]
  (let [{:keys [linked loose]} (g/split-related m tickets)]
    (str (when (seq linked)
           (str "<div class=\"g\">" (str/join (map #(svg (g/section-dot m %)) (g/components m linked))) "</div>"))
         (str/join (for [[state ts] (g/lanes loose)]
                     (if (= :done state)
                       (str "<details class=\"lane\"><summary>Done · " (count ts) "</summary><div class=\"cards\">"
                            (str/join (map #(card-html m {} %) ts)) "</div></details>")
                       (lane-html m {} (g/state-names state) ts)))))))

(defn- yours-html [m]
  (let [{:keys [ready blocked reviews]} (g/yours m)
        lanes (for [[label ts] [["Ready to work on" ready] ["Blocked" blocked] ["Waiting on your review" reviews]]
                    :when (seq ts)]
                (lane-html m {:with-state? true} label ts))]
    (str "<section class=\"ms yours\"><h2>Mine</h2>"
         (if (seq lanes) (str/join lanes) "<p class=\"empty\">Nothing assigned to you or waiting on your review in this project.</p>")
         "</section>")))

(defn- day-label [iso]
  (when iso (.format (java.time.LocalDate/parse (subs iso 0 10)) (java.time.format.DateTimeFormatter/ofPattern "d MMM yyyy"))))

(def ^:private warn-icon
  "<svg class=\"warn-icon\" viewBox=\"0 0 16 16\" aria-hidden=\"true\"><path d=\"M8 1.5 15 14H1z\"/><path class=\"mark\" d=\"M8 6v4M8 11.5v.5\"/></svg>")

(defn- share [n total] (if (pos? total) (* 100.0 (/ n total)) 0))

(defn- meter-html [{:keys [id name done review draft total target days-late mine-open]}]
  (str "<li><a href=\"#ms-" (esc-html id) "\">" (esc-html name) "</a>"
       "<span class=\"num\">" done "/" total "</span>"
       "<span class=\"meter\" role=\"img\" aria-label=\"" done " of " total " done, " review " in review, " draft " in a draft PR\">"
       "<i class=\"done\" style=\"width:" (share done total) "%\"></i>"
       "<i class=\"review\" style=\"width:" (share review total) "%\"></i>"
       "<i class=\"draft\" style=\"width:" (share draft total) "%\"></i></span>"
       "<span class=\"due" (when days-late " late") "\">"
       (str/join " · " (remove str/blank? [(when (pos? review) (str review " in review"))
                                         (when (pos? draft) (str draft " draft PR" (when (> draft 1) "s")))
                                         (cond (and days-late (pos? mine-open)) (str "<span class=\"overdue\">" warn-icon days-late " days late · " mine-open " of yours open</span>")
                                               days-late (str "<span class=\"overdue\">" days-late " days late</span>")
                                               target (str "due " (esc-html (day-label target))))]))
       "</span></li>"))

(defn- pace-text [{:keys [pace finish target]}]
  (cond (nil? pace) ""
        (zero? pace) "Nothing was completed in the last 4 weeks."
        :else (str "At the last 4 weeks' pace (" (format "%.1f" pace) " a week), the rest would be done around "
                   (day-label finish)
                   (when (and target (pos? (compare finish target))) (str ", after the " (day-label target) " target"))
                   ".")))

(defn- progress-html [m]
  (let [{:keys [weeks target milestones] :as p} (g/progress m (java.time.LocalDate/now))
        {:keys [done review draft open]} (peek weeks)]
    (str "<section class=\"ms progress\"><h2>Progress</h2><div class=\"progress-grid\"><div>"
         (when (seq weeks)
           (str "<p class=\"headline\"><b>" done "</b> done, <b>" review "</b> in review, <b>" draft "</b> in draft PRs, <b>" open "</b> with no PR yet"
                (when target (str " · target " (esc-html (day-label target)))) "</p>"
                "<p class=\"pace\">" (esc-html (pace-text p)) "</p>"
                "<div id=\"burnup\" class=\"burnup\" role=\"img\" aria-label=\"Tickets done, in review, in draft PRs and with no PR, week by week. Now "
                done " done, " review " in review, " draft " in draft PRs, " open " with no PR.\"></div>"
                "<div class=\"chart-key\"><span><i style=\"background:var(--chart-done)\"></i>done (completed or PR merged)</span>"
                "<span><i style=\"background:var(--chart-review)\"></i>in review (PR open)</span>"
                "<span><i style=\"background:var(--chart-draft)\"></i>draft PR</span>"
                "<span><i style=\"background:var(--chart-open)\"></i>no PR yet</span></div>"
                "<details class=\"table-view\"><summary>Table</summary><table><thead><tr><th>Week of</th><th>Done</th><th>In review</th><th>Draft PR</th><th>No PR</th></tr></thead><tbody>"
                (str/join (for [w weeks]
                            (str "<tr><td>" (esc-html (day-label (:date w))) "</td><td>" (:done w) "</td><td>" (:review w) "</td><td>" (:draft w) "</td><td>" (:open w) "</td></tr>")))
                "</tbody></table></details>"))
         "</div><ul class=\"meters\">" (str/join (map meter-html milestones)) "</ul></div></section>")))

(defn- section-html [m cluster]
  (let [tickets (g/section-tickets m (:id cluster))]
    (str "<section class=\"ms\" id=\"ms-" (esc-html (:id cluster)) "\"><h2>" (esc-html (g/section-label cluster tickets)) "</h2>"
         (tickets-html m tickets) "</section>")))

(defn- sections-html [{:keys [clusters] :as m}]
  (str (progress-html m) (yours-html m) (str/join (pmap #(section-html m %) clusters))))

(def ^:private page-template (slurp (io/resource "graph-page.html")))

(defn- page [{:keys [project nodes warnings] :as m} projects token]
  (let [data (json/generate-string {:token token
                                    :project (:id project)
                                    :inbox (:todoist-inbox m)
                                    :burnup (select-keys (g/progress m (java.time.LocalDate/now)) [:weeks :target])
                                    :nodes (into {} (map (fn [[k n]] [k (client-node n)]) nodes))})
        values {"TITLE" (esc-html (:name project))
                "PROJECT_URL" (esc-html (:url project))
                "PICKER" (str/join (for [p projects]
                                     (str "<option value=\"" (esc-html (:id p)) "\""
                                          (when (= (:id p) (:id project)) " selected") ">"
                                          (esc-html (:name p)) "</option>")))
                "LOADED_AT" (str (:loaded-at m))
                "WARNINGS" (str/join (for [w warnings] (str "<p class=\"warn\">" (esc-html w) "</p>")))
                "SVG" (sections-html m)
                ;; </ would end the script element early
                "DATA" (str/replace data "</" "<\\/")}]
    (str/replace page-template #"%%(\w+)%%" (fn [[_ placeholder]] (values placeholder)))))

(defn- error-page [message]
  {:status 500 :headers {"Content-Type" "text/html; charset=utf-8"}
   :body (str "<!DOCTYPE html><meta charset=utf-8><title>Graph error</title><body style=\"font:16px system-ui;padding:40px\"><h1>Couldn't build the graph</h1><pre>"
              (esc-html message) "</pre><p><a href=\"/\">Try again</a></p>")})

;; Server

(defonce ^:private models (atom {}))

(defn- query-param [query-string k]
  (some (fn [kv] (let [[a b] (str/split kv #"=" 2)] (when (= a k) (java.net.URLDecoder/decode (str b) "UTF-8"))))
        (str/split (or query-string "") #"&")))

(defn- fresh? [m now refresh?]
  (and m (not refresh?) (< (- now (:loaded-at m)) 120000)))

(defn- model! [secrets cfg project-id refresh?]
  (let [cached (get @models project-id)]
    (if (fresh? cached (System/currentTimeMillis) refresh?)
      cached
      (let [m (load-model! secrets cfg project-id)]
        (swap! models assoc project-id m)
        m))))

(defn- serve-page [secrets cfg token {:keys [query-string]}]
  (try
    (let [projects (my-projects! (:linear secrets))
          project-id (or (query-param query-string "project") (:id (first projects)))]
      (if-not project-id
        (error-page "No Linear projects with issues assigned to you.")
        {:status 200 :headers {"Content-Type" "text/html; charset=utf-8"}
         :body (page (model! secrets cfg project-id (query-param query-string "refresh")) projects token)}))
    (catch Exception e
      (error-page (ex-message e)))))

(defn- json-response [status body]
  {:status status :headers {"Content-Type" "application/json"} :body (json/generate-string body)})

(defn- same-origin? [{:keys [headers]} port]
  (contains? #{(str "http://127.0.0.1:" port) (str "http://localhost:" port)} (get headers "origin")))

(defn- launch-argv [{:keys [terminal shell os]} plan]
  (if terminal
    (into terminal (g/login-shell-argv shell plan))
    (g/terminal-argv os shell plan)))

(defn- launch! [cfg {:keys [project verb key session]}]
  (let [plan (if (= verb "claude")
               (g/repo-plan (get-in @models [project :repo-dir]))
               (g/launch-plan (get-in @models [project :nodes key]) verb session
                              {:philosophy-file (:philosophy-file cfg) :new-session-id (str (random-uuid))}))]
    (if (:error plan)
      (json-response 400 plan)
      (let [{:keys [exit err]} (apply p/shell {:out :string :err :string :continue true} (launch-argv cfg plan))]
        (if-not (zero? exit)
          (json-response 500 {:error (str "Couldn't open the terminal: " (str/trim (str err)))})
          (do (when-let [id (:session-id plan)]
                (record-launch! {:session-id id :key key :verb verb :project project}))
              (json-response 200 {:ok true})))))))

(defn- act [cfg token {:keys [body headers] :as req}]
  (let [params (try (json/parse-string (slurp body) true) (catch Exception _ nil))
        resp (cond
               (not (str/starts-with? (str (get headers "content-type")) "application/json")) (json-response 415 {:error "JSON only"})
               (not (same-origin? req (:port cfg))) (json-response 403 {:error "Bad origin"})
               (not= token (:token params)) (json-response 403 {:error "Bad token"})
               :else (launch! cfg params))]
    (println (str (java.time.LocalDateTime/now)) "act" (:verb params) (:key params) (:status resp)
             (when (not= 200 (:status resp)) (str (:body resp) " origin=" (get headers "origin"))))
    (flush)
    resp))

(defn -main [& args]
  (let [opts (cli/parse-opts args {:spec {:port {:coerce :long} :open {:coerce :boolean}}})
        cfg (merge (graph-config)
                   (select-keys opts [:port])
                   {:shell (or (System/getenv "SHELL") "/bin/sh")
                    :os (if (str/includes? (str/lower-case (System/getProperty "os.name")) "mac") :mac :linux)})
        secrets (secrets)
        token (str (random-uuid))]
    (when-not (:linear secrets)
      (binding [*out* *err*] (println "No Linear API key: set $linear_api_key or add it to secrets.edn"))
      (System/exit 1))
    (server/run-server (fn [{:keys [uri request-method] :as req}]
                         (case [request-method uri]
                           [:get "/"] (serve-page secrets cfg token req)
                           [:post "/act"] (act cfg token req)
                           {:status 404 :body "Not found"}))
                       {:ip "127.0.0.1" :port (:port cfg)})
    (let [url (str "http://127.0.0.1:" (:port cfg) "/")]
      (println "Project graph at" url)
      (when (:open opts) (p/shell {:continue true} (if (fs/which "open") "open" "xdg-open") url)))
    @(promise)))

;; Login agent

(def ^:private agent-label "local.linear-todoist-sync.graph")

(defn- agent-plist [repo-dir log-file]
  (str "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
       "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
       "<plist version=\"1.0\"><dict>\n"
       "<key>Label</key><string>" agent-label "</string>\n"
       ;; A login shell so bb, gh and nix are on PATH as they are in a terminal
       "<key>ProgramArguments</key><array><string>/bin/zsh</string><string>-lc</string>"
       "<string>cd " (esc-html (g/sh-quote repo-dir)) " &amp;&amp; exec bb graph</string></array>\n"
       "<key>RunAtLoad</key><true/>\n"
       "<key>KeepAlive</key><true/>\n"
       "<key>StandardOutPath</key><string>" (esc-html log-file) "</string>\n"
       "<key>StandardErrorPath</key><string>" (esc-html log-file) "</string>\n"
       "</dict></plist>\n"))

(defn install-agent!
  "Keeps `bb graph` running from login, so the desktop app always has a server to talk to."
  [& _]
  (let [plist (str (fs/home) "/Library/LaunchAgents/" agent-label ".plist")
        log-file (str (fs/home) "/Library/Logs/linear-todoist-sync-graph.log")
        domain (str "gui/" (str/trim (:out (p/shell {:out :string} "id" "-u"))))]
    (spit plist (agent-plist (str (fs/cwd)) log-file))
    (p/shell {:continue true :err :string} "launchctl" "bootout" (str domain "/" agent-label))
    (p/shell "launchctl" "bootstrap" domain plist)
    (println "Installed" plist "- logs in" log-file)))
