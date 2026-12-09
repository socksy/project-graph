# project-graph

A local page that shows a Linear project as a graph: milestones, what blocks what, whose tickets are whose, how far along it is, and which Claude Code sessions belong to each ticket. From any ticket you can resume or start a Claude session, run `/simpler-review` or `/grok` on its PR, or open it in Linear, GitHub or Todoist.

## Running it

```sh
cp secrets.edn.example secrets.edn   # Linear and Todoist API keys
cp config.edn.example config.edn     # optional
bb graph --open
```

`bb graph-agent` keeps the server running from login on macOS, for use with a desktop wrapper such as Pake pointed at `http://127.0.0.1:8787`.

Needs [babashka](https://babashka.org), the `gh` CLI (logged in), Ghostty for launching sessions, and Graphviz (found on `PATH`, or built with nix).

## Keys

Click a ticket for the pie menu, or select it with `hjkl` and press `SPC` for the keyboard ring. `SPC SPC` or `:` lists every command by name, and `?` shows all the shortcuts.
