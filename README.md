I vibe coded this app to keep up with the flood of vibe coded tickets that comes with working heavily with LLMs. An LLM wrote this README too, so all of it is LLM slop.

# project-graph

Agents write code fast, and they write tickets just as fast. A plan turns into an epic, the epic turns into ten child tickets, and each ticket gets a branch, a PR and a few agent sessions that you half remember. Linear shows all of it as one long list. The list does not tell you what to work on next, what is blocked, or which terminal had the session about that ticket.

project-graph runs on your own machine and draws the project as a graph. It reads the tickets from Linear, the PRs from GitHub and the transcripts of your Claude Code, Codex and opencode sessions, and puts them in one place:

- It picks the ticket to work on next, and shows what blocks the rest.
- Each card shows its PR, failing CI and the sessions about it.
- One key resumes the session about a ticket. Another starts a new one on the ticket's branch, with the ticket as the prompt.
- One key asks a session to review or explain the PR, with the [`simpler-review`](https://github.com/socksy/agent-skills) and [`grok`](https://github.com/socksy/agent-skills) skills.
- It works out when the project will be done at the pace so far, and which milestones are late.

The page updates by itself when anything changes.

![Your tickets and the progress of the project](docs/overview.png)

The screenshots show a made-up project.

## A closer look

The top of the page is about you. "Mine" groups your tickets: the ones you can work on now, the ones that are blocked, the ones in review and the PRs that wait for your review. The card with the solid color is the ticket to work on next. Below it, the progress chart counts the tickets that are done, in review, in a draft PR or without a PR. Each milestone has a bar of its own.

Each milestone has a graph. An arrow goes from a ticket to the ticket that it blocks. A dashed arrow joins a ticket in a different milestone. A faded card is done.

![The graph of one milestone](docs/graph.png)

Tickets that are not in a graph go in lanes by their state. Tickets that share a parent go into one frame, with the parent at the top. The strip below the parent shows how many of the children are done, and it shows or hides them. In each title, bold marks the words that make the ticket different from the others.

![Tickets that share a parent, in one frame](docs/family.png)

## Menus and keys

If you click a ticket, a pie menu opens. Each slice has one letter in color, and that letter is the key for the slice.

![The pie menu](docs/pie.png)

If you press `SPC`, a keyboard ring opens on the selected ticket. Each letter sits in the ring where its key is on the keyboard. `SPC a` opens the ring for agent sessions, shown here.

![The ring for agent sessions](docs/ring.png)

`SPC SPC`, `:`, `⌘⇧P` or `F1` opens the list of all commands, with the keys for each one. `h`, `j`, `k` and `l` move between tickets, `/` searches and `?` shows every key.

![The list of commands](docs/commands.png)

## Running it

```sh
nix run . -- --open
```

The page offers a short tour. To take the tour later, press `SPC SPC` and choose `tutorial`. To add a Linear API key, press `SPC s` or click Settings.

![Settings](docs/settings.png)

The settings also choose which agent new sessions use. Sessions open in Ghostty, kitty or iTerm2, or in each agent's desktop app. The settings also say where your repos are and hold the Todoist key. Todoist stays off until it has a key. The app keeps its settings in `~/.local/state/project-graph/`, with its other state. It keeps API keys in a separate file there, which only you can read. It never sends API keys to the page.

`nix run .` brings node, Squint and the `gh` CLI. `nix develop` gives you a shell with these tools and the Rust tools for the desktop app. For GitHub, run `gh auth login` once, or paste a token into the settings.

To launch sessions, you need Ghostty, kitty, iTerm2 or the agents' desktop apps. You also need Claude Code, Codex or opencode. The sessions of each agent show up when it has some: in `~/.claude/projects`, in `$CODEX_HOME/sessions` or in the database of opencode. You can turn off each agent in the settings. Some desktop apps cannot take a prompt from outside. For those, the app puts the prompt on your clipboard, and you paste it.

The settings show which skills each agent has. The Install button runs [`npx skills add socksy/agent-skills`](https://github.com/socksy/agent-skills) in a terminal for each agent that you use, so you can answer its questions there. The skills also bring the design notes that new sessions read. To use different skills, change "Install skills from" and the skill names.

You can also keep keys in `secrets.edn` (see `secrets.edn.example`), or in `$linear_api_key` and `$todoist_api_key`. You can give a default for any setting in `mine/config.cljs` (see `examples/config.cljs`). A setting that you make in the app wins over the file.

## Developing

Run `bb dev` inside `nix develop`. It serves the page from your checkout. When a `.cljs` file under `platform/`, `components/` or `mine/` changes, it rebuilds and restarts the server, and open pages reload. The desktop app uses a server that is already running. If you start `bb dev` first, the app shows your live checkout.

## The desktop app

`bb app` builds the desktop app with [Tauri](https://tauri.app) (`src-tauri/`). The app carries the compiled server and the Node that runs it, so it does not need nix or this checkout. You can send it to someone. When you open the app, it starts the server, unless a server is already running (for example, `bb dev`). When you quit the app, it stops the server. Links open in your browser. On macOS, the app is in `src-tauri/target/release/bundle/macos/`, with `ProjectGraph.zip` next to it to send.

When you push a tag that starts with `v`, GitHub Actions builds the app for Macs with Apple Silicon and as a Linux AppImage, and attaches both to a GitHub release.

With nix, `nix run git+ssh://git@github.com/socksy/project-graph#app` builds the app and opens it. `nix profile install …#app` keeps the app. On macOS, it goes in `~/Applications/Nix Apps`, or wherever your setup links the apps of nix. An app that you build on the same machine opens at once. `nix run git+ssh://git@github.com/socksy/project-graph -- --open` runs only the server and opens it in your browser.

The app does not have an Apple Developer ID signature. Thus macOS stops it the first time you open it after a download. To open it:

1. Open the app and close the warning.
2. Go to System Settings → Privacy & Security.
3. Click Open Anyway.

A zip that you get with `curl` does not have the download mark, so it opens at once.

## How it works

All data is facts, `[entity attribute value]`, in one log ([design notes](docs/design-facts.md)). The server keeps the facts that outlive a page in `~/.local/state/project-graph/facts.jsonl`. It sends new facts to every page when they arrive, so the page updates by itself. Each page keeps its own copy of the facts. A small [Datalog](platform/datalog.cljs) (a query language of rules over facts) works out what to show. A view redraws only when the rules that it watches change.

The platform (`platform/`) knows nothing about projects. Everything else is a component (`components/`). A component is a map of what it adds:

- `:schema`: its attributes and who sees them. `:session` facts stay in the page that made them. The server keeps `:user` facts.
- `:rules`: Datalog relations, and `:fns` that they call.
- `:server`: sources, which the server polls for facts, and observers, which act when a rule gets a new tuple.
- `:page`: sources, observers and views. A view is hiccup that redraws when the rules it watches change.
- `:commands`: each command has `:when` it applies to a ticket, an optional `:why` that says why not, and a `:run` that returns effects such as `[:open url]`.
- `:settings`: what the settings screen lets you change. `:enabled-by` names the toggle among them that turns the component off.
- `:css`.

| component | what it does |
|---|---|
| `tickets` | the shape of project and ticket data from any tracker, and the project picker |
| `linear` | Linear as a source of tickets |
| `github` | the state of linked PRs, and the PRs that wait for your review |
| `agents` | which sessions are about which tickets, and how to start or resume them in a terminal or a desktop app |
| `claude`, `codex`, `opencode` | the sessions of each agent, read from its transcripts, and how to run it |
| `todoist` | the Todoist task for each ticket, and your inbox |
| `settings` | the settings screen, drawn from the `:settings` of every component |
| `progress` | the progress chart and the bars for each milestone |
| `board` | your tickets, and the tickets of each milestone as lanes, frames and graphs ([layout](components/layout.cljs)) |
| `menus` | the pie menu, the keyboard rings, the list of commands, search, hjkl and the description card |
| `folds` | sections that fold, and that stay open or shut when a view redraws |
| `zoom` | zoom with a pinch or with `⌘`/`Ctrl` and `=`, `-` or `0` |
| `tutorial` | the short tour |
| `theme`, `sources` | light and dark colors, and errors from sources |

To add a tracker such as Jira, you write one more source that writes the same `ticket/*` attributes. To add an agent, you write one more component that writes `session/*`, with an `:agent` map that says how to start and resume it.

## Your own components

Put your own components in `mine/`, next to `secrets.edn`. Git ignores this folder. The build compiles them with the rest. List them in `mine/config.cljs`:

```clojure
;; mine/review-files.cljs: GitHub opens on the PR's changed files
(ns review-files)
(def component
  {:name "review-files"
   :commands {"open-in-github" {:when (fn [t] (:pr t))
                                :run (fn [t] [[:open (str (get-in t [:pr :url]) "/files")]])}}})
```

A command with the same name as a built-in command replaces it. This example changes the GitHub slice and `SPC o g`.
