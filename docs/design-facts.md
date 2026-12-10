# Design: everything is facts

Status: proposal. Nothing here is built yet.

## Why

Today the server fetches Linear, GitHub, Todoist and Claude's transcripts, caches the result for two
minutes, renders HTML and throws it all away. The page keeps its own state in a dozen variables. So:

- the page only changes when you press Refresh;
- the past is lost, so the progress chart has to rebuild history from GitHub's dates;
- what happened is hard to see: there is no record of key presses, clicks, or what they led to.

This design replaces all of that with one idea, from "Out of the Tar Pit": the only state is a log of
facts. Everything else is derived from it by pure functions, and side effects happen at the edges.

## Facts

A fact is a value: `[entity attribute value]`, plus when it was recorded and where it came from.

```clojure
{:e "ABC-2802" :a :ticket/state :v :in-review     :at 1765370000000 :from :linear}
{:e 4711       :a :press/key    :v "a"            :at 1765370001234 :from :keyboard}
{:e :keyboard  :a :keys/typed   :v ["SPC" "a"]    :at 1765370001234 :from :rules}
```

Facts are only ever added. Nothing is updated or deleted.

Something that *happens*, such as a key press, is a new entity each time (`4711` above). Something
that *is*, such as the keys typed so far, is an attribute of a lasting entity, whose value changes.

**A newer fact replaces an older one for the same entity and attribute.** That is the only rule
about replacement: the current value of `ABC-2802`'s state is the newest `:ticket/state` fact about
`ABC-2802`. Older facts stay in the log, so history is there to query.

An attribute with many values, such as which tickets a ticket blocks, holds the whole set as its
value. The newest set replaces the old one, the same as any other value.

## Four kinds of function

Inputs, rules, views and observers. Rules, views and observers each declare the attributes they
**read**, optionally for one entity (see "What gets re-run").

**Inputs** turn the outside world into facts and do nothing else.

- The keyboard and pointer: `:key/pressed`, `:pointer/at`, `:pointer/down`, `:pointer/up`.
- The pollers: Linear (tickets, blockers, milestones), GitHub (PR states), Todoist (tasks), and
  Claude's transcripts (sessions). Each poll records only what changed since the last one.

**Rules** are pure functions from facts to new facts: when facts like these arrive, add this fact.
They give raw facts meaning.

- A key-sequence rule reads `:key/pressed` facts and records `:keys/typed ["SPC" "a"]` while a
  sequence is unfinished, then a meaningful fact when it completes, such as a review request.
- A drag rule reads pointer facts and records the drag's current position while it is under
  way, then where the thing was dropped when the pointer comes up.

- A ticket whose PR has merged counts as done, even while Linear still says "in review".

Rules may lead to each other, in loops too. A fact that does not change a current value triggers
nothing, so any loop stops once the values settle, as recursive rules do in Datalog. A step limit
per input catches a set of rules that never settles, and reports it instead of hanging the page.

**Views** are pure functions from the current values they read to what is on screen. They are given
those values, not the log.

- The keyboard ring is a view of an unfinished key sequence. It is not state: when the sequence
  finishes or is cancelled, the query stops matching and the ring is gone.
- A dragged thing's position is "where the drag under way has it, or else where it was last put".
  This takes over the role of the override map in the pitch app, as a query rather than a stored
  layer, so it can never be left behind or go stale.

**Observers** watch for facts and act on the world, and record what they saw as new facts.

- A review request leads to Ghostty opening with `/simpler-review`, recorded as a launch fact.
- Opening a link leads to the browser opening.
- Sending durable facts to the server is one more observer (see below).

## What gets re-run

Every rule, view and observer says what it reads:

```clojure
{:view :ring        :reads [[:keyboard :keys/typed]]}
{:view :ticket-card :reads [[ticket :ticket/*] [ticket :pr/*]]}   ; one per ticket on screen
{:rule :done-by-pr  :reads [[:any :pr/state]]}
```

The runtime keeps an index from attribute (and entity) to whoever reads it. A new fact that changes
a current value re-runs only what its entity and attribute match: one card when one PR merges, the
ring when a key is pressed. Views may read other views' results, so derived values are shared rather
than worked out twice.

## Requests have a lifecycle, made of facts

Something you ask for is an entity of its own, and its progress is facts about it:

```clojure
{:e #uuid "…" :a :request/kind    :v :review}
{:e #uuid "…" :a :request/ticket  :v "ABC-2802"}
{:e #uuid "…" :a :request/session :v #uuid "…"}   ; added by the server once Claude is running
```

"Under way" and "done" are derived: a request with no session yet is under way. A gesture works the
same way: it is under way while it has a start and no end.

## Durability

Some attributes only matter on this page, such as where the pointer is. Others have to outlive it,
such as a review request. This is declared once, **per attribute**, in a schema:

```clojure
{:pointer/at      {}
 :keys/typed      {}
 :request/kind    {:durable true}
 :request/ticket  {:durable true}}
```

Facts with a durable attribute are sent to the server, which appends them to its log, a plain EDN
file. A durable fact the server has not echoed back yet is unconfirmed. That is derived by comparing
the page's log with the server's, so there is no "pending" store.

Facts that come from the server's pollers are durable by being in its log.

**Open question:** the word. "durable" is close, but a single true/false may be too coarse. Two
attributes might want different lifetimes: gone on reload, kept on this machine, kept on the server.
Settle this before building.

## The page and the server

Both run the same model: a log, rules, views, observers.

- The server's log holds durable facts: everything the pollers saw, and every request you made.
  It pushes new facts to the page as they arrive.
- The page's log holds the server's facts plus its own local ones. Its views draw the screen.

## Debugging

- The log is the whole truth. Any screen, including a drag halfway through, can be rebuilt by
  replaying it.
- Every function except inputs and observers is pure, so it is tested with plain data and no
  rendering or mocks.
- A bug report can be a copy of the log.

## Costs

- **The read index has to be right.** A view that reads something it did not declare will not
  update when that changes. Checking reads against what a view actually touches, in development,
  would catch this.
- **High-rate facts need trimming.** Pointer facts come 60 times a second. Only the newest one per
  entity and attribute matters to any view, so the page can drop older ones that are not durable.
- **Graph layout.** Graphviz output becomes data (`dot -Tjson`) so the page draws graphs from facts,
  rather than the server sending finished SVG.

## Order of work

1. The server's log, the pollers recording facts, and pushing new facts to the page. The page still
   renders as it does now, but updates by itself.
2. The page's own log, rules and views, starting with the keyboard ring and the command list,
   which are already driven by data.
3. Graph layout as data, and the graphs drawn as views.
4. Your own `commands.cljs` grows into rules, views and observers of your own.
