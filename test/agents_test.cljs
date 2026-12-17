(ns agents-test
  (:require ["node:assert/strict" :as assert]
            ["node:fs" :as fs]
            ["node:os" :as os]
            ["node:path" :as path]
            ["node:zlib" :as zlib]
            ["./components/agents.mjs" :as agents]
            ["./components/claude.mjs" :as claude]
            ["./components/codex.mjs" :as codex]))

(def failures (atom 0))

(defn ^:async check [name f]
  (try (js-await (f)) (println "ok  " name)
       (catch :default e (swap! failures inc) (println "FAIL" name "-" (.-message e)))))

(defn- fact [facts a] (:v (first (filter #(= a (:a %)) facts))))

(def inner ["/bin/zsh" "-lic" "cd \"$1\" || exit 1; shift; exec \"$@\"" "sh" "/repo" "claude" "--resume" "s1"])

(def rollout
  [{:timestamp "2026-12-16T10:00:00Z" :type "session_meta"
    :payload {:id "c1" :timestamp "2026-12-16T09:59:59Z" :cwd "/repo" :git {:branch "ben/abc-12-fix" :commit_hash "abc"}}}
   {:timestamp "2026-12-16T10:00:01Z" :type "event_msg" :payload {:type "user_message" :message "Work on ABC-12: fix it\nmore"}}
   {:timestamp "2026-12-16T10:05:00Z" :type "event_msg" :payload {:type "token_count"}}])

(defn- jsonl [rows] (str (.join (vec (map js/JSON.stringify rows)) "\n") "\n"))

(defn ^:async main []
    (js-await (check "kitty opens a detached window in the directory, through open on macOS"
           (fn []
             (assert/deepEqual (agents/terminal-argv {:terminal "kitty" :mac? true :shell "/bin/zsh"} "/repo" ["claude" "--resume" "s1"])
                               (into ["open" "-na" "kitty" "--args" "--single-instance" "--directory=/repo"] inner))
             (assert/deepEqual (agents/terminal-argv {:terminal "kitty" :mac? false :shell "/bin/zsh"} "/repo" ["claude" "--resume" "s1"])
                               (into ["kitty" "--single-instance" "--detach" "--directory=/repo"] inner)))))
    (js-await (check "each agent finds skills where it keeps them, and the philosophy file one ships with"
           (fn []
             (let [present #{"/h/.claude/skills/grok/SKILL.md" "/h/.claude/skills/grok/PHILOSOPHY_SYNTHESIS.md"
                             "/h/.agents/skills/simpler-review/SKILL.md"}
                   status (agents/skills-status [claude/agent codex/agent] ["simpler-review" "grok"] "/h" #(contains? present %))]
               (assert/deepEqual (:agents status) {"claude" {"simpler-review" false "grok" true}
                                                   "codex" {"simpler-review" true "grok" false}})
               (assert/equal (:philosophy status) "/h/.claude/skills/grok/PHILOSOPHY_SYNTHESIS.md")))))
    (js-await (check "skills are all there only when no agent is missing one"
           (fn [] (assert/equal (agents/all-skills-installed? {:agents {"codex" {"grok" false} "claude" {"grok" true}}}) false)
                  (assert/equal (agents/all-skills-installed? {:agents {"codex" {"grok" true}}}) true))))
    (js-await (check "missing skills are installed for every agent at once, for you rather than a project"
           (fn [] (assert/deepEqual (agents/install-skills-argv "socksy/agent-skills" [claude/agent codex/agent] ["simpler" "grok"])
                                    ["npx" "skills" "add" "socksy/agent-skills" "-g" "-a" "claude-code" "-a" "codex"
                                     "--skill" "simpler" "--skill" "grok"]))))
    (js-await (check "Claude runs a skill as /name, Codex as $name"
           (fn [] (assert/equal ((:skill-prompt claude/agent) "grok" "https://pr") "/grok https://pr")
                  (assert/equal ((:skill-prompt codex/agent) "grok" "https://pr") "$grok https://pr"))))
    (js-await (check "a terminal it doesn't know gives no command"
           (fn [] (assert/equal (agents/terminal-argv {:terminal "xterm" :mac? true :shell "/bin/zsh"} "/repo" ["claude"]) nil))))
    (js-await (check "a plan that opens its own window runs without a terminal, from a login shell in its directory"
           (fn [] (assert/deepEqual (agents/launch-argv {:terminal "kitty" :mac? true :shell "/bin/zsh"}
                                                        {:own-window true :dir "/repo" :argv ["claude" "--resume" "s1"]})
                                    inner))))
    (js-await (check "Claude resumes in the desktop app only when that setting is on"
           (fn []
             (assert/deepEqual ((:resume claude/agent) "s1" (fn [_] false)) {:argv ["claude" "--resume" "s1"]})
             (assert/deepEqual ((:resume claude/agent) "s1" (fn [k] (= k "claude-desktop")))
                               {:argv ["claude" "--desktop" "--resume" "s1"] :own-window true}))))
    (js-await (check "Codex is told its context as a TOML string, then the prompt"
           (fn [] (assert/deepEqual (:argv ((:start codex/agent) {:context "About \"X-1\"\nline" :prompt "go"}))
                                    ["codex" "-c" "developer_instructions=\"About \\\"X-1\\\"\\nline\"" "go"]))))
    (js-await (check "a Codex session file gives its branch, place, times, and a title from what was typed"
           (fn []
             (let [facts (codex/scan (.split (jsonl rollout) "\n") {})]
               (assert/equal (fact facts "session/agent") "codex")
               (assert/equal (fact facts "session/branch") "ben/abc-12-fix")
               (assert/deepEqual (fact facts "session/branch-keys") ["ABC-12"])
               (assert/deepEqual (fact facts "session/mentions") ["ABC-12"])
               (assert/equal (fact facts "session/cwd") "/repo")
               (assert/equal (fact facts "session/start") "2026-12-16T09:59:59Z")
               (assert/equal (fact facts "session/end") "2026-12-16T10:05:00Z")
               (assert/equal (fact facts "session/title") "Work on ABC-12: fix it")))))
    (js-await (check "a renamed Codex session uses its latest name"
           (fn []
             (let [names (codex/session-names [(js/JSON.stringify {:id "c1" :thread_name "old" :updated_at "1"})
                                               (js/JSON.stringify {:id "c1" :thread_name "fixing tempo" :updated_at "2"})
                                               "not json"])]
               (assert/equal (fact (codex/scan (.split (jsonl rollout) "\n") names) "session/title") "fixing tempo")))))
    (js-await (check "Codex sessions are read from CODEX_HOME, compressed or not"
           ^:async (fn []
             (let [home (.mkdtempSync fs (.join path (.tmpdir os) "codex-test-"))
                   day (.join path home "sessions" "2026" "12" "16")
                   other (assoc-in rollout [0 :payload :id] "c2")]
               (.mkdirSync fs day #js {:recursive true})
               (.writeFileSync fs (.join path day "rollout-2026-12-16T10-00-00-c1.jsonl") (jsonl rollout))
               (.writeFileSync fs (.join path day "rollout-2026-12-16T11-00-00-c2.jsonl.zst") (.zstdCompressSync zlib (jsonl other)))
               (.writeFileSync fs (.join path day "notes.txt") "not a session")
               (set! (.-CODEX_HOME js/process.env) home)
               (let [poll (:poll (first (get-in codex/component [:server :sources])))
                     ids (set (map :e (:facts (js-await (poll {:setting (fn [k] (get {"session-days" 60} k))})))))]
                 (assert/deepEqual (vec (sort ids)) ["c1" "c2"])))))))

(.then (main) (fn [] (when (pos? @failures) (js/process.exit 1))))
