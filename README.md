# project-graph

A small platform for local, live views of your work, and a set of components built on it that show a project as a graph: milestones, what blocks what, whose tickets are whose, how far along it is, and which Claude Code, Codex or opencode sessions belong to each ticket. From any ticket you can resume or start a session, have one review or explain its PR with the [`simpler-review`](https://github.com/socksy/agent-skills) and [`grok`](https://github.com/socksy/agent-skills) skills, or open it in Linear, GitHub or Todoist.

![Progress, milestones and your tickets](docs/overview.png)

![A milestone's dependency graph](docs/graph.png)

Click a ticket for the pie menu, or press `SPC` for the keyboard ring, where each letter sits where its key is on the keyboard:

![Click pie](docs/pie.png)
![Keyboard ring](docs/ring.png)

`SPC SPC`, `:` or `⌘⇧P` (`F1`, as in VS Code) lists every command by name:

![Command list](docs/commands.png)

![Dark mode](docs/dark.png)

## Running it

```sh
nix run . -- --open
```

Then take the short tour the page offers, or press `SPC s` (or click Settings) and paste a Linear API key. `SPC SPC tutorial` runs the tour again. Everything else is there too: which agent new sessions use, whether they open in Ghostty, kitty, iTerm2 or each agent's desktop app, where your repos are, and the Todoist key if you use it (Todoist stays off until it has one). Settings are kept with the app's other state in `~/.local/state/project-graph/`; API keys go in a file of their own there that only you can read, and are never sent to the page.

`nix run .` brings node, Squint and the `gh` CLI; `nix develop` gives a shell with them and the Rust tools for the app. For GitHub, either run `gh auth login` once or paste a token into the settings. You also need Ghostty, kitty or iTerm2 for launching sessions (or the agents' desktop apps), and Claude Code, Codex or opencode. Sessions from each show up when it has any (`~/.claude/projects`, `$CODEX_HOME/sessions`, opencode's database); each can be turned off in the settings. A desktop app that can't be handed a prompt, as Claude's and Codex's can't yet, gets it on your clipboard to paste.

The settings also show which of the skills each agent has, and an Install button that runs [`npx skills add socksy/agent-skills`](https://github.com/socksy/agent-skills) in a terminal for every agent you use, so you can answer its questions there. They bring the design notes new sessions are asked to read, too. Point "Install skills from" and the skill names at other skills if you'd rather.

You can also keep keys in `secrets.edn` (see `secrets.edn.example`) or `$linear_api_key` and `$todoist_api_key`, and defaults for any setting in `mine/config.cljs` (see `examples/config.cljs`). A setting made in the app wins over the file.

`bb dev` (inside `nix develop`) serves from your checkout, and rebuilds and restarts the server whenever a `.cljs` file under `platform/`, `components/` or `mine/` changes. Open pages reload by themselves. The desktop app uses a server that's already running, so start `bb dev` first and the app shows the live one.

`bb app` builds the desktop app with [Tauri](https://tauri.app) (`src-tauri/`). It carries the compiled server and Node to run it, so it needs neither nix nor this checkout: you can send it to someone. Opening it starts that server, unless one is already running (such as `bb dev`), and quitting it stops it. Links open in your browser. On macOS the app lands in `src-tauri/target/release/bundle/macos/`, with `ProjectGraph.zip` beside it to send.

With nix, `nix run git+ssh://git@github.com/socksy/project-graph#app` builds and opens the app, and `nix profile install …#app` keeps it (on macOS in `~/Applications/Nix Apps` or wherever your setup links nix's apps). Built on the machine that runs it, it opens straight away. `nix run git+ssh://git@github.com/socksy/project-graph -- --open` runs the server alone and opens it in your browser.

The app isn't signed with an Apple Developer ID, so macOS stops it the first time it's opened after a download: open it, dismiss the warning, then choose Open Anyway in System Settings → Privacy & Security. A zip fetched with `curl` isn't marked as downloaded, so it opens straight away.

## How it works

Everything is facts, `[entity attribute value]`, in one log ([design notes](docs/design-facts.md)). The server keeps the facts that outlive a page in `~/.local/state/project-graph/facts.jsonl` and sends new ones to every page as they arrive, so the page updates by itself. Each page keeps its own copy and works out what to show from it with a small [Datalog](platform/datalog.cljs): views redraw only when the rules they watch change.

The platform (`platform/`) knows nothing about projects. Everything else is a component (`components/`), a map of what it adds:

- `:schema`, its attributes and who sees them: `:session` facts stay in the page that made them, `:user` facts are kept by the server;
- `:rules`, Datalog relations, and `:fns` they call;
- `:server` sources (polled for facts) and observers (acting when a rule gains a tuple);
- `:page` sources, observers and views (hiccup, redrawn when the rules they watch change);
- `:commands`, each with `:when` it applies to a ticket, an optional `:why` that says why not, and a `:run` that returns effects such as `[:open url]`;
- `:settings`, what the settings screen lets you change, and `:enabled-by`, the toggle among them that turns the component off;
- `:css`.

| component | what it does |
|---|---|
| `tickets` | the shape of project and ticket data, whichever tracker it comes from, and the project picker |
| `linear` | Linear as a source of tickets |
| `github` | PR state for linked PRs, and PRs waiting on your review |
| `agents` | which sessions are about which tickets, and starting or resuming them in a terminal or a desktop app |
| `claude`, `codex`, `opencode` | each agent's sessions, read from its transcripts, and how to run it |
| `todoist` | the Todoist task for each ticket, and your inbox |
| `settings` | the settings screen, drawn from every component's `:settings` |
| `progress` | the burn-up chart and milestone meters |
| `board` | your tickets, and each milestone's tickets as lanes and graphs ([layout](components/layout.cljs)) |
| `menus` | the click pie, keyboard rings, command list, search, hjkl and the description card |
| `theme`, `sources` | colours with light and dark, and source errors |

A tracker such as Jira would be one more source writing the same `ticket/*` attributes, and another agent one more component writing `session/*` with an `:agent` map of how to start and resume it.

## Your own components

Components in `mine/` (beside `secrets.edn`, kept out of git) are compiled with the rest. List them in `mine/config.cljs`:

```clojure
;; mine/review-files.cljs: GitHub opens on the PR's changed files
(ns review-files)
(def component
  {:name "review-files"
   :commands {"open-in-github" {:when (fn [t] (:pr t))
                                :run (fn [t] [[:open (str (get-in t [:pr :url]) "/files")]])}}})
```

Commands with the same name replace the built-in ones, so this changes the GitHub slice and `SPC o g`.
