# project-graph

A small platform for local, live views of your work, and a set of components built on it that show a project as a graph: milestones, what blocks what, whose tickets are whose, how far along it is, and which Claude Code sessions belong to each ticket. From any ticket you can resume or start a Claude session, run `/simpler-review` or `/grok` on its PR, or open it in Linear, GitHub or Todoist.

![Progress, milestones and your tickets](docs/overview.png)

![A milestone's dependency graph](docs/graph.png)

Click a ticket for the pie menu, or press `SPC` for the keyboard ring, where each letter sits where its key is on the keyboard:

![Click pie](docs/pie.png)
![Keyboard ring](docs/ring.png)

`SPC SPC` or `:` lists every command by name:

![Command list](docs/commands.png)

![Dark mode](docs/dark.png)

## Running it

```sh
cp secrets.edn.example secrets.edn            # Linear and Todoist API keys
mkdir -p mine && cp examples/config.cljs mine/  # optional
nix run . -- --open
```

`nix run .` brings node, Squint and the `gh` CLI; `nix develop` gives a shell with them and the Rust tools for the app. You also need `gh auth login` done once, Ghostty for launching sessions, and Claude Code.

`bb dev` (inside `nix develop`) serves from your checkout, and rebuilds and restarts the server whenever a `.cljs` file under `platform/`, `components/` or `mine/` changes. Open pages reload by themselves. The desktop app uses a server that's already running, so start `bb dev` first and the app shows the live one.

`bb app` builds the desktop app with [Tauri](https://tauri.app) (`src-tauri/`). Opening it starts the server, unless one is already running, and quitting it stops it. Links open in your browser. On macOS the app lands in `src-tauri/target/release/bundle/macos/`.

## How it works

Everything is facts, `[entity attribute value]`, in one log ([design notes](docs/design-facts.md)). The server keeps the facts that outlive a page in `~/.local/state/project-graph/facts.jsonl` and sends new ones to every page as they arrive, so the page updates by itself. Each page keeps its own copy and works out what to show from it with a small [Datalog](platform/datalog.cljs): views redraw only when the rules they watch change.

The platform (`platform/`) knows nothing about projects. Everything else is a component (`components/`), a map of what it adds:

- `:schema`, its attributes and who sees them: `:session` facts stay in the page that made them, `:user` facts are kept by the server;
- `:rules`, Datalog relations, and `:fns` they call;
- `:server` sources (polled for facts) and observers (acting when a rule gains a tuple);
- `:page` sources, observers and views (hiccup, redrawn when the rules they watch change);
- `:commands`, each with `:when` it applies to a ticket, an optional `:why` that says why not, and a `:run` that returns effects such as `[:open url]`;
- `:css`.

| component | what it does |
|---|---|
| `tickets` | the shape of project and ticket data, whichever tracker it comes from, and the project picker |
| `linear` | Linear as a source of tickets |
| `github` | PR state for linked PRs, and PRs waiting on your review |
| `claude` | Claude Code sessions and which tickets they're about; starts sessions in Ghostty |
| `todoist` | the Todoist task for each ticket, and your inbox |
| `progress` | the burn-up chart and milestone meters |
| `board` | your tickets, and each milestone's tickets as lanes and graphs ([layout](components/layout.cljs)) |
| `menus` | the click pie, keyboard rings, command list, search, hjkl and the description card |
| `theme`, `sources` | colours with light and dark, and source errors |

A tracker such as Jira would be one more source writing the same `ticket/*` attributes.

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
