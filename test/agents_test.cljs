(ns agents-test
  (:require ["node:assert/strict" :as assert]
            ["node:fs" :as fs]
            ["node:os" :as os]
            ["node:path" :as path]
            ["node:zlib" :as zlib]
            ["./components/agents.mjs" :as agents]
            ["./components/claude.mjs" :as claude]
            ["./components/codex.mjs" :as codex]
            ["./components/opencode.mjs" :as opencode]))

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
                  (assert/equal ((:skill-prompt codex/agent) "grok" "https://pr") "$grok https://pr")
                  (assert/equal ((:skill-prompt opencode/agent) "grok" "https://pr") "@grok https://pr"))))
    (js-await (check "a terminal it doesn't know gives no command"
           (fn [] (assert/equal (agents/terminal-argv {:terminal "xterm" :mac? true :shell "/bin/zsh"} "/repo" ["claude"]) nil))))
    (js-await (check "iTerm2 opens a new window running the command line, on macOS only"
           (fn [] (let [argv (agents/terminal-argv {:terminal "iterm2" :mac? true :shell "/bin/zsh"} "/repo" ["claude" "--resume" "s1"])]
                    (assert/equal (first argv) "osascript")
                    (assert/equal (last argv) (.join (vec (map agents/sh-quote inner)) " "))
                    (assert/equal (agents/terminal-argv {:terminal "iterm2" :mac? false :shell "/bin/zsh"} "/repo" ["claude"]) nil)))))
    (js-await (check "a desktop app is opened by its URL with the system's opener, or by its own command from a login shell"
           (fn [] (let [env {:app? true :terminal "kitty" :mac? true :shell "/bin/zsh"}]
                    (assert/deepEqual (agents/launch-argv env ((get-in codex/agent [:app :resume]) "t1"))
                                      ["open" "codex://threads/t1"])
                    (assert/deepEqual (agents/launch-argv (assoc env :mac? false) ((get-in codex/agent [:app :start]) {:dir "/a b"}))
                                      ["xdg-open" "codex://threads/new?path=%2Fa%20b"])
                    (assert/deepEqual (agents/launch-argv env (assoc ((get-in claude/agent [:app :resume]) "s1") :dir "/repo"))
                                      (into (vec (take 5 inner)) ["sh" "-c" "exec script -q /dev/null \"$@\" </dev/null" "sh" "claude" "--desktop" "--resume" "s1"]))))))
    (js-await (check "a session Claude's app refuses because it's open elsewhere is opened again in a terminal, and only then"
           (fn [] (let [p (assoc ((get-in claude/agent [:app :resume]) "s1") :dir "/repo")
                        refused "Command failed: script\nSession s1 is open in another terminal. Run /desktop there instead."]
                    (assert/deepEqual (agents/retry-in-terminal p refused) {:argv ["claude" "--resume" "s1"] :dir "/repo"})
                    (assert/ok (nil? (agents/retry-in-terminal p "Command failed: script\nNo session found")))
                    (assert/ok (nil? (agents/retry-in-terminal p nil)))
                    (assert/ok (nil? (agents/retry-in-terminal ((get-in codex/agent [:app :resume]) "t1") refused)))))))
    (js-await (check "a failure reads as plain text, with what the agent printed and without terminal codes"
           (fn [] (assert/equal (agents/failure-text "Command failed: script\n"
                                                     "^D\b\b\u001b[0m\u001b[31mSession s1 is open in another terminal.\u001b[39m\u001b[?25l\r\n")
                                "Command failed: script\nSession s1 is open in another terminal."))))
    (js-await (check "opencode's, Claude's and Codex's apps are given the prompt, so they need no clipboard"
           (fn [] (let [p ((get-in opencode/agent [:app :start]) {:dir "/repo" :prompt "Work on X-1: fix it"})
                        c ((get-in claude/agent [:app :start]) {:dir "/repo" :prompt "Work on X-1: fix it"})]
                    (assert/equal (:url p) "opencode://new-session?directory=%2Frepo&prompt=Work+on+X-1%3A+fix+it")
                    (assert/equal (:prompted p) true)
                    (assert/equal (:url c) "claude://code/new?folder=%2Frepo&q=Work+on+X-1%3A+fix+it")
                    (assert/equal (:prompted c) true)
                    (assert/deepEqual ((get-in codex/agent [:app :start]) {:dir "/repo" :prompt "Work on X-1: fix it"})
                                      {:url "codex://threads/new?path=%2Frepo&prompt=Work%20on%20X-1%3A%20fix%20it" :prompted true})))))
    (js-await (check "an opencode session is started with an id chosen up front, so the request links to it"
           (fn [] (let [{:keys [session argv]} ((:start opencode/agent) {:prompt "go"})]
                    (assert/ok (.startsWith session "ses_"))
                    (assert/deepEqual argv ["opencode" "--session" session "--prompt" "go"])))))
    (js-await (check "an opencode session row gives its place, times and title, which says what it is about"
           (fn [] (let [facts (opencode/session-facts {:id "ses_1" :title "Fix ABC-7 retries" :directory "/repo"
                                                       :time_created 0 :time_updated 60000})]
                    (assert/equal (fact facts "session/agent") "opencode")
                    (assert/equal (fact facts "session/cwd") "/repo")
                    (assert/deepEqual (fact facts "session/mentions") ["ABC-7"])
                    (assert/equal (fact facts "session/end") "1970-01-01T00:01:00.000Z")))))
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
