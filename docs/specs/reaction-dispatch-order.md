 # Reaction dispatch order — the layout-independence promise

Reactions fire **plugin by plugin**,
in topological order of the plugin dependency graph: each plugin walks the whole effective
definition (depth-first, pre-order — a node's reactions, then its extensions, then its
nested-record properties) and fires only its own reactions before the next plugin's pass begins.
This **supersedes** the earlier definition-graph-first model (one BFS walk, reactions ordered per dispatch
point by the dependency graph), which is retained as a rejected alternative in §7. §5 records the
seven rulings (D1–D7); §6 is a worked example. The earlier sections reflect the decision. 

> **Code status.** The dispatch model here is implemented: reactions fire plugin by plugin in
> dependency-graph order, each plugin walking the definition depth-first (extensions before
> nested-record properties) and firing its own reactions least-specific facade first; the classpath
> schemas are sorted by documentName; reactions are attributed to plugins; and unhandled activations
> are detected in a final tree-order pass. Each pass also prunes subtrees the plugin can't match (a
> dispatch optimization, not a behaviour change), so a plugin reacting at few places does not walk
> the whole tree. **D2 (map entry order)** is implemented too: `foldMap` (`ContainerFold.kt`) composes entry
> order from the ordering edges and the `sort` op (full contract in
> [`map-ordering-spec.md`](./map-ordering-spec.md)).
>
> The code does not meet three rules today. A dependency reached only through a plugin that binds no
> reaction does not order the passes (D1). The reactions of one facade, bound under two context
> types that both accept the context, lose their binding order (§2). A reaction that two plugins
> bind takes its place within a pass from the order of the carrier scan, which follows the plugin
> application order (§2). Each is a `TODO` in `ReactionRegistry`, and the first is also a `TODO` in
> `XdlApply.applySettings`.

## 1. The promise

Order-independence is a core property of the declarative tier: **moving a property or an
extension block within a `.xdl` file is a stylistic choice, never a semantic one.** Applied to
reaction dispatch, the promise is:

> Two configurations that differ only by reordering siblings — in positions where the language
> declares order irrelevant — must produce (a) structurally identical effective definitions and
> (b) identical dispatch traces: the same reactions firing, in the same order, with the same
> facade data and the same `ReactionScope` ancestor chains, and the same unhandled-activation
> reports in the same order.

This is **layout-independence**: dispatch behavior is a function of the effective definition
*modulo config placement* and the plugin dependency graph, never of source layout or plugin
application order. It is deliberately weaker than commutativity of reaction effects (§8) — some
total firing order always exists and is observable through the Gradle model; the promise is that
stylistic edits can never change it. The code does not meet the half on application order today for
a reaction that two plugins bind (the code status note).

## 2. What holds — the canonicalization boundary

The load-bearing architectural fact: **config placement is erased when the effective tree is
built, and the dispatcher only ever iterates schema-ordered, data-ordered, or
composition-ordered collections — and the plugin passes themselves iterate in dependency-graph order.**
The `EffectiveDefinition` is the canonicalization boundary; `ReactionDispatcher` never sees
layout, and never sees plugin *application* order.

