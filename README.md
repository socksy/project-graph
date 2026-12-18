I vibe coded this app to keep up with the flood of vibe coded tickets that comes with working heavily with LLMs. An LLM wrote this README too, so all of it is LLM slop.

# project-graph

Agents write code fast, and they write tickets just as fast. A plan turns into an epic, the epic turns into ten child tickets, and each ticket gets a branch, a PR and a few agent sessions that you half remember. Linear shows all of it as one long list. The list does not tell you what to work on next, what is blocked, or which terminal had the session about that ticket.

project-graph runs on your own machine and draws the project as a graph. It reads the tickets from Linear, the PRs from GitHub and the transcripts of your Claude Code, Codex and opencode sessions, and puts them in one place:

- It picks the ticket to work on next, and shows what blocks the rest.
- Each card shows its PR, failing CI and the sessions about it.
- One key resumes the session about a ticket. Another starts a new one on the ticket's branch, with the ticket as the prompt.
- One key asks a session to review or explain the PR, with the [`simpler-review`](https://github.com/socksy/agent-skills) and [`grok`](https://github.com/socksy/agent-skills) skills.
- It works out when the project will be done at the pace so far, and which milestones are late.

![Your tickets and the progress of the project](docs/overview.png)

The screenshots show a made-up project.

Each milestone is a graph of what blocks what:

![The graph of one milestone](docs/graph.png)

Tickets that share a parent fold into one frame:

![Tickets that share a parent, in one frame](docs/family.png)

Click a ticket for a pie menu, or press `SPC` for a ring of keys laid out like your keyboard. `SPC SPC` or `⌘⇧P` lists every command, and `?` shows every key.

![The pie menu](docs/pie.png)
![The ring for agent sessions](docs/ring.png)

## Running it

```sh
nix run . -- --open
```

The page offers a short tour, and asks for a Linear API key in the settings (`SPC s`). For GitHub, run `gh auth login` once or paste a token into the settings. To launch sessions, you need Claude Code, Codex or opencode, and Ghostty, kitty, iTerm2 or the agents' desktop apps.

![Settings](docs/settings.png)

Keys can also come from `$linear_api_key`, `$todoist_api_key` or `secrets.edn` (see `secrets.edn.example`), and defaults for any setting from `mine/config.cljs` (see `examples/config.cljs`).

The Todoist integration links each ticket to its Todoist task and opens your inbox with `g i`. It only finds tasks made by [linear-todoist-sync](https://github.com/socksy/linear-todoist-sync), which writes a `Linear ID:` line into each task's description. Todoist stays off until you give it an API key.

## The desktop app

`bb app` builds a [Tauri](https://tauri.app) app that carries its own server and Node, so it runs without nix or this checkout. With nix, `nix run git+ssh://git@github.com/socksy/project-graph#app` builds and opens it. Pushing a `v*` tag builds it for Apple Silicon Macs and as a Linux AppImage on a GitHub release.

The app is not signed, so macOS asks you to allow it in System Settings → Privacy & Security the first time.

## Developing

`bb dev`, inside `nix develop`, serves your checkout and rebuilds and restarts the server whenever a `.cljs` file changes. The desktop app uses the running server if there is one. `bb test` runs the tests. The data model is in the [design notes](docs/design-facts.md).

Your own components go in `mine/`, which git ignores, and are listed in `mine/config.cljs`. A command with the same name as a built-in one replaces it:

```clojure
;; mine/review-files.cljs: GitHub opens on the PR's changed files
(ns review-files)
(def component
  {:name "review-files"
   :commands {"open-in-github" {:when (fn [t] (:pr t))
                                :run (fn [t] [[:open (str (get-in t [:pr :url]) "/files")]])}}})
```
