# Design: essential state, derived relations, sources and observers

Status: proposal. Nothing here is built yet.

The terms come from Moseley and Marks, ["Out of the Tar Pit"](https://curtclifton.net/papers/MoseleyMarks06a.pdf)
(2006), section 9.1. The access model comes from Google's Zanzibar, as SpiceDB implements it.

## Why

Today the server fetches Linear, GitHub, Todoist and Claude's transcripts, caches the result for two
minutes, renders HTML and throws it all away. The page keeps its own state in a dozen variables. So:

- the page only changes when you press Refresh;
- the past is lost, so the progress chart has to rebuild history from GitHub's dates;
- what happened is hard to see: there is no record of key presses, clicks, or what they led to.

## The four parts

**Essential state** is what could not be worked out from anything else: what you did, and what the
app saw in the outside world. It is the only thing stored.

**Derived relations** are everything that can be worked out from essential state. They are
declarations, not functions, and are never stored as facts.

**Sources** (the paper calls them feeders) turn input into essential state, and do nothing else.

**Observers** watch one derived relation each and act when its value changes: draw part of the
screen, open a browser, start Claude.

Separate from all four are **hints**: which derived relations to cache, which to keep indexed, which
to work out eagerly. Hints change how fast the app is, never what it does.

## Essential state

Essential state is a log of facts. A fact is `[entity attribute value]`, plus when it was recorded and
which source recorded it:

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
- **Who may see what**: access is stated as facts too (see "Audience").

Nothing else is stored. In particular, nothing derived is ever written back as a fact.

## Sources

A source turns one kind of input into facts:

- the keyboard and pointer;
- the pollers for Linear, GitHub, Todoist and the transcripts, each recording only what changed since
  its last poll;
- the observers that act on the world, when the world answers.

Turning raw input into what it means is part of a source's job. When a drag ends, the pointer source records
where the thing was dropped. When a key sequence completes, the keyboard source records the request
it amounts to, such as `{:request/kind :review :request/ticket "ABC-2802"}`.

Each source writes as a subject (the keyboard as the page's session, a poller as the server), and the
place a fact is stored checks that its writer may write it.

## Derived relations are declarations

A derived relation is declared in terms of essential state and other derived relations, as data the
system can read. It is not a function. Pure functions are allowed only inside a declaration, to work
out values.

Most derived relations are Datalog rules:

```clojure
[(ticket-done ?t) [?t :ticket/state :done]]
[(ticket-done ?t) [?t :ticket/pr ?p] [?p :pr/state :merged]]
```

Others in the app today:

- `keys-typed`: the key sequence under way, if any.
- `ring-items`: what the keyboard ring shows, from `keys-typed` and the selected ticket.
- `drag-under-way`: a drag with a start and no end.
- `block-position`: where a drag under way has it, or else where it was last put. This takes over the
  role of the pitch app's override map, as a declaration rather than a stored layer, so it cannot be
  left behind or go stale.
- `request-under-way`: a request with no session yet.

Because declarations are data, the system works out for itself which relations a new fact can
affect, and compiles each declaration once into an update that only touches what changed (see
"Fast and slow paths").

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
- Starting Claude observes `request-under-way`, and when Claude is running, reports back the session
  as a response.
- Sending facts between places is an observer too (see below).

An observer never records what it observed. It may only report back something new from outside, such
as Claude's response. Because nothing derived is ever written back, there are no loops.

## Audience

Two things decide where a fact can be stored: how long it must last, and who may see it. Both come
from one property, its **audience**.

### Access is facts

Access is stated the way Zanzibar does it: as tuples of object, relation and subject, which are
facts like any other:

```clojure
[note:42      :author  user:ben]
[ticket:ABC-1 :team    team:eng]
[user:ben     :member  team:eng]
```

Permissions are declared with SpiceDB's small algebra of sets: union `+`, intersection `&`,
exclusion `-`, and the arrow `->`, which follows one relation and then uses another:

```clojure
{:note/view [:+ :note/author [:-> :note/ticket :ticket/view]]}
;; whoever wrote the note, plus whoever can view its ticket
```

These are derived relations like any other, written in a narrower form.

### Places are subjects

Subjects nest, and the nesting is facts too:

```clojure
[session:abc   :device device:laptop]
[device:laptop :owner  user:ben]
[user:ben      :member team:eng]
```

Each level has a place to store facts:

| audience | place | example |
|---|---|---|
| a session | page memory | pointer position, keys typed |
| a device | storage on that machine | last project open |
| a user | that user's server log | review requests, notes |
| a team | a shared server log | a label or decision the team sees |

**A fact is stored in the smallest place everyone in its audience can reach.** Nobody declares
"store this on the server": it follows from who may see the fact.

Each attribute has a default audience in the schema:

```clojure
{:pointer/at   {:audience :session}
 :keys/typed   {:audience :session}
 :request/kind {:audience :user}
 :note/text    {:audience :user}}
```

One fact can widen its audience by adding a tuple, such as `[note:42 :viewer team:eng]`.

### Reading and writing

- **Reading.** A place sends a receiver only the facts the receiver may see. "Visible to this
  session" is a derived relation, and the push to the page is an observer of it.
- **Writing.** A place checks that the writer may write a fact before appending it.
- **Authority is not storage.** A ticket's state is true in Linear. The app only holds what its
  poller observed. Changing it means an observer calling Linear's API, and the poller later
  recording what Linear says. The app never writes a Linear fact as if it owned it.

### When an audience changes

- **Sharing later** adds a tuple. The fact's audience grows, so the place it belongs in changes, and
  an observer copies it there.
- **Unsharing** adds a later fact that removes the relation. The wider place stops serving it.
  Anyone who already saw it has still seen it, as in any system.
- **Real deletion**, for a pasted secret or a legal request, is excision: a deliberate, recorded
  removal, the one exception to never deleting. Deciding the audience before a fact is written keeps
  this rare: a fact for one user never reaches a team's log in the first place.

### How long things matter

There is no separate durability setting. How long a fact matters comes from the entity it is about.
Presence, "Ben is looking at ABC-2802", is a fact about a session, seen by the team:

```clojure
[session:abc :looking-at "ABC-2802"]   ; audience: team:eng
```

"Who is looking at what" is derived over live sessions, and a session is live while its heartbeat
facts keep arriving. When the page closes the fact stops counting, though nothing was deleted.
Throwing such facts away later is a hint.

### Ordering

Zanzibar has a known hazard: if Alice loses access and then something secret is added, she must not
see it through a permission check that has not caught up. Zanzibar solves it with consistency tokens.
In a single log the order is already there: the removal comes before the secret, so a check made at
the secret's position sees it. With several places (a team's log and a user's), a fact carries the
log position its check was made at, which is the same idea as Zanzibar's tokens.

## Fast and slow paths

The rule: **pay when declarations or access change, which is rare, not when data changes, which is
constant.** Work out what depends on slow-changing things ahead of time, and stream the fast-changing
things through it.

1. **Placement is decided when the schema loads.** Default audiences are declarations, so loading
   the schema already decides that `:pointer/at` stays in the page and `:request/*` goes to the
   server. Routing a fact at run time is one lookup. Only facts with their own tuples need checking
   one by one, and those are rare.
2. **The hot path never touches access, the network or the log.** A key press is a session fact in
   page memory. It updates `keys-typed`, then `ring-items`, then the ring redraws, each step an
   update compiled ahead of time. Most of what happens in the app is like this.
3. **Permission checks are lookups.** Each place keeps an index of who can see what, flattened
   through the nesting of subjects, and changes it only when a tuple changes. Zanzibar does the same
   for nested groups with its Leopard index.
4. **Derived relations update incrementally.** A new fact changes only the rows it touches. With a
   few hundred tickets, re-running a rule for just the entities a fact touches is enough. Differential
   dataflow and DBSP do this in general, recursion included, if it is ever needed.
5. **Pushes are batched**, at most one batch per animation frame, applied in one go.

## Debugging

- Essential state is the whole truth. Any screen, including a drag halfway through, can be rebuilt by
  replaying the log.
- Declarations are data: they can be printed, compared and tested with plain facts, with no
  rendering or mocks.
- An error in a declaration never corrupts anything: fix it, and every derived relation is right
  again, because nothing derived was stored. The paper makes the same point in section 9.2.1.
- A bug report can be a copy of the log.

## Costs

- **An engine for declarations.** Datalog with incremental updates has to come from somewhere:
  an existing library, or a narrow one written for the handful of rule shapes the app needs.
- **Access rules need care.** A wrong declaration shows things to the wrong people. Declarations are
  data and can be tested like any other derived relation.
- **Frequent input needs trimming.** Pointer facts come 60 times a second, and nothing needs old ones
  once the page is done with them.
- **Graph layout.** Graphviz output becomes data (`dot -Tjson`), so the graphs are drawn by observers
  of derived relations, rather than the server sending finished SVG.

## Open questions

- Which Datalog: an existing engine that updates incrementally, or a small one of our own.
- Whether the ring and the other UI relations are clearest as Datalog, or need a few small named
  operators of their own, like SpiceDB's set algebra.

## Order of work

1. The server's log, the pollers as sources, and pushing new facts to the page. Two places only:
   the page (session) and your server (user). The page still renders as it does now, but updates by
   itself.
2. The page's own sources, declarations and observers, starting with the keyboard ring and the
   command list, which are already driven by data.
3. Graph layout as data, and the graphs drawn by observers.
4. Your own `commands.cljs` grows into declarations and observers of your own.
5. Devices, teams, sharing and presence, when they are wanted. None of them changes the model.