| Sibling order | Derived from | Where |
|---|---|---|
| **Plugin passes** (the OUTER loop) | Topological order of the plugin dependency graph, dependencies first. The peers of a dependency cycle are one strongly connected component (SCC), in plugin-id order. Among the components whose dependencies have all run, the one whose smallest plugin id comes first runs next (**D1**) | `ReactionDispatcher` drives one pass per plugin; the order is `PluginPassOrder.of`, over the plugins and edges that `ReactionRegistry.scan` records |
| Dispatch points **within a plugin's pass** | Depth-first **pre-order** over the effective definition — at each node its own reactions fire first, then its extensions (registry order) are walked, then its nested-record properties (schema order), each subtree fully before the next; so every node's ancestors fire before it (**D4**) | `ReactionDispatcher` per-plugin walk |
| Properties of a scope | Schema declaration order | `EvaluatorImpl.evaluateRecord` iterates `declaredProperties`, not the config's assignments |
| Active extensions of a scope | Registry order (the per-scope `applicableExtensions` precompute) | `EvaluatorImpl` — deliberate, commented at the `activeExtensions` loop |
| Reactions matched at one dispatch point (within a pass) | **Least-specific first**: the facade's supertypes (the traits it carries via `with`, and the root/extension/record facade bases) fire before the concrete facade's own reactions, which fire **last** — so a trait-bound reaction runs before the concrete-type reaction on the same node, letting the concrete one specialize what the traits established. **Implemented** — `ReactionDispatcher.matchedReactionsFor` yields the supertypes first and the concrete facade last. | `ReactionDispatcher.matchedReactionsFor` |
| Reactions bound to the *same* facade **within one plugin** | `@BindReaction` declaration order — code, author-controlled, outside the promise. The code does not meet it today for reactions of one facade bound under two context types that both accept the context. The merged view groups them by context type, in an order that depends on hash codes (the `TODO` at `ReactionRegistry.reactionsByFacadeFor`). Nor does it for a reaction that another plugin also binds, which takes the place of the binding that the carrier scan meets first (the `TODO` in `ReactionRegistry.scan`) | `ReactionRegistry.scan` |
| List elements | Data — element order is semantic | — |
| Map entries | Semantic (**D2**): a single-source literal keeps its written order; a composed `[K: V]` surfaces a deterministic, layout-independent, **contractual** order — insertion order (keys first-mentioned low→high) unless a multi-key payload (`seed`/`put`/`reset`/`restrict`) or `sort` pins it, higher layers winning, incomparable same-layer orderings erroring | `foldMap` in `ContainerFold.kt` (composed); `EvaluatorImpl.evaluateMap` (single-source) |

Note what moved: cross-plugin firing order is no longer a per-dispatch-point tiebreak — it is the
**pass order** itself. All of plugin A's reactions fire before any of plugin B's whenever A
precedes B (D1). Within a single plugin, order is author-controlled code; across plugins, it is
the dependency graph.

Two structural strengths worth naming:

- **Reads are order-blind by construction.** Dispatch runs over the *fully evaluated*
  definition, so a reaction can never observe a half-built scope ("the property below the
  extension wasn't assigned yet" cannot happen). Layout could only ever leak through the
  **order of Gradle-model side effects**, never through what a reaction reads.
- **The dispatcher never consults `loc`/ranges.** Source positions exist in the tree for
  diagnostics and tooling; dispatch is blind to them.

## 3. The walk invariant (normative for contributors)

> The outer dispatch loop MUST iterate plugins in dependency-graph order (D1), never in plugin
> application / carrier-scan order, and the per-plugin walk MUST be depth-first pre-order,
> descending into a scope's extensions before its nested-record properties (D4). Within each
> plugin's pass, every sibling iteration MUST be
> over a schema-ordered, data-ordered, or composition-ordered collection — properties by schema
> order, list elements by data order, map entries by the composed entry order the evaluator
> produced (D2) — never a raw config-appearance order inside a composed cell, and the walk MUST
> never branch on `loc`/`endLoc`.

The per-plugin walk is depth-first pre-order (D4), extensions before nested-record properties:
each sibling iteration is over a schema-ordered or data-ordered collection, and the walk never
branches on `loc`. `DispatchOrderPermutationSpec` exists to make any regression — a config-ordered
iteration, a `loc` branch, or a pass loop that follows application order — loud.

## 4. The lock — the permutation trace test

`DispatchOrderPermutationSpec` (`xdl-runtime`, next to `ReactionDispatcherSpec`) renders one
logical configuration in many layouts — seeded shuffles of the sibling chunks inside every
body, the root's included — and asserts, for every layout against the identity layout:

- **Eval level**: `EffectiveDefinitionDumper.dump` equality — locks the evaluator's
  canonicalization (property order, extension order, values, provenance).
- **Dispatch level**: exact trace equality — every reaction firing in order, with facade data
  in each trace entry and the `ReactionScope` ancestor chain in the entries of the reactions that
  read it, plus the `onUnhandled` callback sequence.

Scope choices, on purpose:

- **List elements are not shuffled** — list order is data (semantic).
- **Map entries are not shuffled either** — map order is semantic (D2), so reordering a map
  literal's source is a semantic edit, not a stylistic one. A layout keeps each list and each map,
  the op record of a composed map included, as one unit.
- **The test asserts equality *across layouts*, not a golden total order** — so neither the
  plugin-graph-first pass structure (D1/D4) nor the composed map order (D2) is pinned here by a
  golden; it is pinned by *invariance*. (`ReactionDispatcherSpec`'s walk-order tests, the worked
  example of §6 among them, assert the total order of the passes. The golden scenarios of
  `:xdl-defaults` assert the composed map order of [`map-ordering-spec.md`](./map-ordering-spec.md).)
- **Plugin application order is shuffled too** — the test scans the reaction carriers in several
  orders, each standing for an order in which a build applies their plugins, and asserts the same
  trace. It is the direct lock on D1's independence from application order. Its three plugins have
  no dependency between them, so it does not lock the dependency order itself.

## 5. Decisions

Seven rulings. Each is normative; the reasoning is kept for context. All are implemented, including
D2's composed map-order rule (full contract in
[`map-ordering-spec.md`](./map-ordering-spec.md)), except the case of D1 that the code status note
names.

