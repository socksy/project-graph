# project-graph

A local page that shows a Linear project as a graph: milestones, what blocks what, whose tickets are whose, how far along it is, and which Claude Code sessions belong to each ticket. From any ticket you can resume or start a Claude session, run `/simpler-review` or `/grok` on its PR, or open it in Linear, GitHub or Todoist.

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
cp secrets.edn.example secrets.edn   # Linear and Todoist API keys
cp config.edn.example config.edn     # optional
nix run . -- --open
```

`bb app` builds `dist/ProjectGraph.app` on macOS, a [Pake](https://github.com/tw93/Pake) window on the page. Opening it starts the server (unless one is already running) and quitting it stops it.

`nix run .` brings babashka, the `gh` CLI and Graphviz; `nix develop` gives a shell with them. You also need `gh auth login` done once, Ghostty for launching sessions, and Claude Code.

## Keys

Click a ticket for the pie menu, or select it with `hjkl` and press `SPC` for the keyboard ring. `SPC SPC` or `:` lists every command by name, and `?` shows all the shortcuts.
