# Design: essential state, derived relations, feeders and observers

Status: proposal. Nothing here is built yet.

The terms come from Moseley and Marks, ["Out of the Tar Pit"](https://curtclifton.net/papers/MoseleyMarks06a.pdf)
(2006), section 9.1.

## Why

Today the server fetches Linear, GitHub, Todoist and Claude's transcripts, caches the result for two
minutes, renders HTML and throws it all away. The page keeps its own state in a dozen variables. So:

- the page only changes when you press Refresh;
- the past is lost, so the progress chart has to rebuild history from GitHub's dates;
- what happened is hard to see: there is no record of key presses, clicks, or what they led to.

## The four parts

**Essential state** is what could not be worked out from anything else: what you did, and what the
app saw in the outside world. It is the only thing stored.

**Derived relations** are everything that can be worked out from essential state, defined in terms of
it and of each other, with pure functions. They are never stored as facts.

**Feeders** turn input into essential state, and do nothing else.

**Observers** watch one derived relation each and act when its value changes: draw part of the
screen, open a browser, start Claude.

Separate from all four are **hints**: which derived relations to cache, which to keep indexed, which
to work out eagerly. Hints change how fast the app is, never what it does.

## Essential state

Essential state is a log of facts. A fact is `[entity attribute value]`, plus when it was recorded and
which feeder recorded it:

```clojure
{:e "ABC-2802" :a :ticket/state :v :in-review :at 1765370000000 :from :linear}
{:e 4711       :a :press/key    :v "a"        :at 1765370001234 :from :keyboard}
```

Facts are only ever added. A newer fact replaces an older one for the same entity and attribute, and
the older one stays in the log as history. An attribute with many values, such as which tickets a
ticket blocks, holds the whole set as its value.

Something that *happens*, such as a key press, is a new entity each time (`4711` above), so pressing
`g` twice is two facts.

What counts as essential:

- **What you did**: key presses, clicks, drags, and the requests they amount to, such as "review
  ABC-2802".
- **What the app saw**: tickets, blockers and milestones from Linear, PR states from GitHub, tasks
  from Todoist, sessions from Claude's transcripts. The paper speaks of input "directly by a user";
  these are input from the outside world, and nothing in the app could derive them.
- **Responses from the world**: Claude started for a request, and here is its session.

Nothing else is stored. In particular, nothing derived is ever written back as a fact.

## Feeders

A feeder turns one kind of input into facts:

- the keyboard and pointer;
- the pollers for Linear, GitHub, Todoist and the transcripts, each recording only what changed since
  its last poll;
- the observers that act on the world, when the world answers (see below).

Turning raw input into what it means is part of feeding. When a drag ends, the pointer feeder records
where the thing was dropped. When a key sequence completes, the keyboard feeder records the request
it amounts to, such as `{:request/kind :review :request/ticket "ABC-2802"}`.

## Derived relations

Each derived relation has a name and a definition in terms of essential state and other derived
relations:

- `ticket-done?`: Linear says done, or the ticket's PR has merged.
- `keys-typed`: the key sequence under way, if any.
- `ring-items`: what the keyboard ring shows, from `keys-typed` and the selected ticket.
- `drag-under-way`: a drag with a start and no end.
- `block-position`: where a drag under way has it, or else where it was last put. This takes over the
  role of the pitch app's override map, as a definition rather than a stored layer, so it cannot be
  left behind or go stale.
- `request-status`: a request with no session yet is under way.

Because each definition names what it is made from, the dependencies between relations are known
from the definitions themselves. Nothing declares them separately.

**The one exception.** Section 7.2.2 of the paper allows keeping derived state when it depends on "a
whole series of user inputs over time, and its own previous values". Its example is a computer
opponent's position in a game. `keys-typed` is this kind: it is most naturally a fold over key
presses, each step depending on the last. It may be kept as running state, and is still never written
to the log.

## Observers

An observer names one derived relation and is called with its new value whenever that value changes.
The paper describes observers as both "live-queries" and "triggers".

- Each part of the screen is an observer: the ring observes `ring-items`; the card for a ticket
  observes `(card "ABC-2802")`. Only the parts whose relation changed are redrawn.
- Starting Claude observes requests that are under way, and when Claude is running, feeds back the
  session as a response.
- Sending essential state to the server is an observer too (see below).

An observer never records what it observed. It may only feed back something new from outside, such
as Claude's response. Because nothing derived is ever written back, there are no loops.

## The page and the server

Both have the same four parts.

- **The server** keeps the essential state that must outlive the page, in an append-only EDN file:
  everything the pollers saw, and every request. It pushes new facts to the page as they arrive.
- **The page** keeps the server's facts plus its own, such as key presses and pointer movements, and
  derives the screen from them.

Which attributes go to the server is declared once, per attribute, in the schema. A fact the server
has not echoed back yet is unconfirmed, which is itself a derived relation.

**Open question:** what to call that per-attribute declaration. Everything in essential state is
essential; the question is only which of it must outlive the page.

## Debugging

- Essential state is the whole truth. Any screen, including a drag halfway through, can be rebuilt by
  replaying the log.
- Derived relations are pure, so each is tested with plain data and no rendering or mocks.
- An error in a definition never corrupts anything: fix the definition and every relation is right
  again, because nothing derived was stored. The paper makes the same point in section 9.2.1.
- A bug report can be a copy of the log.

## Costs

- **Relations must update incrementally.** Working out every relation again from the whole log on
  each pointer move will not keep up. Keeping them up to date as facts arrive is the job of the
  infrastructure, steered by hints.
- **Frequent input needs trimming.** Pointer facts come 60 times a second, and nothing needs old
  ones once the page is done with them.
- **Graph layout.** Graphviz output becomes data (`dot -Tjson`), so the graphs are drawn by observers
  of derived relations, rather than the server sending finished SVG.

## Order of work

1. The server's log, the pollers as feeders, and pushing new facts to the page. The page still
   renders as it does now, but updates by itself.
2. The page's own feeders, derived relations and observers, starting with the keyboard ring and the
   command list, which are already driven by data.
3. Graph layout as data, and the graphs drawn by observers.
4. Your own `commands.cljs` grows into derived relations and observers of your own.