### D1 — Plugin-graph-first: cross-plugin order is the pass order, from the dependency graph

Reactions fire **plugin by plugin**. The plugins are ordered by a **topological sort of the
plugin dependency graph**, dependencies first. The members of a dependency cycle are condensed to
peers, one component, in plugin-id order. At each step, among the components whose dependencies
have all been placed, the one whose smallest plugin id comes first is placed next. Plugins the
graph leaves **incomparable** (neither depends on the other) are then not always in id order. For
example, with `a` depending on `z`, and `b` on nothing, the order is `b`, `z`, `a`.
`PluginPassOrder.of` computes the order. For each plugin in that order, the dispatcher walks
the whole effective definition and fires only *that* plugin's reactions, then moves to the next.

So **all of plugin A's reactions fire before any of plugin B's whenever A precedes B** — a
stronger, global statement than the definition-graph-first model's per-dispatch-point tiebreak. The mental
model authors may hold: *when your plugin's reaction fires, every plugin you depend on has
completely finished — tree-wide, at every depth*, except a plugin in a dependency cycle with yours,
whose pass may come after yours. This is what serves the base-plugin motivation
(§6, and the worked example): a dependent plugin always sees its dependency closure's full
contribution before it runs.

The code does not meet this rule today for a dependency reached only through a plugin that binds no
reaction. The registry records the dependencies of the plugins that bind a reaction only, so such a
plugin orders no pass. With `a` depending on `b`, and `b` on `c`, where `b` binds no reaction, the
pass of `a` can run before the pass of `c`. The defaults authority reads the dependencies of every
applied plugin, so the two orders then disagree. The `TODO` in `ReactionRegistry.scan` states the
work. The provider passes the registry only the carriers that bind a reaction, and the `TODO` at
step 8 of `XdlApply.applySettings` (`xdl-provider`) states that half of the work.

The pass order does not depend on the order of the carrier scan, which follows the plugin
application order, so reordering the settings `plugins` list can never reorder firings. The code
does not meet this today within a pass, for a reaction that two plugins bind (§2, the row of the
reactions bound to the same facade).

**No lint** is emitted when two incomparable plugins both bind reactions — the id
tiebreak is deterministic, and a diagnostic on every incidental co-binding would be noise.
Within a single plugin, `@BindReaction` declaration order stays author-controlled — that is code,
not config, and outside the promise.

**Accepted cost — incomparable plugins are totally sequenced.** Two plugins with no dependency
relation still run one-entirely-before-the-other (by the id tiebreak above), even though the graph
does not require it. This is a stronger sequencing than definition-graph-first (which would interleave them by depth),
decided by the spelling of plugin ids; it is deterministic and layout-independent, which is what the
promise needs, but it is more ordering than the dependencies justify. Deemed acceptable: a total
order must be picked somehow, and "dependency-then-name" is the least surprising rule.

Precedent: the defaults system's `AuthorityOrder.reachability` already derives cross-contributor
precedence from the dependency graph, not from list position — plugin-graph-first reuses that graph as
the pass order. **Contractual (D7).** Implemented by `PluginPassOrder`, except the case above.

### D2 — Map entry order is semantic, composed from payload/`sort` ordering constraints

**Decision: map entry order carries meaning and is composed, deterministically and contractually,
from ordering constraints over an insertion-order default — never freely reordered and never sorted
by key.** Any **multi-key** map payload (`seed` / `put` / `reset` / `restrict`) imposes an all-pairs
transitive order over its keys, and a dedicated **`sort`** op adds ordering without contributing a
key; a key no constraint pins falls to **insertion order** (first-mention, low→high). Across layers
**higher wins** (a lower contradicting edge is dropped); an **incomparable same-layer** contradiction
**poisons the cell's order** (W-class warning at assembly, located error on materialization), and a
single contributor's self-contradiction is a located descriptor error. Only contributions that reach
the composed key-set contribute edges, so an overwritten seed leaves **no ghost order**. This governs
*presentation*, not value equality (`composable-defaults-spec.md` AD4 stays order-insensitive on
values).

**The full contract — the op semantics, the cross-layer merge, the conflict and no-ghost-order
rules, and the worked examples (Cases A–E) — lives in [`map-ordering-spec.md`](./map-ordering-spec.md).**
It is **implemented** (`foldMap` (`ContainerFold.kt`) composes entry order from the ordering edges and the
`sort` op); `composable-defaults-spec.md` §6.1 step 5 defers
to the same contract. It is a dispatch concern here because record-valued map entries are visited in
entry order within a plugin's pass, so the layout-independence promise (§1) depends on that order
being a layout-independent function of the contributors — which is exactly what the linked spec
guarantees. Map entries therefore stay **un-shuffled in `DispatchOrderPermutationSpec`** (§4): map
order is semantic, so shuffling a composed map's source would be a semantic edit, not a stylistic one.

### D3 — Deterministic schema-feed order: sort by documentName

The classpath schemas are **sorted by `documentName` before `SchemaRegistry.build`**, after the
bootstrap schemas, so extension firing order does not depend on classpath resolution order — a
version bump that reorders jars must not reorder firings. `documentName` is derived from stable
identity (`<jar-file-name>!<entry-path>`, disambiguated by the display name of the owning
component when two jars share a file name; `ClasspathSchemaLoader`), so a fixed dependency graph
produces the same order across resolutions and machines. The one non-portable corner — the
last-resort `@<absolute-path>` disambiguation tier — engages only for a jar whose file name another
jar shares, when the jar has no owner or shares its owner with such a jar. **Implemented** in `SettingsRegistryAssembler`'s feed, with a
regression test.

### D4 — Per-plugin depth-first pass (pre-order), extensions before properties

Each plugin's whole-tree pass is **depth-first, pre-order**: at each node the node's own reactions
fire first, then its **extensions** (registry order) are walked, then its **nested-record
properties** (schema order), each subtree fully before the next. So a node's reactions fire only
after every one of its ancestors — each enclosing scope up to the root — has fired. This provides
an **ancestor guarantee for same-plugin reactions**: a nested node may assume all of its direct
ancestors' own reactions have already run.

**Motivating scenario**: collaborating extensions — a
top-level `checkstyle` extension configures general aspects, and a `checkstyle` extension nested
under a deeper element customizes; the deeper reaction should be able to assume the outer one
has already fired. The depth-first pass with **extensions walked before properties** delivers this: for

```configuration
app {                    // root, with Checkable
  module {               // record, with Checkable
    checkstyle { ... }   // nested extension, activated on module
  }
  checkstyle { ... }     // outer extension, activated on app
}
```

the `checkstyle` plugin's pass fires `app.checkstyle` — an extension of `app` — before it descends
into the `module` property, so `app.checkstyle` fires before `module.checkstyle`. (And
`module.checkstyle` is guaranteed its ancestors `app` and `module` fired, by the ancestor guarantee.)

The order among a scope's sibling extensions (registry order), among its sibling nested-record
properties (schema order), and across unrelated subtrees is deterministic but **non-contractual
(D7)** beyond the ancestor guarantee and extensions-before-properties. The implementation carries
the ancestor chain down the recursion, so `ReactionScope` ancestor navigation is unchanged
(bounded by D7's narrowed guarantee — see D7).

The **finalizer** pattern (an outer extension aggregating over what its subtree's reactions did)
wants post-order and is explicitly out of scope — the clean answer is an
opt-in second post-order pass (e.g. a `Reaction.after` hook), or lower-level relationships on the artifacts that the reactions manipulate, not a change to the primary walk.

**Accepted cost — N passes.** The effective definition is traversed once per plugin rather than
once total. A per-dispatch pre-pass records each node's subtree facade types and each plugin's
match set. A pass then descends only the subtrees it can match, and a plugin that matches no facade
of the tree has no pass. The fires stay those of a walk of every node, while a sparse plugin's pass
visits only the paths to its matches. Besides the passes, a dispatch walks the tree twice, for the
pre-pass and for the coverage walk of D5. **Implemented** (`ReactionDispatcher`, region "Pre-pass").

### D5 — Unhandled-activation detection is two-phase, reported in tree order

An activation (root/extension) that no reaction matches raises the once-per-`(qname, context
kind)` warning (§9.5 of the Gradle scripting-language design). Under plugin-graph-first this cannot be
decided at the dispatch point, because a *later* plugin's pass may still handle it. So detection
is two-phase:

1. During every plugin's pass, record each activation the plugin fired at into a `handled`
   set (keyed by node identity). Handled ⇔ *any* plugin fired there.
2. After all passes complete, do **one canonical depth-first pre-order walk** over the effective
   definition, emitting the warning for each activation still absent from `handled`.

Report order is therefore **tree pre-order, independent of plugin order** — an unhandled
activation has no owning plugin, so tree order is the only meaningful canonical sequence.
Records remain dispatch points but not activations: an unmatched record is silent (it is config
data, not a user-toggled activation). **Implemented** — the `handled` set
accumulates the activations that fired across every pass, and a final reporting walk emits the
warning at the end of dispatch (definition-graph-first could report inline).

### D6 — Reaction→plugin attribution: topologically-earliest binder

A pass is defined as "a plugin's reactions," so every reaction must be attributed to exactly one
plugin. A reaction class bound by several plugins (the registry registers and fires a shared
reaction once, `ReactionRegistry.scan`) fires in the pass of the binding plugin that comes
**first in the pass order** of D1, once.

This attribution **must be derived from the plugin graph, never from carrier-scan / application
order**, or layout-independence is lost. **Implemented**: `ReactionRegistry` tracks the
contributing plugin per reaction and resolves the shared-binding case by the graph. The pass order
is computed inside `xdl-runtime` from the `@PluginDefaults(dependsOn)` of the carriers that bind a
reaction — rather than threaded from the provider, so the dispatcher reads it straight off the
registry and needs no new input. The defaults authority (`AuthorityOrder.reachability`) reads the
same edges of every carrier; D1 states where the two orders differ today.

### D7 — Contractual vs. non-contractual order surface (summary)

This ruling **consolidates** the order surface the other decisions establish — what a plugin
author may build on versus what is merely deterministic — plus two guarantees of its own: the
narrowed ancestor rule below, and the within-point **least-to-most-specific** match order (a
trait's reactions before the concrete type's, concrete last), which
`ReactionDispatcher.matchedReactionsFor` implements.

Plugin authors **may rely on** these guarantees:

- every **ancestor** scope's reactions fire before a nested node's, *within your own plugin's pass*
  (the pass is depth-first pre-order);
- an **extension** activated on a scope fires before that scope's **nested-record properties** are
  walked, so an outer extension precedes everything nested under those properties;
- **every activation contributed by a plugin you depend on has fired — tree-wide — before any of
  your reactions** (its pass completed before yours began), unless that plugin is in a dependency
  cycle with yours. The code does not meet this today for a dependency reached only through a
  plugin that binds no reaction (D1);
- every activation on a **proper-ancestor** scope *contributed by your own plugin* has fired
  before you (your pass is depth-first pre-order);
- dispatch happens only over a **fully-evaluated** definition — a reaction never observes
  partial state;
- sibling **properties** follow schema declaration order;
- at a single dispatch point within your own plugin's pass, a reaction bound to a **less-specific**
  facade (a trait the node carries via `with`, or a facade base) fires **before** one bound to a
  **more-specific** facade — the concrete facade's own reactions fire last;
- a composed map's entries have a **deterministic, layout-independent, contractual** order (D2) —
  insertion order (keys first-mentioned low→high) unless a multi-key payload (`seed`/`put`/`reset`/
  `restrict`) or `sort` pins it, with a higher layer's constraints overriding a lower layer's; map
  order is semantic and never
  depends on source layout or application order (an incomparable same-layer ordering conflict is an
  error, not a silent choice);
- **cross-plugin** firing order follows the plugin dependency graph (D1), with D1's id tiebreak
  between incomparable plugins.

**The ancestor guarantee is constrained by the dependency closure.** Plugin-graph-first structurally cannot promise that *every* plugin's
ancestor-scope activations have fired before a deep reaction: when plugin B fires at node X, an
ancestor-scope activation contributed by a plugin ordered *after* B (incomparable, or one that
depends on B) has not run yet — that plugin's pass comes later. So the contract is stated in
terms of *your own plugin* (depth-first pre-order within the pass) and *plugins you depend on* (their passes
complete). This is the honest boundary of what the model delivers, and it matches the
"dependencies fully finished" mental model.

These are **deterministic but non-contractual** — they may change without notice:

- the pass order among **incomparable** plugins, and among the peers of a dependency cycle
  (dependency edges are contractual; the tiebreak among unrelated plugins is not);
- the relative order of dispatch points in **different subtrees** of a pass — beyond the ancestor
  guarantee and extensions-before-properties, the pre-order's cross-subtree sequence (sibling
  extensions in registry order, sibling properties in schema order) is deterministic but not promised;
- match order within a single dispatch point beyond "less-specific facades before the concrete
  facade" — in particular the order among several equally-specific supertypes a node carries (e.g.
  sibling traits of a trait intersection);
- the landing slot of a map key that **no** ordering constraint pins beyond insertion order —
  insertion order itself is contractual (D2), but its interaction with a future reordering op or a
  change to the low→high first-mention rule is not promised.

## 6. Worked example — dispatch order (D1/D4)

(For map entry-order worked examples, see [`map-ordering-spec.md`](./map-ordering-spec.md) §2.)

Three plugins, two dependency edges, a two-level config tree. The example exercises dependency
order (D1), within-plugin depth-first order (D4), the depth inversion that distinguishes plugin-graph-first from
definition-graph-first, and the id tiebreak for incomparable plugins.

**Plugins and the reactions they bind:**

| Plugin | Depends on | Reacts at |
|---|---|---|
| `base` | — | `app`, `moduleA`, `moduleB` |
| `quality` | `base` | `app` |
| `reporting` | `base` | `app`, `moduleA`, `moduleB` |

`quality` and `reporting` are **incomparable** (neither depends on the other). Both can run
when `base` has run, and the pass order takes the smaller id first: `quality` before `reporting`.

**Pass order (D1):** `base`, then `quality`, then `reporting`.

**Config:**

```configuration
app {              // root dispatch point (depth 0)
  moduleA { }      // nested record dispatch point (depth 1)
  moduleB { }      // nested record dispatch point (depth 1)
}
```

**Plugin-graph-first firing order** — each plugin walks the whole tree depth-first (pre-order: a
node's reactions, then its extensions, then its nested records), firing only its own reactions,
before the next plugin starts:

```text
# base pass (DFS pre-order: app, then its nested records in schema order)
1  base@app
2  base@moduleA
3  base@moduleB
# quality pass
4  quality@app
# reporting pass (DFS pre-order)
5  reporting@app
6  reporting@moduleA
7  reporting@moduleB
```

What this demonstrates:

- **D1 dependency order** — every `base` reaction (1–3) precedes every `quality`/`reporting`
  reaction (4–7), because both depend on `base`.
- **The depth inversion** — `quality@app` (step 4) is at depth 0, the *shallowest* point, yet it
  fires *after* `base@moduleA`/`base@moduleB` (steps 2–3) at depth 1. Dependency beats depth:
  `quality` waits for `base` to settle everywhere, not just at `app`.
- **D4 within-plugin depth-first** — inside the `base` pass, `base@app` fires before its nested
  records `base@moduleA`/`base@moduleB` (the ancestor guarantee); same inside the `reporting` pass.
- **D1 id tiebreak** — `quality@app` (step 4) precedes `reporting@app` (step 5): neither depends
  on the other, both can run after `base`, and the id spelling `quality < reporting` decides.

**Contrast — definition-graph-first BFS (the rejected §7 model)** would walk the tree once, firing all
matching reactions at each point (dependency-graph tiebreak at a point):

```text
# depth 0: app
1  base@app
2  quality@app        <- fires here, right after base@app
3  reporting@app
# depth 1
4  base@moduleA
5  reporting@moduleA
6  base@moduleB
7  reporting@moduleB
```

The telling difference: definition-graph-first fires `quality@app` at step 2 — **before** `base@moduleA`
(step 4), so `quality` runs while `base` is only partly settled. Plugin-graph-first defers `quality@app`
to step 4, after `base` has fired at `app`, `moduleA`, and `moduleB`. That deferral — "a
dependent plugin sees its dependency's full, tree-wide contribution first" — is exactly what
plugin-graph-first buys and definition-graph-first cannot.

## 7. Rejected alternative: definition-graph-first dispatch

The earlier design was **definition-graph-first**: walk the
effective definition **once** in BFS depth order, and *at each dispatch point* fire every matching
reaction, ordering reactions bound to the same facade by the plugin dependency graph. **Depth was
primary; the dependency graph was only a per-point tiebreak.**

Definition-graph-first and plugin-graph-first agree on the order of two reactions *at the same node* (both honor
the dependency graph there). They diverge only in how reactions at *different* nodes interleave
across plugins — and that divergence is the whole decision:

- Definition-graph-first guarantees **everything shallower has fired, whoever contributed it** — good for a
  reaction that needs the full shallow picture regardless of which plugin built it.
- Plugin-graph-first guarantees **your whole dependency closure has fired, at every depth** — good for
  a dependent plugin that must see its dependencies fully settled (§6, the base-plugin scenario).

These cannot both hold; §6's worked example shows them producing different orders. The owner
chose plugin-graph-first: the dependency-fully-settled guarantee matches how plugins actually layer
(a base plugin establishes conventions tree-wide; dependents extend them), and the depth-based
collaboration definition-graph-first favored is, in practice, almost always *within a single plugin*, where
D4's per-pass depth-first pre-order still provides it for lineal ancestor→descendant collaboration.

**What definition-graph-first did better, and we accept losing:**

- **One tree walk, not N** — strictly cheaper (D4 accepted cost).
- **Diagnostic locality** — a single node's reactions fired contiguously, so "what happened at
  node X, in order" was one run to read. Under plugin-graph-first a node's reactions are spread across
  passes, interleaved by plugin.
- **No over-sequencing of incomparable plugins** — definition-graph-first interleaved unrelated plugins by
  depth rather than forcing one entirely before the other (D1 accepted cost).
- **Inline unhandled detection** — decidable at the point, no two-phase accumulation (D5).

These costs were weighed and accepted; the dependency-closure guarantee was judged worth them.

## 8. Non-goals

**Commutativity of reaction effects.** Reactions mutate a shared Gradle model; no mechanical
check can prove two reactions' effects commute, and this spec does not attempt it. The promise
is strictly layout-independence: a canonical firing order derived from schema, data, and the
plugin dependency graph alone, so a stylistic edit can never change behavior. Whether *authors*
write order-sensitive reactions against the contractual surface is governed by D7, documentation,
and review — not by the dispatcher.
