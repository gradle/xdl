# Composable defaults — the composition algebra (spec)

**Status: IMPLEMENTED (2026-07-18).** One exception post-dates this stamp: **§6.1 step 5 and the §6
intro clause describe map *entry order* as semantic — composed over an insertion-order default from
the ordering every multi-key payload (`seed`/`put`/`reset`/`restrict`) carries plus the `sort` op,
with incomparable same-layer orderings poisoning the cell's order (XM6). The rule is fully decided
(2026-11, `map-ordering-spec.md`) and IMPLEMENTED.** `ContainerFold.foldMap` composes entry order
from the order edges, the `sort` op is live, and an incomparable same-layer order conflict poisons
the cell's order. Everything else below is shipped.

Shipped as **Phase B** (work packages B1–B8) on branch
`bamboo/defaults-typed-data/iii`, building on **Phase A** (`defaults-as-typed-data`, the
`[default]`-typed-property surface this algebra sits on — §13); B8 is the Gradle end-to-end
integration and all Phase B tests are green. The former tracking branch was
`bamboo/composable-defaults-spec/i`. This design revises the central algebra of the former alt-v2
draft after owner correction: a **bare container literal is a `seed` op** — a *porous seed*, the
"top of the fold" — **not** a whole-value replacement and **not** an append/put. The composition
vocabulary is the six ops `{ seed, prepend, append, remove, reset, restrict }`, with `reset`
(seal-below) and `restrict` (seal-above) as exact duals. Backward compatibility with the shipped
baseline (§2, "M1") was explicitly NOT a constraint (prototyping phase); semantic deltas are
recorded (§10) but carry no migration machinery. Scope: `:xdl-schema`, `:xdl-data`, `:xdl-eval`, `:xdl-defaults`
semantics; LSP/codegen follow-ups out of scope. This document is self-contained; its lineage, its
base-model source, and — importantly — the design it depends on to be *implementable* are recorded
in §13. Familiarity with XDL's schema vocabulary (root, record, trait, extension, trait
intersection, union, refinement) is assumed.

The code does not meet the spec today where §2, §4, §5.1, §5.4, §6.1, §6.4, §7, §8, §9 and §12.11
say so, each with the declaration that has the deviation. §5.2, §5.4, §6.1, §7 and §8 state open
questions, with the code's present behavior.

**Renamed (2026-07-19).** The seed-setting op formerly spelled `init` is now spelled `seed`
throughout this document and the implementation — a purely stylistic rename with zero semantic
change. The op sets the seed of the fold: the list assembly is `P ++ seed ++ A`, the fold step is
**Seed** (§5.1, §6.1), and `seed`, `reset` and `restrict` are the three seed-setting ops, the last
two also sealing. `init` read as a one-shot first value, where the highest seed wins. The names
that lost are `set` (the deferred Set-like container of §11, and it reads as sealing), `base` (the
winning seed can come from config, the top of the fold), `default` (taken) and `value` or
`propose` (vague). The unrelated **init-script** defaults *layer* (§2, §9) keeps its name;
only the container op moved.

**What shipped (verified against `:xdl-eval` / `:xdl-defaults` / `xdl-provider`).** The six-op algebra runs
on ordinary `[T]` / `[K: V]` — there is **no** `ComposableList` / `ComposableMap` type and no type
application (AP1): `:xdl-eval`'s `LIST_OPS` / `MAP_OPS` (`EvaluatorImpl`), the pure `ContainerFold`
(`foldList` / `foldMap`), the `ComposedCell` / `ListComposedCell` / `MapComposedCell` cells, and
`:xdl-defaults`' `ContainerCellComposer` (the taxonomy engine — list rows XC0–9 §5.4, map rows XM0–6
§6.4; folds across layers, only `reset` / `restrict` seal, poison messages name the escapes).
Projection lands as `EffectiveComposedList` / `EffectiveComposedMap` with `ElementProvenance` and the
`removed:` sidecar (`EffectiveDefinition.kt`); the no-defaults hot path stays byte-identical (the
composable slow path is entered only when the property is `[T]` / `[K: V]` **and** something
composes — a defaults cell OR a config op-record `AnonymousBlock`; a literal list/map config with no
defaults takes the same fast path as before). Records and
extensions deep-merge uniformly (AP2 / AD2). Cross-source composition — layers × the authority poset
— resolves through `DefaultsComposer.resolve` (Gradle's `GradleLayers.LADDER` + a
plugin-dependency `AuthorityOrder`), with an incomparable same-plane conflict surfacing as a W-class
assembly warning plus a per-project located C-class error at the use site. Golden coverage lives in
`composition-{projection,taxonomy,harness,records,matrix}.yaml`.

**What is residual (genuinely future — see §11, unchanged).** A **Set-like** order-insensitive
container (§5.4 XC6 / §6, no design committed); **container schema-defaults** (the bottom `seed`
slot is shaped but unbuilt, §3); **pre-pass-1 default sources for the pass-1 roots** — AD6 admits
them but their plumbing (the init-script default-extraction channel and a Gradle User Home local
`settings.gradle.xdl`, with its discovery / evaluation / layer placement) is not built;
**whole-record replace** (AD2 residue); and **LSP/codegen** composition follow-ups (out of scope).
A `[K: Record]` (and any compound `[K: V]`) same-key incomparable conflict poisons ONLY the exact
conflicting leaf/sub-key (B9.2 per-(key,leaf) locality) — every agreeing sibling leaf and every other
key still composes and projects, and reaching a surviving poison at use raises the per-instance
located C-error (`ContainerCellComposer.resolveMap` in `:xdl-defaults`, and the scenarios of
`composition-b9-poison.yaml`). One locality
caveat holds as shipped — **AD6's pass-1 source-phase exclusion**: pass-1 evaluates the roots
(`settings.pluginManagement` /
`settings.plugins`) with **no** defaults environment applied (`XdlApply`), so those roots are never
composed by a later-phase source *in pass-1* — but whether the explicit *located C-error* at rule
validation for a plugin-layer-or-later default targeting a pass-1 root is wired is **status to
confirm in owner review** (no such source-phase check was located in `xdl-provider` / `:xdl-eval` /
`:xdl-defaults`).

## 0. Premises and the composition algebra

**Owner premises:**

| # | Premise |
|---|---|
| AP1 | Composition is **always enabled** for plain `[T]` / `[K: V]` — they subsume any `ComposableList[T]` / `ComposableMap[K, V]`, which do not exist. No marker types, no type application, no `:xdl-schema` grammar change. |
| AP2 | **Record deep-merge extends to config**: a config-supplied record body merges pointwise with the composed record default instead of shadowing it. |
| AP3 | Improvements from a critique of an earlier draft integrated as far as consistent with AP1/AP2. |
| AP4 | **A bare container literal is a `seed` op** — porous ("top of the fold"). It sets the value at its level but does not seal in either direction; contributions from other levels compose around it. Whole-value control is the explicit seal ops `reset` / `restrict`, never the bare form. |
| AP5 | Backward compatibility is a non-goal (prototyping); semantic deltas vs the shipped baseline are recorded (§10) but carry no migration machinery. |

**The six-op algebra.** Every contributor to a container cell resolves to a **descriptor** built
from these ops. ("Six" counts the list vocabulary; the map adds `put` (the additive analogue of
`prepend`/`append`) and `sort` (ordering-only), bringing the cross-container total to eight — §4
gives each container's exact set.) A descriptor carries **at most one seed-setting op**
(`seed` | `reset` | `restrict`) plus any of the additive/subtractive/ordering ops:

| op | effect on the value | seals | notes |
|---|---|---|---|
| `seed E` | sets the **seed** to `E`; among all `seed`/`reset`/`restrict` points the **highest-priority** one's `E` wins; a **multi-key map** payload (the *winning* seed) also carries **all-pairs transitive** key ordering (§6.1 step 5) | **no** (porous) — contributions from below *and* above compose around it | bare `[ … ]` / `[ k: v … ]` desugars to `{ seed … }`; `seed` is also writable explicitly; a *losing* seed contributes neither keys nor order |
| `prepend P` (list) | adds `P` to the **front** | no — sticky | across levels, highest-priority prepend is **outermost (frontmost)** |
| `append A` (list) | adds `A` to the **back** | no — sticky | across levels, highest-priority append is **outermost (backmost)** |
| `put M` (map) | contributes keys; each present key's value folds by V's own algebra (§6) — highest-wins only for scalar V; a **multi-key** payload also imposes **all-pairs transitive** ordering over its keys (§6.1 step 5) | no — sticky | the map analogue of append/prepend; disjoint keys never contend; a single-key `put` imposes no ordering |
| `sort K` (map) | contributes **ordering constraints** only — all-pairs transitive over the keys it names (`sort [a,b,c]` ⇒ a<b, a<c, b<c); **adds no key and changes no presence** | no — sticky | ordering-only twin of a `put` sequence; an edge to an absent key is dropped, a `sort` key in **no** contribution warns (§6.1 step 5, `W-COMPOSE-NOOP-SORT`) |
| `remove R` | drops elements/keys that **V-EQ-match** `R` **and were contributed strictly below this level in the fold's partial order** (elements by written V-EQ, keys by full V-EQ — §5.2) | no | **directional**: a `remove` never reaches its own level, anything above it, or an incomparable point — "below" means strictly below in the fold's own partial order (layer / authority / same-contributor rank, §12.7), never the presentational linearization a Kahn tiebreak happens to produce; an incomparable `remove`-vs-add is a deterministic no-op |
| `reset E` | **floor** — the value is exactly `E` at this level, everything **below** is unobserved; **higher** levels still compose | seals **below** | among `reset`s the **highest wins** (floors stack); a multi-key map payload carries all-pairs key ordering, and a sealed-away contribution contributes no order (§6.1 step 5) |
| `restrict E` | **lock** — the value is exactly `E` at this level, everything **above** is forbidden; **lower** levels still compose | seals **above** | among `restrict`s the **lowest** is the anchor; a multi-key map payload carries all-pairs key ordering (§6.1 step 5) |

A **sticky** op — `prepend` / `append` / `put` (and the map's ordering-only `sort`) — is one whose
contribution survives composition across levels; a value-contributing sticky op is dropped only by a
`remove`, or sealed away by a `reset` / `restrict` from the appropriate side, while a `sort`'s
order edges survive likewise (an edge to a removed/absent key simply drops, §6.1 step 5).

`reset` and `restrict` are mirror images across the priority axis: `reset` clamps the fold's lower
half, `restrict` clamps its upper half, `seed` clamps neither. The asymmetry in their conflict
behavior (§5.4) has a clean cause — a **floor** forbids nothing above it, so disagreeing floors
just let the highest win; a **lock** forbids the level above from changing the value, so two
disagreeing locks are a contradiction.

**Derived decisions:**

| # | Decision | Why |
|---|---|---|
| AD1 | Bare `[ … ]` / `[ k: v … ]` desugars to `{ seed [ … ] }` / `{ seed [ k: v … ] }` at its fold position. `reset` / `restrict` are the whole-value seals. `[]` / `[:]` is `seed []` / `seed [:]` — an **empty seed**, not a no-op and not "empty the value" (§4). | AP4. |
| AD2 | Records always deep-merge pointwise, config included (AP2); no whole-record replace in this design — per-leaf override is the escape (containers via `reset`/`restrict`, scalars by writing them). | Whole-record-replace residue recorded (§11). |
| AD3 | Fold order = lexicographic **(layer, authority, specificity rank)** over **contribution points** (§2) — the rank key compares only rules of ONE contributor, never points across contributors. A contributor's own same-rank ties and cross-contributor pairs neither layer nor authority separates resolve via the §5.4/§6.4 conflict taxonomy. | Order-irrelevance in the algebra requires a total order or an explicit conflict. |
| AD4 | Value equality is **V-EQ** (§5.2; union = same-branch + equal; map **values** order-insensitive), read per plane: **full** on map keys, scalar cells and union whole-values; **written** (schema-defaulted leaves dropped) on the list plane. Contributor identity (§2) enters only as a presentational tiebreak between incomparable contributors, never as a resolution axis. **Map entry *order* is NOT part of value equality** but is a separately-composed hard constraint (§6.1 step 5): two contributors agree on value regardless of entry order, yet contradicting orders from incomparable points conflict on *order*. | Agreement must be free; only genuine disagreement conflicts — and a schema default is a fallback, not a mention, so it must not decide list-element identity. Once entry order is semantic, it is the explicit axis on which an order disagreement surfaces. |
| AD5 | Only **same-plane, order-sensitive** incomparable pairs poison (§5.4). Cross-plane pairs commute (`prepend` and `append` occupy opposite ends and never contend; `remove` is directional and commutes; disjoint map keys never contend). **Agreement (V-EQ-equal payloads, per-plane reading §5.2) exempts every conflict**, including the two seal conflicts. | Container ops always compose; a conflict arises only where the algebra cannot meaningfully resolve, and those cases are enumerated exhaustively (§5.4/§6.4). |
| AD6 | **The pass-1 roots may be composed only by pre-pass-1 sources.** A default targeting `settings.pluginManagement` / `settings.plugins` is legal iff its source is known before pass-1 begins — the settings file itself, init scripts, or a future Gradle User Home local `settings.gradle.xdl`. A default from the **plugin layer or later** targeting a pass-1 root is a located C-error: that source is a *product* of pass-1's own plugin resolution, so sourcing a pass-1 input from it is the actual phase-order loop. Because only pass-1-eligible (pass-invariant) contributors touch the roots, pass-1 and pass-2 see the identical contributor set for them — **the two-pass build stays monotonic** (§9) by construction. Eligibility is temporal availability, orthogonal to precedence rank. | The contradiction is sourcing a pass-1 input from pass-1's output, not composition per se. §11 tracks the unbuilt pre-pass-1 sources. |

## 1. Relation to the primary design

Deleted relative to the **primary** design (§13): the two builtin composable types, type
application, their registry rules and grammar/tree-sitter/printer work (AP1); the opt-in/plain
semantic split — ONE cell model with per-type algebras.

The distinguishing choice of this design vs. earlier drafts: a bare literal is neither a
replacement (the v1 reading) nor an append (the discarded alt-v2 reading) — it is a **`seed`** —
porous, sealing nothing. The three value-setting ops separate cleanly by what they seal: `seed`
seals nothing, `reset` seals below, `restrict` seals above.

## 2. The uniform cell model

**Layers and authority.** Default sources form a fixed precedence ladder — the **layer** order
(total): `schema ‹ plugin ‹ settings ‹ project ‹ init ‹ config`. At a scalar cell, a whole layer
dominates the ones below it, and a container cell folds the points of every layer (the per-type
algebras below). Within the plugin layer, **authority** is the partial order of the
plugin-dependency (reachability) graph: a plugin's defaults outrank those of the plugins it depends
on. A **contributor** is the owning component that ships the defaults (the jar / project artifact),
not a file or block; a **rule** is one quoted defaults entry (a `Head { … }` element of a
`[default]` list, `docs/specs/defaults-as-typed-data.md` §3.1); a **contribution point** is
`(contributor, rule)`, carrying its layer, authority position, and **specificity rank**. Specificity
is *intra-contributor only* — a source
ranks its own competing rules (`trait ‹ intersection ‹ record/extension ‹ root`), but a
same-specificity tie between *different* contributors stays a conflict rather than being broken by
source order (which would violate XDL's order-irrelevance invariant). Two rules of one contributor
at one rank that disagree conflict too, since rank is then the tie and only source order would be
left to break it (§12.6). Config values and non-rule contributors rank most-specific.

**Cells** are keyed *(scope-key, property-path)* — the **scope-key** identifies a schema scope (a
root / record / extension), the **property-path** the property within it. One instance property
may match several scope-key cells (e.g. via the trait scopes an extension targets); it folds the
union of their descriptors (the **fan-out**). Rank ORDERS the fold; it never selects a sole winner.

**Fold order**: lexicographic — layer (total), authority (partial, within the plugin layer),
then specificity rank within one contributor. Points the order cannot separate are *incomparable*
and go through the §5.4 / §6.4 conflict taxonomy. Two keys refine this order. Within one
contributor, a rule whose path names more of the enclosing context is above a rule of a shorter
path, whatever their ranks (§7.2). And where layer and authority leave two points unordered, a
written point is above an inherited one, within one contributor before path length and rank
(`docs/specs/presets-spec.md` §17.2).

**Per-type algebras** at every cell:

| Cell type | Algebra | Config's role |
|---|---|---|
| scalar / union / refinement leaf | replace (baseline semantics) | explicit wins (baseline semantics) |
| `[T]` | list algebra (§5) | one more contribution point, top of the priority order; bare = `seed` |
| `[K: V]` | map algebra (§6): key-set composition + per-key value recursing by V's algebra | one more contribution point, top of the priority order; bare = `seed` |
| record / extension | pointwise recursion, config included (AP2); extension adds monotonic activation (§7) | one more contributor of leaf cells |

**Coherence property**: for **scalar, union, and refinement** cells this model reproduces the
shipped **M1** resolution exactly (the replace algebra under the same lexicographic order). *M1* is
the currently-shipped defaults baseline: monomorphic and whole-value — a default supplies a complete
value that replaces the whole cell (no per-element or deep composition), and a nested-record default
is complete (missing-required still enforced), not a partial merge. **Container and record cells
intentionally diverge** — containers fold across layers and from config, records merge pointwise
(§10). The golden scenarios of the baseline lock leaf parity, and new goldens lock every
divergence.

**Poison and diagnostics.** A conflict the algebra cannot resolve **poisons** the cell (or key).
Poison is carried as *data*, not raised eagerly, and never falls through to a lower layer's value.
The **poisoned-cell set** is **computed once**, when the composition builds the defaults
environment, independent of any configuration. That build raises no R-class error, since R-class is
the registry build's (`docs/specs/defaults-as-typed-data.md` §0). It reports C-class errors at the
rules, and the W-class warning below for each poison. Each poisoned cell is **reported per
instance** during evaluation (the per-project, multi-error phase, **C-class**). A poisoned cell
raises a hard error only when a final instance **materializes** it — i.e. when the projected
effective definition actually reaches that cell (the cell is present, regardless of optionality; an
available-but-poisoned default hard-errors when reached). A **scalar** poison is dissolved by
config, by a higher layer, or by a downstream **witness** — a comparable, dominating contribution
that overrides the conflicting pair and so determines the value. **Composition cells do not get the
witness escape**: a poisoned list/map cell escapes only through its own mechanisms (§5.4 / §6.4 —
a higher `reset`, an authority edge, or, for a poisoned map-key *value*, that value type's own
escapes). Independently, every poisoned cell emits one **unconditional assembly warning** (the
**W-class** phase — the only signal for a poison no instance ever reaches; self-clearing once
resolved) that **names its contributors**. Where a presentational
order over contributors is needed it is a single canonical total order over **contributor identity**
(by owning-component coordinate) — a tiebreak only, never a resolution (§12.7: `remove`'s reachability
is computed directly on the fold's own partial order, precisely so that a tiebreak used to linearize
the fold for presentation can never *also* decide which contributions a `remove` reaches).

The code does not meet two of these rules today, and §6.4 states a third case of the warning. First,
a preset invoked over a poisoned scalar or union cell replaces the poison whatever the cell's layer,
since the cell carries no layer (`docs/specs/presets-spec.md` §6.3). An init-layer poison then falls
through to the value of a preset that a project invokes, with no error, while a clean init-layer
cell stays. The two constructions of `PoisonedCell` in `DefaultsEngine`, in `unionPoison` and
`resolveScalarCell`, mark it with a `TODO`. Second, two poisoned cells whose scopes share a kind and
a simple name, such as the roots `a.App` and `b.App`, get one warning between them when the same
rules poison both. A warning names its scope by kind and simple name, so the two warnings are equal,
and the composition keeps one. `run` in `DefaultsEngine` marks it with a `TODO`.

**Where the algebra lives**: the single-step op application — the list/map fold, seed selection,
window clamping, directional removal, element-provenance tagging, sidecar bookkeeping — is a pure
function in `:xdl-eval` (it is the value semantics of the ops, needed for the environment-free case);
`:xdl-defaults` owns every composition DECISION (grouping, comparability, poison, ordering, W
surfacing). The dependency direction is fixed: `:xdl-defaults` depends on `:xdl-eval`, which stays minimal
(config-or-schema-default plus a `DefaultsEnvironment` query) and never the reverse.

## 3. Schema surface: none

No new types, no grammar, no registry rules. Container schema-defaults remain unsupported
(scalar-only literal grammar, §11); the container fold base is the empty container; a future
schema-default slots in as the unique bottom `seed` point. `[default]` slots and the closure rule
(defined in §9, §13) are untouched, so the extraction/confluence argument (§9) holds verbatim.

## 4. Configuration surface (`:xdl-data`) — zero grammar change

At any container-typed position — config body or quoted rule body — dispatch by declared type +
value node kind (all kinds enumerated):

| Value node | At `[T]` | At `[K: V]` |
|---|---|---|
| list literal `[ … ]` | **`{ seed [ … ] }`** (bare seed) | C-error (not a map), incl. `[]` |
| map literal `[ k: v … ]` / `[:]` | C-error (not a list) | **`{ seed [ k: v … ] }`** (bare seed) |
| block `{ … }` | **op record**: `seed`, `prepend`, `append`, `remove`, `reset`, `restrict` | **op record**: `seed`, `put`, `sort`, `remove`, `reset`, `restrict` |
| typed record `Name { … }`, primitive, symbol | located C-error naming the accepted forms | same |

Op-record rules:

- **One seed-setting op maximum.** `seed` / `reset` / `restrict` all set the seed; combining two of them
  in one descriptor is a located C-error ("`seed` / `reset` / `restrict` all set the value —
  choose one"). Each may combine freely with `prepend` / `append` / `remove` (list) or `put` /
  `sort` / `remove` (map). *(Decided; §12.1.)*
- **A map descriptor's own seed and `put` may not both mention one key.**
  `v { seed [k: 1] put [k: 2] }` — one op record whose seed-setting payload and whose `put` payload
  both name key `k` (full V-EQ on keys) — is a located C-error ("a key may appear in only one of
  them"), joining the seed-exclusivity error above as an abandoned-edit shape rather than intent.
  Cross-*level* seed-vs-`put` on one key (different contributors/rules composing the same cell) is
  UNCHANGED — it stays legal and composes exactly as §6.1 step 3 describes. *(Decided; §12.9.)*
- **A descriptor's own ordering ops may not contradict themselves.** Order edges from one op
  record's own payloads — a `seed`/`put` key sequence and a `sort` (or two `sort`s) — that together
  form a cycle, e.g. `v { put [a, b] sort [b, a] }` or `v { seed [a, b] sort [b, a] }` (a<b and b<a
  from one point) — is a located C-error at that descriptor ("ordering ops contradict: "b" before
  "a" and "a" before "b" in one block"), the ordering twin of the seed-vs-`put` rule above: a
  contradiction written in one place is an author bug, reported immediately. A cycle formed by
  *different* contributors is instead the cross-contributor order conflict of §6.1 step 5 / §6.4
  (poison, not a located descriptor error). *(Decided; see `map-ordering-spec.md`.)*
  The code does not meet this today for a key sequence that contradicts itself when the op record
  has no other sequence. It joins the `sort`s of one op record into one key sequence, and its
  `put`s too, and checks a sequence only beside another one. So neither
  `v { sort [a, b] sort [b, a] }` nor `v { sort [b, a, b] }` is reported, while the same `sort`s
  beside a `put` of two other keys are. `mapOpSelfContradiction` in `EvaluatorImpl` marks it with a
  `TODO`.
- **Payload typing**: list ops (`seed`/`prepend`/`append`/`remove`/`reset`/`restrict`) take `[T]`
  literals; map `seed`/`put`/`reset`/`restrict` take `[K: V]` literals (`[:]` allowed — the
  explicit empty map); map `remove` **and `sort`** take a **list of key literals** in the key's
  ordinary literal form (bare identifiers are not legal there, as in any list) — `sort` names keys
  only, never values.
- **Nested values recurse.** A container-typed value inside a `put` (or a nested literal) is itself
  dispatched by this table against *its* declared type: at `[K: [T]]`, `put [k: [ … ]]` seeds `k`'s
  list (`seed`) and `put [k: { append … }]` is a list op on `k`'s value (§6 recursion). A
  record-typed value recurses instead via §7's deep-merge.
- **Unknown op** → located C-error; the did-you-mean set includes the other container's
  vocabulary (`append`↔`put`; `sort` is map-only).
- **The empty-seed trap** (revised from the earlier empty-literal identity rule). Under AP4 `[]` /
  `[:]` is `seed []` / `seed [:]` — an **empty seed**, which *does* win the seed if it is the
  highest-priority seed-setter, but does **not** discard sticky `prepend`/`append`/`put`
  contributions from other levels. Because `[]` reads like "empty this value" to the naive eye,
  a bare `[]` / `[:]` whose composed result is **non-empty** (sticky ops survive the empty seed)
  earns a located **`W-COMPOSE-NONEMPTY-EMPTY-SEED`**: *"`[]` sets an empty seed but N
  contributed element(s) remain — write `{ reset [] }` to empty the value."* `{ reset [] }` /
  `{ reset [:] }` is the idiomatic explicit emptying (it floors away everything below). The
  warning fires only when composed defaults actually apply (a non-empty environment), so it is
  truthful everywhere and the AD6 pass-1 roots are exempt by construction. The empty block `{ }`
  stays a C-error (an abandoned edit, not intent).
- **Config-side delivery**: `EvaluationResult` carries a per-instance warnings stream
  (`warnings: List<EvalWarning>`), used by this warning and future per-instance W-class
  diagnostics. Rule-side warnings surface at environment build through
  `DefaultsEnvironment.warnings`.
- **Own-removes-first**: within one descriptor, `remove` is applied before the descriptor's own
  additions, and — because `remove` reaches strictly below — this repositions a below-contributed
  element to the descriptor's own level (the reposition/dedupe idiom).

## 5. The list algebra

### 5.1 Fold

Let the contribution points on a cell be totally ordered `c₁ ‹ … ‹ cₙ` (low→high priority) after
the §5.4 commutation reductions; a point's **level** is its position in this order (its priority —
"below" / "above" mean lower / higher priority). The fold builds the value over an effective
**window**, composing three **planes** — the seed, the prepends, and the appends (each op family
carries one plane) — then applying removes:

1. **Window.** Every `reset` **floors** exactly the points **strictly below** it and every `restrict`
   **clips** exactly the points **strictly above** it, in the fold's own partial order (layer /
   authority / same-contributor specificity rank) — §12.7's relation, applied to the seal ops (§12.13)
   — never the presentational total order §2's commutation reductions linearize the window into for
   display. If a `restrict` **reaches** another `restrict` whose payload is not written-V-EQ-equal to
   its own (§5.2), the cell is **poisoned** (competing permanence claims, §5.4 XC8) — a lock above the
   lock is a *contradicting claim*, not silently unobserved data; this check is made **first** — when a
   `reset` also reaches a `restrict` (an XC9 window inversion) on the SAME input, XC8's more specific
   diagnosis wins (§12.8). Otherwise, if any `reset` reaches a `restrict`, the cell is **poisoned**
   (reset-above-restrict, §5.4 XC9). Otherwise the *effective window* is every point that no `reset`
   floored and no `restrict` clipped — a point the order leaves **incomparable** to a seal is reached
   by neither and stays in the window (§12.13). Floored and clipped points are **unobserved**.
2. **Seed.** `seed` = the payload `E` of the highest-priority seed-setting point (`seed` / `reset` /
   `restrict`) in the window; `[]` if the window has none.
3. **Prepends / appends.** `P` = every windowed point's `prepend` payloads concatenated,
   highest-priority **frontmost**. `A` = every windowed point's `append` payloads concatenated,
   highest-priority **backmost**.
4. **Assemble** `P ++ seed ++ A`, tagging every element with its origin point.
5. **Removes.** For each windowed point `c` carrying `remove R`, drop from the assembly every
   element whose origin point is **strictly below `c` in the fold's own partial order** (layer /
   authority / same-contributor specificity rank, §12.7) and written-V-EQ-matches a member of `R`
   (§5.2). An origin point **incomparable** to `c` is *not reached* — "below" names a position in the
   genuine partial order, never the presentational total order §2's commutation reductions linearize
   the window into for display; a `remove` whose target is contributed only by an incomparable point
   is a deterministic no-op regardless of how that point happens to be printed relative to `c`. The
   no-op check is **per payload value**, not per descriptor: any member of `R` reaching no element →
   `W-COMPOSE-NOOP-REMOVE` (defaults-side) for that value alone — a `remove` list that partially hits
   still drops the hits and warns only for the misses it made (§5.3's worked example). The code
   does not meet this today for a `remove` in a nested fold, that of the list value of a map key or
   of a list leaf of a map key's record value. Only the `remove`s of the cell's own fold warn.
   `resolveMapCell` in `DefaultsEngine` marks it with a `TODO`. A `remove` in a named preset is not
   reported, here or where the preset is invoked: it means remove-if-present (presets-spec §6.4).
   The effective definition records a `remove` that drops nothing (§8).

The result carries per-element provenance (origin + op) and a `removed:` sidecar (dropped element
+ who removed it + who added it).

**The configuration's own ops.** The configuration's descriptor is the top point of the fold (§2).
Like any point, it does not reach its own contributions. Its `remove` strikes only what lies below
it (§0, §4), and its `reset` and `restrict` exclude only other points (step 1). So
`items { reset ["x"] append ["y"] }` projects `["x", "y"]` over rules with no `restrict` written
in them (§5.4, XC9), and the same holds for a map and for a nested value. `containerReaches` in
`ContainerProjection.kt` gives the configuration this reach.

### 5.2 V-EQ

The shipped value-key, promoted to the normative value equality: union elements compare by
(resolved branch, payload); map values compare order-insensitively. It backs removal matching and
agreement. Contributor identity (§2) never enters value equality, and neither does source location —
two contributors authoring the same logical payload at different offsets compare equal.

V-EQ has **two plane-specific readings**, and every citation below names which one it means:

- **Full V-EQ** — full structural identity, schema-defaulted leaves included. Governs map **keys**,
  scalar cells, union whole-values, and a map value's scalar leaves.
- **Written V-EQ** (the **list plane**) — identical to full V-EQ except that every record reached at
  any depth drops its **schema-defaulted** properties before comparing, so an element's identity is
  the leaves its contributor actually **wrote**. This is the reading for every list-plane decision
  (`remove` matching, XC1 agreement, the seed/prepend/append/`restrict` payload comparisons) — at
  top level *and* for a nested list inside a `[K: [V]]` map value, which is the list plane wherever
  it occurs.

The list plane differs because a schema default is a projection-time terminal fallback, never a
mention, and so cannot enter identity. Under full V-EQ it would: with `port: Int = 8080`, one
contributor's `append [{name "x" port 8080}]` and another's `append [{name "x"}]` agree, but
retyping the schema to `port: Int = 9090` — an edit about neither contributor — poisons them
instead, and the removal twin fails silently (an unrelated default edit flips whether a `remove`
matches, i.e. changes list **length**). Only *schema* defaults are dropped: a leaf written in a
rule, such as `p` in `R { p 1 }`, is a mention and is retained. The per-leaf planes (map values,
record fields) already compare written leaves only; this reading makes the list plane stop being
the exception.

**The equality of a compound map value is open.** This section does not define when two map values
that are a list, a map or a record are equal. That equality decides the agreement of two map
payloads, and so whether two `restrict`s collide (XC8, XM5). The code compares them by
`mapValueEquals` and `sameFullDescriptor` in `DescriptorEquality.kt`. The ops of a nested list,
and the `removeKeys` of a nested map, compare in order and with their counts. A record value
compares by its set of written leaves, and not by its type. The reference fold of the tests
(`ReferenceContainerFold`) reads `removeKeys` as a set, compares a record's type, and compares no
payload size. Of these differences, only the order of `removeKeys` is reachable from a valid
document. For example, `restrict [k: { remove ["a", "b"] }]` and
`restrict [k: { remove ["b", "a"] }]` collide in the code and agree in the reference fold. Which
equality is intended is an open question.

### 5.3 Worked example (normative)

```
schema:                       c: [String]                                     (seed = [])
plugin A (authority: base):   c { prepend ["1", "2"] append ["max"] }
plugin B (depends on A):       c { remove ["max", "one"] }
settings:                      c { prepend ["one"] append ["3"] }
project config:                c { remove ["1"] prepend ["zero"] append ["four"] }

planes over the window (no reset/restrict → window = all points; seed = []):
  prepends (high→low, frontmost first):  zero(project) · one(settings) · 1,2(plugin A)
  appends  (low→high, backmost last):    max(plugin A) · 3(settings) · four(project)
  assembled:  ["zero","one","1","2","max","3","four"]

directional removes:
  plugin B remove ["max","one"]:  "max" is below B (plugin A) → dropped;
                                  "one" is settings, ABOVE B → not reached (a no-op remove → W)
  project  remove ["1"]:          "1" is below project (plugin A) → dropped

result: c == ["zero", "one", "2", "3", "four"]
removed: "max" (removed by plugin B; added by plugin A)
         "1"   (removed by project config; added by plugin A)
```

To OWN the value outright, `c { reset ["x"] }` is written in the config → the result is exactly
`["x"]` and every contribution below is unobserved. To PIN it from a lower level so nothing above
can change it, a contributor writes `c { restrict ["x"] }`.

### 5.4 List conflict taxonomy (exhaustive)

The fold order sequences comparable points; **incomparable** pairs (no layer, authority, or
same-contributor rank order between them — i.e. same-layer cross-contributor pairs with no
authority edge, whose ranks are irrelevant since rank never compares across contributors (§2), and
a contributor's own same-rank ties) pass through this table. Only
**same-plane** (both on one op family — two seeds, two prepends, or two appends) **order-sensitive**
pairs poison. **Two rows also govern COMPARABLE pairs** — XC8 (`restrict` vs a *higher* `restrict`)
and XC9 (`reset` *above* a `restrict`): each names an explicit relative position, so being ordered is
the row's *premise*, not a bar to it. In every other row, comparable means the higher point simply
wins.

| row | Incomparable pair | Outcome |
|---|---|---|
| XC0 | either descriptor is the identity (empty payload) | no interaction |
| XC1 | any pair with **written-V-EQ-equal** payloads (§5.2) / same seed | **agree** — one instance stands (silent when the pair spans two contributors: convergence, §12.6) |
| XC1r | XC1 where both points are **one contributor's own same-rank** rules | **agree** — one instance stands, plus `W-DEFAULT-REDUNDANT` on the later one (§12.6) |
| XC2 | `prepend` vs `append` | **commute** — fixed opposite ends, never contend |
| XC3 | `remove` vs anything | **commute** — set-filter, directional; an incomparable pair is unreachable **by definition** of the fold's partial order (never merely "below" in a printed position — §12.7), so the outcome is a deterministic no-op rather than a same-level-sibling special case |
| XC4 | `seed` vs `seed`, different payload | **poison the cell** — no way to pick the seed |
| XC5 | `prepend` vs `prepend` | **poison the cell** — outward order undefined |
| XC6 | `append` vs `append` | **poison the cell** — outward order undefined |
| XC7 | `reset` vs `reset`, different `E` | **poison the cell** — no highest |
| XC8 | `restrict` vs a **higher** `restrict`, different `E` (comparable **or** incomparable) | **poison the cell** — competing permanence claims: the lower lock forbids everything above it, the higher lock, which sits above it, asserts otherwise. Contrast two `reset`s, which **nest** — the higher discards the lower's whole region, so the lower claim is subsumed, not contradicted |
| XC9 | `reset` **above** a `restrict`, different `E` | **poison the cell** — the floor discards the lock, the lock forbids the floor; each targets the other. Incomparable pair: §12.13 |

Clean seal resolutions (NOT conflicts): multiple `reset`s → highest wins (they **nest**); a
`restrict` **above** a `reset` → `restrict` wins on priority; a single `restrict` → wins its region.
There is deliberately **no** `reset`-dual for multiple `restrict`s — two differing locks contradict
rather than nest (XC8). **Agreement exempts** every poison row (XC4–XC9) when the payloads are
written-V-EQ-equal (XC1).

Whether agreement exempts a comparable XC9 pair is open. The code poisons a `reset` that reaches a
`restrict` whatever their payloads, for lists and maps (`sealWindowOf` in `ContainerFold.kt`). That
is how §5.1 step 1, §6.1 step 1 and §12.13 read. The XC9 row and the exemption above require
different payloads. §12.13 settles the incomparable pair, whose equal payloads compose.

> **The sharp edge (accepted, by design).** Two uncoordinated plugins that both `append` to one
> list are incomparable and same-plane → **XC6 poison** (the fold has no order to place them in).
> This is intentional: order-sensitive lists have no correct silent merge. The escapes are (1) a
> `reset` at a strictly higher point (including config), which makes the poison unobserved; (2) an
> authority edge that orders the pair; (3) one contributor using `prepend` (XC2 commutes). Maps
> sidestep it entirely (disjoint keys never contend, §6). A future **Set-like container** for
> genuinely order-insensitive collections is the principled home for "just union these" and is
> **out of scope** here (§11). The poison diagnostic names exactly the escapes.

**Escapes from a cell poison** (XC4–XC7): a `reset` at a strictly higher point restarts above it;
an authority edge makes a cross-contributor pair comparable; a differentiating rank makes a
contributor's OWN same-rank tie comparable (rank never compares across contributors, §2); and for
two prepends or two appends (XC5, XC6), moving one side to the opposite plane makes the pair
commute (XC2). These are the ONLY escapes and the diagnostic names exactly them, as tokens too
(§14).

The code does not meet the last sentence today in two ways. The detail of a tie between two rules
of one contributor names only a different rank. Yet a `reset` at a strictly higher point dissolves
the tie too, and the opposite plane dissolves a tie of prepends or appends. `detailFor` in
`ContainerCellComposer` marks it with a `TODO`. And the error at the use of a poisoned list or map
cell ends with the advice to set the value explicitly, which is not an escape, since a value of the
configuration that is not a `reset` dissolves no such poison. `containerPoisonError` in
`EvaluatorImpl` marks it with a `TODO`.
Under two incomparable `append`s to `tags`, the configuration's `tags ["z"]` keeps the error, and
`tags { reset ["z"] }` clears it.

**XC8's comparable case and XC9 have none of these.** The pair is already ordered, so an authority
edge or a differentiating rank is what *created* the collision rather than a cure for it, and a
higher `reset` converts the situation into an XC9 window inversion instead of dissolving it. Their
only resolutions are structural — drop one of the two ops, make the payloads agree, or change which
one ends up on top — and their diagnostics say exactly that, naming no escape that does not apply.

The code does not meet the last clause today. The error of a window inversion (XC9, and its map form
XM5) ends with the advice to set the value explicitly. When the configuration's own descriptor makes
the inversion at a top-level cell, nothing written in the configuration resolves it, a `reset`
included. `containerWindowInversionError` and `poisonAdvice` in `EvaluatorImpl` mark it with a
`TODO`. The error at the use of a comparable XC8 or XC9 pair that the composition found among the
rules ends with the same advice, where the code lets only a `reset` of the configuration floor such
a pair (below). `containerPoisonError` marks it with a `TODO`. The error of a comparable XC8 pair at
a list leaf of a map value ends with that advice too, through `poisonAdvice`, although its detail
says that neither a `reset` nor an authority edge dissolves it. `poisonAdvice` marks it with a
`TODO` too.

A `reset` of the configuration meets these rows differently by depth. At a top-level cell, a
configuration `reset` above one `restrict` of a rule is the XC9 error above. At the value of a map
key, or at a leaf of a merged record, the same `reset` floors the rule with no error. There the
projection folds the configuration's `reset` alone whenever the nested fold is poisoned
(`configResetDescriptor` in `ContainerProjection.kt`). At the top level, it does so only for a
poison that the composition found among the rules. The outcome then depends on depth, against
§6.4, and the `TODO` of `configResetDescriptor` marks it. Beside it, the question whether a
configuration `reset` may floor a comparable XC8 or XC9 between two rules is open. This section
says that no `reset` dissolves them, while the code floors them at either depth. A golden of
`:xdl-defaults` pins it for an XC8 pair at a leaf (`composition-nested-poison-materialization.yaml`).

The witness-based dissolution that rescues a scalar poison (§2) is not an escape for composition
cells.

## 6. The map algebra

A map cell composes on **two levels**: the **key-set** (which keys are present — from `put` /
`remove` / the seed, directional as in §5) and, per present key, its **value-cell**, which composes
**recursively by the value type** — scalar → replace, `[T]` → §5, `[K2: V2]` → this algebra again,
record → §7 (deep-merge). `put` is the sole additive op at the key-set level, and `sort` the sole
ordering-only op (maps have no prepend/append *op* — **entry order is semantic**, composed over an
insertion-order default by the ordering-constraint merge of §6.1 step 5: every **multi-key** map
payload (the winning `seed`, a `put`, a `reset`/`restrict` payload) carries all-pairs transitive
ordering over its keys, and `sort` adds ordering without contributing a key, see
`map-ordering-spec.md` — **implemented** in `ContainerFold.foldMap`); a key's *value* is
dispatched by §4 like any container-typed position, so `put [k: [ … ]]` seeds `k`'s value (`seed`)
while `put [k: { append … }]` is an op on it. The recursion needs *identity*: map values (key) and
record fields (name) have it, so they compose; list elements (matched only by written V-EQ) do not, so
`[K: R]` values deep-merge but `[R]` elements never do.

### 6.1 Fold

1. **Window** — identical to §5.1 (XC8's competing-`restrict` payload check made first, then
   reset-above-restrict → cell poison, §12.8), with the competing-`restrict` payload check comparing
   map payloads by full V-EQ on keys and per-plane V-EQ on values (§5.2), where §5.1 compares list
   elements by written V-EQ.
2. **Seed** — the map payload of the highest-priority seed-setting point (`seed` / `reset` /
   `restrict`) in the window; `[:]` if none.
3. **Entries** — the windowed `put`s (and the seed) contribute the **key-set**: a key `k` is present
   if any windowed contribution mentions it and no directional `remove` above them drops it. For each
   present key, its **value-cell** folds **recursively by `k`'s declared value type**: gather every
   windowed contribution's value at `k` (each level contributes at most one mention per key — a
   descriptor's own seed and `put` may not both mention the same key, §4/§12.9) and compose them by
   that type's algebra — scalar → replace (the highest-priority value wins); `[T]` → §5; `[K2: V2]` →
   §6.1 recursively; record → §7. Disjoint keys never conflict. The code does not meet the rule of one
   mention per key for two `put`s of one key in one op record: it accepts both and keeps the
   first value (the second `TODO` of `parseMapOpRecord` in `EvaluatorImpl.kt`). The composition
   reads the second value of such a key, so it can poison a value that the fold drops.
   `descriptorImage` in `ContainerCellComposer` marks it with a `TODO`.
4. **Removes** — `remove [keys]` drops keys whose contributing point is **strictly below `remove`'s
   point in the fold's own partial order** (layer / authority / same-contributor specificity rank,
   §12.7 — never the presentational linearization §6.1 step 5 produces for display), matched by
   **full** V-EQ (§5.2; keys are primitives, so the written reading would coincide anyway). An
   incomparable origin is not reached; the removal is a deterministic no-op. A `remove` key of a
   rule that drops nothing earns `W-COMPOSE-NOOP-REMOVE`, with the deviation for a nested fold, as
   in §5.1.
5. **Entry order** — **semantic**, deterministic, **contractual** (**IMPLEMENTED** in
   `ContainerFold.foldMap`; the contract and worked examples are `map-ordering-spec.md`). Each surviving key is
   a node. Edges are **"x before y"**, each **all-pairs transitive** over a key sequence — the
   *transitive* order of the sequence, not only adjacent pairs (all-pairs is load-bearing:
   adjacent-only would lose a contributor's `a<c` once an intermediate `b` is struck by a higher
   `remove`, letting a later `c<a` flip them). They come from **every multi-key map payload** in its
   written key order — the **winning `seed`**, each surviving **`put`**, and a `reset`/`restrict`
   payload — and from each **`sort`** op (ordering-only — an edge to a key **absent** from the final
   key-set is dropped, and a `sort` of a rule naming a key **no** contribution put earns a W-class
   no-op warning, the `remove` no-op twin). A **single-key** payload contributes no edge (it feeds
   insertion order only). Which writes count as a put for that warning is an open question. The code
   warns for a key written only in a losing seed or in a sealed-away contribution, and does not warn
   of a `sort` in a nested fold (`docs/specs/map-ordering-spec.md` §1).

   **Only contributions that reach the key-set contribute edges — no ghost order.** Edges are read
   from the same contributions the key-set/value fold uses (step 3): the winning seed, the surviving
   `put`s, and the window's `sort`s. A **losing** seed-setting op (one a higher `seed`/`reset`/
   `restrict` beat — it contributes no keys per step 3) and any contribution a `reset`/`restrict`
   **sealed away** contribute **no** edges, even for a key present via some other contribution; an
   edge whose endpoint was struck by `remove` or is otherwise absent is dropped. So overwriting a
   map's value also overwrites its order — an overwritten seed's sequence cannot linger as a phantom
   constraint (`map-ordering-spec.md` §2 Case E). Two **comparable** contributors whose
   orders agree reinforce; two **incomparable** ones whose orders contradict poison (XM6) — so two
   incomparable bare seeds with the same keys in opposite orders poison on order even though their
   values agree (XM1).

   The code does not meet the rule of a losing seed today. Every seed-setting op of the window other
   than the winning one gives the order edges of its keys that the folded map holds. With these
   edges, the order of a seed incomparable to the winner counts. A seed that a higher seed-setting op
   beats gives its edges too, and they merge as any other edge. They can reorder the map, or make an
   order conflict with the edge of an incomparable contributor. The warning of that conflict then
   names the contributor whose seed lost. `foldMap` in `ContainerFold.kt` marks it with a `TODO`.

   **Accumulate edges in descending fold priority** (the §2 contributor order — layer-major,
   authority-topological, specificity rank — taken **highest-first**; within one contributor, its
   own source order). An edge that would form a **cycle** with the edges already accepted is
   resolved by the fold's partial order over the conflicting points — the direct analogue of XM3's
   per-key value conflict applied to "which key comes first":
   - if the arriving edge is **strictly lower** than the accepted edge(s) it contradicts (ordered by
     *any* axis — layer, authority, or same-contributor rank), it is **dropped** — a lower-priority
     ordering never overrides a higher-priority one (cross-layer "higher wins");
   - if it contradicts an **incomparable** edge (points the partial order cannot separate — same
     layer, no authority/dependency edge, different contributors), the cell's **order is poisoned**
     (§6.4 XM6): a W-class compose warning at assembly, and a located error if the instance
     materializes the map, naming the conflicting orders and the resolution (remove the conflict in
     the layer, or pin the order in a higher layer). A cycle formed by one contributor's **own** ops
     is instead a located descriptor C-error (§4), never this poison.

   Which bullet applies to a cycle through both a strictly higher edge and an incomparable one is an
   open question. The code poisons such a cycle (`map-ordering-spec.md` §1).

   Linearize the accepted (acyclic) edge set by **Kahn's algorithm, breaking ready-set ties by
   insertion order** — the order each surviving key is **first mentioned scanning contributions
   low→high** (base layers first; within one contributor, its written order). Consequences: the
   highest-priority contributor's relative order is always honored (config over defaults); a
   lower-priority order survives wherever it does not conflict; a key no surviving edge pins lands at
   its **insertion position**, which is now **contractual** (replacing the earlier design's
   non-contractual unordered slot). Note this governs only *presentation*; a `remove`'s reach is the
   fold's **partial** order (step 4), never this linearization.

### 6.2 Keys

Key literals follow the declared key type everywhere; a bare identifier is legal only at map-literal
key position, where it reads as a `String` key.

Two rules narrow and widen the two halves of that sentence, without touching anything this section
decides:

- **The key TYPE is limited** to a primitive or a refinement of one (`docs/specs/map-key-types.md`
  §1). So every key this algebra composes carries primitive value semantics, and full V-EQ over keys
  is a comparison of primitive values. The fold and the composition compare keys by `valueKey`,
  which lifting the limit leaves as it is (`docs/specs/map-key-types.md` §6).
- **The configuration GRAMMAR constrains nothing** — a `.xdl` map key is a bare identifier or any
  value `parseValue` accepts, at every entry position (`docs/specs/map-key-types.md` §5). Which keys
  a map accepts is entirely the type question above, reported as a located `type mismatch` at the
  key, and a composed map literal the effective view renders is therefore always re-readable by the
  parser.

### 6.3 Worked example (normative)

Contributors low→high: `com.acme.core` ‹ `com.example.conventions` (depends on core) ‹ settings ‹
config.

```
schema:                    v: [String: String]                              (seed = [:])
com.acme.core (plugin):    v [groovy: "3.0", kotlin: "1.9", scala: "2.13"]   (bare = seed op)
com.example.conventions    v { put [groovy: "4.0"] remove ["scala", "junit"] }
  (plugin, depends):
settings.gradle.xdl:      v { put [junit: "5.10"] }
config:                    v { put [kotlin: "2.0"] }

seed = com.acme.core's seed op {groovy:"3.0", kotlin:"1.9", scala:"2.13"}   (highest seed/reset/restrict)

per-key (highest-priority put wins):
  groovy: core "3.0" → conventions "4.0"   →  "4.0"
  kotlin: core "1.9" → config "2.0"         →  "2.0"
  scala:  core "2.13" (seed only)
  junit:  settings "5.10"

directional removes (drop keys contributed strictly below the remove's level):
  conventions remove ["scala", "junit"]:
    scala → contributed by core (below)       → dropped
    junit → settings is ABOVE conventions     → nothing below → NO-OP (W-COMPOSE-NOOP-REMOVE)

result:  v == {groovy: "4.0", kotlin: "2.0", junit: "5.10"}   (brace listing is value resolution, NOT entry order)
removed: scala (removed by com.example.conventions; added by com.acme.core)
```

The brace listing above shows *which value each key resolves to*, not entry order; the presentational
order is the step-5 merge. Here the only order edges come from `core`'s multi-key seed
`groovy < kotlin < scala`; `conventions`, `settings` and `config` all use single-key `put`s (no
edges). `scala` is removed, so its edges drop, leaving `groovy < kotlin`; `junit` is unconstrained
and lands by insertion order (first-mentioned after `kotlin`), yielding `groovy, kotlin, junit` —
the seed's order and insertion order agree here, so there is no conflict. For a worked case where a
higher-priority `put`/`sort`/seed overrides a lower one, and the incomparable-conflict error, see
`map-ordering-spec.md` §2.

The `junit` no-op is the map twin of §5.3's `remove ["one"]`: a `remove` reaches only strictly
below, so `conventions` cannot remove a key `settings` has not yet put. The map-specific asymmetry
— what maps buy over lists — shows between **incomparable** plugins (same layer, no authority
edge), per key:

```
X: v { put [a: 1] }   Y: v { put [b: 2] }   → {a:1, b:2}   XM2 disjoint — commute (two list appends would poison)
X: v { put [a: 1] }   Y: v { put [a: 1] }   → a: 1         XM1 agree → "a: 1 (X, plugin; also Y, plugin)"
X: v { put [a: 1] }   Y: v { put [a: 2] }   → a poisoned   XM3 → "a: (poisoned: X = 1 vs Y = 2)"; rest composes
X: v { put [a:1, b:2] } Y: v { put [b:2, a:1] } → values agree; ORDER poisoned   XM6 (X: a<b, Y: b<a, incomparable)
X: v [a:1, b:2]         Y: v [b:2, a:1]         → values agree; ORDER poisoned   XM6 (bare seeds carry order too)
```

### 6.4 Map conflict taxonomy (exhaustive)

| row | Case | Outcome |
|---|---|---|
| XM0 | identity descriptor | no interaction |
| XM1 | any pair with V-EQ-equal payloads — keys and scalar values by full V-EQ, a nested `[V]` value by written V-EQ (§5.2) | **agree on value** (silent when the pair spans two contributors: convergence, §12.6). **Value agreement does not exempt an entry-order conflict** — see XM6; two contributors with equal payloads but contradicting key *sequences* agree here yet still meet XM6 on order |
| XM1r | XM1 where both points are **one contributor's own same-rank** rules | **agree**, plus `W-DEFAULT-REDUNDANT` on the later one (§12.6) |
| XM2 | disjoint keys | **commute** — unrelated plugins accumulate safely |
| XM3 | same-key `put`s whose values conflict | **poison the exact conflicting LEAF** of that key's value — recurse by the value type: scalar → poison; `[T]` → the §5.4 list rule at that leaf; nested `[K2:V2]` → recurse per shared sub-key; record → recurse per shared leaf (§7). Every SIBLING leaf/sub-key AND the rest of the map still composes |
| XM4 | `seed` vs `seed`, different payload | **poison the cell** |
| XM5 | seal conflicts (`reset`/`reset` differ; `restrict`/higher-`restrict` differ, comparable **or** incomparable; `reset`-above-`restrict`) | **poison the cell** — as §5.4 XC7–XC9, escapes included: XC8's comparable case and XC9 have none. Incomparable `reset`/`restrict` pair: §12.13 |
| XM6 | **entry-order conflict**: two order edges from **incomparable** points (same layer, no authority edge, different contributors) that contradict (a cycle the partial order cannot break), the edges coming from any multi-key payload (`seed`/`put`/`reset`/`restrict`) or a `sort` — see §6.1 step 5 | **poison the cell's ORDER** (values still fold) — W-class compose warning at assembly, located materialization error naming the conflicting orders + resolution (remove the conflict in the layer, or pin the order in a higher layer). A **comparable** conflict is not XM6: the higher edge wins silently. A **one-contributor self-cycle** is a located descriptor C-error (§4), not XM6. Only edges from contributions that reach the key-set count — a **losing/overwritten seed** contributes none (§6.1 step 5) |

The list/map asymmetry is the point: maps commute on disjoint keys (commutativity licenses
unordered merging), so cross-plugin map accumulation is safe where cross-plugin list `append` is
not. A poisoned key's *value* errors only if the final instance materializes it, and each poisoned
cell (whether the map cell itself or a value nested within it) gets its own assembly warning (§2).
Materialization is judged on the **projected instance**, so depth is not a discriminator: a poison
discovered only at projection — because config's own descriptor joins each nested value's fold at
the top of its priority order, and can newly collide there — errors identically to one the assembly
phase precomputed, and a nested poison errors identically to a top-level one. "The rest of the map
composes" scopes which *siblings* survive; it does not exempt the poisoned value from erroring.

**A mention a valid directional `remove` genuinely struck takes no part in XM3** (§12.12).
§6.1 step 4's removal already decides, once and for all, which mentions of a key
survive to the fold; a mention that a strictly-above `remove` reached (§12.7's genuine partial
order, not a presentational linearization) never manifests in the composed value, so it must not
also stand as a leaf-conflict party against a mention that *does* survive — doing so would poison a
value the fold itself already excluded, a conflict with something that can never appear in any
projected instance. The escape is unconditional on both sides: two mentions that were BOTH struck
(by the same or different removers) likewise never conflict, since neither one manifests either.
This is not a new escape alongside XM3's normal ones (a comparable-higher mention or an authority
edge) — it is a precondition of XM3 applying at all: the row is about mentions that *reach* the
fold, and a struck mention does not.
A key-value poison escapes **per that value's own algebra**, not by one uniform list: a
**replace-algebra** leaf (scalar, union, refinement, or a map-key's whole value) takes the scalar
witness escape (§2) — a comparable-higher value or an authority edge dissolves it. A **container**
leaf (`[T]` or `[K2:V2]`) has no witness escape (§5.4's sharp edge is unconditional: a
comparable-higher `append` does not dissolve two incomparable `append`s, XC5/XC6) — it escapes only
through its OWN seal window and the §5.4 escapes for its plane (a `reset` at a strictly higher
point, an authority edge, or a differentiating rank), exactly as if the leaf were its own top-level
cell. In particular, the leaf's `reset`/`restrict` placement is itself subject to the same
seal-conflict check (XC7–XC9) the cell level applies BEFORE the leaf's window is trusted: two
incomparable `reset`s (or `restrict`s) at one leaf poison rather than silently resolving to
whichever one an arbitrary linearization windows in, and — per XC8's comparable case — so do two
genuinely ordered `restrict`s with different payloads. Map-CELL poisons (XM4/XM5) follow §5.4's
escapes exactly, including its carve-out that XC8-comparable and XC9 have none.

The code does not meet two of these rules today. First, the poison of a list or map leaf dissolves
when any entry at its key is written in the configuration, whatever its ops. Yet a container leaf
has no witness escape. An `append` clash in a nested list (XC6) then projects in the order of the
tiebreak, with no error. A `seed` clash (XC4) projects the tiebreak's last seed.
`survivingLeafPoisons` in `EvaluatorImpl` marks it with a `TODO`. Second, the projection finds the
per-leaf poisons that survive with a fold in index order, while the window and the removes read
reach (§12.7, §12.13). When an incomparable `reset` or `remove` is last in that order, that fold
drops the key, and its poison disappears with no error. The dump then shows a plain override.
`projectMapProperty` in `EvaluatorImpl` marks it with a `TODO`. The two structural poisons of a
nested value, and a `reset` of the configuration there, are in §5.4.

Nor does the code meet the rule of materialization today for an order conflict (XM6) in which the
configuration's descriptor takes part. The projection reports only the order conflicts that the cell
carries, each one when the fold with the configuration still has an order conflict at its path. So
a conflict that only the order edges of the configuration close is not reported, and the map renders
in its fallback order. The same edges written by a rule above the contributors give the warning and
the error. And when the configuration resolves the carried conflict and closes another at the same
path, the error names the carried conflict, and not the one that remains. `projectMapProperty` in
`EvaluatorImpl` marks both with a `TODO`. What the first case should give depends on an open
question, a cycle through both a strictly higher edge and an incomparable one (§6.1 step 5).

Nor does the composition give every poisoned value its own assembly warning today. A comparable
`reset` above a `restrict` at a list or map leaf of a map value is not a poison of the leaf, so the
composition gives no warning, where a whole cell with the same seals gets one. The projection still
reports the error. `leafWindow` in `ContainerCellComposer` marks it with a `TODO`. And the
composition does not collect every order conflict of a nested map (`docs/specs/map-ordering-spec.md`
§3).

### 6.5 Recursive value example (normative)

`[K: V]` values compose by V's own algebra. Here V is `[String]`, so each key's value folds by §5.

```
schema:  deps: [String: [String]]

com.acme.core (plugin):        deps { put [groovy: ["core"]] }              // groovy → seed ["core"]
com.example.conv (plugin,      deps { put [groovy: { append ["conv"] }]     // groovy's list: append
  depends on core):                    put [kotlin: ["k"]] }
config:                        deps { put [groovy: { append ["cfg"] }] }

key-set = {groovy, kotlin}
  groovy's value-cell (a [String], folds by §5):
      seed ["core"] (core) · append "conv" (conv) · append "cfg" (config)  →  ["core", "conv", "cfg"]
  kotlin's value-cell:
      seed ["k"] (conv)  →  ["k"]

result: deps == {groovy: ["core", "conv", "cfg"], kotlin: ["k"]}
```

Poison stays local to the value it afflicts. Two incomparable plugins (no authority edge):

```
X: deps { put [groovy: { append ["a"] }] }     Y: deps { put [groovy: { append ["b"] }] }
→ groovy's VALUE poisons (XC6 — two incomparable appends at the value); every other key still
  composes. The map cell is NOT poisoned; only groovy's value is.
```

## 7. Records and extensions: uniform deep-merge (AP2)

Every **record** and **extension** cell — default-contributed and config-supplied — merges
**pointwise**; each nested path is its own cell with its own algebra; record and extension nodes
only ROUTE. The cell key `(scope-key, property-path)` extends the path by one step at a nested
record, the name of its property with the record's type, and at an activated extension, its block
name with the extension (§7.2), so an extension body composes **byte-identically to a record
body** — a scalar leaf by the replace algebra, a container leaf by §5/§6.

**Records.** Config's partial record value merges with the composed record default rather than
shadowing it (AP2): sibling leaves the config omits inherit their composed defaults. A rule with a
body written for a record-typed property makes the record present, so the evaluator builds it
also where it is not written in the configuration; presence is a union of mentions and never
poisons, and only a leaf does (§7.2).
Missing-required inside rule bodies is deferred and enforced on the final projected instance
(net-new placement-completeness check). The code does not meet this today for the record value of a
`[K: Record]` map written in an op record or in a rule. A required leaf that the merged record lacks
is not reported, while the same record written as a literal map value reports it. For example,
`t { recs { put [k: { version "1" }] } }` evaluates clean against a `Dep` that requires `group`.
`projectMapProperty` and `evaluateMapOpRecord` in `EvaluatorImpl` mark it with a `TODO`.

A union-typed default's **branch** is picked by the rule body it is written in; an explicit head is
required only to disambiguate. The **disambiguation rule** for a union-typed property of a rule body
(`handleUnionProperty` in `DefaultsEntryResolver`):

- `u <Branch> { … }` — an explicit head names the record branch directly.
- `u { … }` (anonymous) — the branch is **inferred structurally** from the body's keys: consider every
  record branch whose *acceptable keys* (its declared properties ∪ applicable-extension block names)
  contain **all** of the body's keys; the branch with the strictly-highest overlap wins
  (`SchemaRegistry.selectUniqueBestRecordBranch`). In particular a union with a **single** record
  branch never needs a head.
- If two or more record branches **tie** for the best match — i.e. the body's keys are a subset of
  ≥2 record branches — the body is **ambiguous**: a located C-error that names the candidate branches
  and asks for an explicit `u <Branch> { … }` head. Ambiguity is the *only* reason a head is required.
- If no record branch accepts all of the body's keys, the body is a located C-error that no record
  branch structurally matches its keys.

A configuration resolves a union value structurally too (`README.md`, "Structural Inference"), and
the two differ today for a union with a single record branch. The evaluation of a configuration
takes that branch without testing the body's keys, and a key the record lacks is then an unknown
property of the record. The rule above tests the keys there too. So, for `type U = R | Int` where
`R` declares only `a`, a rule body `u { b 1 }` reports `no record branch of union [R, Int]
structurally matches {b}`, and the same body in a configuration reports `unknown property 'b'; did
you mean 'a'?`. Which of the two readings both should follow is an open question.

Union-typed record cells then merge pointwise only among same-branch contributions;
comparable different-branch = higher replaces (a branch switch is a whole-value statement);
incomparable different-branch = poison. Whole-record replacement is per-leaf (AD2): containers via
`reset`/`restrict`, scalars by writing them; excluding an unknown lower-layer leaf remains the
recorded pin-family residue (§11).

**Extensions** add exactly one thing over records: **activation**. An extension is active on a scope
`S` iff some contributor — a defaults rule **targeting S** (its body mentioning the extension's
block name), or `S`'s config — mentions the block name. Activation is a **monotonic union** (a join): it
never conflicts and never poisons, because there is no way to de-activate.

**Activation is scoped to the rule's explicit target — it is NOT global across the extension's
applicable scopes.** A defaults rule activates an extension only on the scope(s) its **head** names,
following the same fan-out every leaf contribution uses (§2). Each rule below is an element
`Head { … }` of a `[default]` list:

- `<root> { <ext> { … } }`, a rule headed by a root — activates `<ext>` on **that root only**; a
  sibling root carrying the same trait does **not** get it.
- `<Trait> { <ext> { … } }` (or an `<A> & <B> { … }` intersection) — activates `<ext>`
  on **every carrier** of the trait(s), the deliberate way to activate an extension across entities.
- `<Record> { <ext> { … } }` — activates `<ext>` on that record (where applicable).
- `<extension> { <ext> { … } }`, a rule headed by another extension — an extension's own body is an
  extensible scope like any other, so a rule headed by an extension activates the nested `<ext>`
  **inside that extension's block**, wherever the head extension is itself active.
- `<ext> { … }` — the extension's **block name as the head** is a **non-activating
  type-default**: it supplies default values for `<ext>`'s leaves *wherever `<ext>` is otherwise
  active* (by config or a target-scoped rule) but does **not** activate `<ext>` itself. This is the
  exact analogue of `R { p … }` for a record, which supplies `p`'s default but never
  materializes an `R`. (Its *body* still fans out as above: a nested `<ext2> { … }` inside it
  activates `<ext2>` on `<ext>` wherever `<ext>` is active.)

An activation on an invalid target — any scope the extension is not applicable to: one whose traits
do not satisfy the extension's target traits, one outside the bodies a `for` clause names directly,
or a `closed` one — is a located C-error at rule validation, checked per fan-out scope (eager
validation — an invalid default is a located hard error, §9). A **`closed`** carrier is one such
invalid target (`docs/specs/extension-targets.md` §4.1), and the error names that reason outright:
`extension 'E' cannot be activated on closed root 'T'`. Fan-out itself is untouched, since a closed
body still carries its traits (`docs/specs/extension-targets.md` §3.3). So a trait-headed rule still
reaches every carrier of the trait, closed ones included — `X { p 1 }` still lands on a
`closed root T with X`, and only an `<ext> { … }` inside such a rule body is refused there.

**Leaf specificity when active on `S`.** Once active, `<ext>`'s leaves compose EVERY contribution
through the SAME per-cell machinery as record leaves (scalar → the most-specific wins; container →
all ops fold, ordered by specificity; then config on top), over a **two-axis specificity**:

- **Per-target › type-scope** (the primary axis). A **per-target** contribution — a rule that
  activated `<ext>` by naming `S` (or a trait/intersection `S` carries) in its head and writing the
  extension's body — outranks **every type-scope** contribution of the same contributor (an
  `<ext>`-headed rule, or a default on a trait `<ext>` itself carries), regardless of the
  type-scope rule's own head rank. So two roots that default the same extension leaf differently
  stay independent, and a contributor's target-scoped rule beats its own `<ext>`-wide fallback.
  Across contributors, layer and authority order the two, and two incomparable contributors that
  disagree poison (§7.2).
- **Head rank** breaks ties within an axis (§2's order used everywhere, least specific first:
  `trait ‹ trait-intersection ‹ record/extension ‹ root`). In particular, within the type-scope set
  an **`<ext>`-headed** rule (`e { … }`) outranks a default on a **trait the extension carries**
  (`B { … }` where `<ext>` is `with B`): the extension *has* that capability, so the concrete entity
  is more specific than the capability for that merged property — exactly as a `javaLib { … }` rule
  beats a `Component { … }` rule.

For a container leaf this composes rather than replaces: e.g. a type-scope `append`, a per-target
`append`, and a config `append` all survive, ordered least-specific-first (the type-scope element at
the front, config's at the back — a higher-priority `append` is backmost, §5.1). There is no
`seed` / `reset` / `restrict` at the extension-node level (those are container-cell ops; the
extension node, like a record node, only routes).

Container leaves inside merged records or extensions fold by §5/§6 wherever they sit — a root-headed
rule's `append` inside a nested body and a record-headed rule's `append` from ONE contributor reach
the SAME leaf cell and compose in rank order (cross-contributor points still order only by
layer/authority, §2) — the apparent tension over which rank owns the leaf dissolves because config
values merge rather than shadow, so there is no enclosing-record shadowing left to disagree with.

### 7.1 Worked example (normative)

A schema, the rules of two contributors and a configuration. A contributor's rules are the elements
of the `defaults` list of a host document (`docs/specs/defaults-as-typed-data.md` §3.1).

```
schema:
  package demo
  trait Jvmable
  record Resources { cpu: Int = 1  memory: Int = 512 }
  root Service with Jvmable {
    service {
      name: String
      resources: Resources
    }
  }
  extension jvm for Jvmable {
    jvm {
      args: [String]?
      toolchain: Int = 17
    }
  }
  root Host { host { defaults: [default]? } }

contributors low→high: com.acme.jvm (plugin) ‹ settings.gradle.xdl (settings) ‹ config

com.acme.jvm:
  host {
    defaults [
      service {
        resources { memory 1024 }                          // a record leaf
        jvm { toolchain 21 args { append ["-server"] } }   // the rule activates jvm
      }
    ]
  }

settings.gradle.xdl:
  host {
    defaults [
      service { jvm { args { append ["-Xmx4g"] } } }
    ]
  }

config:
  service {
    name "web"
    resources { cpu 2 }
    jvm { args { append ["-Xlog:gc"] } }
  }

resolution — record leaves and extension leaves share the cell machinery:
  resources (deep-merged; config's {cpu 2} does NOT shadow memory):
    cpu    → config 2                    memory → com.acme.jvm 1024 (config never touched → inherited)
  jvm (ACTIVE: union of every mention; monotonic, no conflict):
    toolchain → com.acme.jvm 21          args → §5 fold = ["-server","-Xmx4g","-Xlog:gc"]

effective definition:
  service (root Service)
    name: String = "web" (config)
    resources: Resources (config)
      cpu: Int = 2 (config)
      memory: Int = 1024 (plugin default for root service)
    jvm (extension jvm)
      args: [String] (composed)
        [0]: "-server" (com.acme.jvm, plugin)
        [1]: "-Xmx4g" (settings.gradle.xdl, settings)
        [2]: "-Xlog:gc" (config)
      toolchain: Int = 21 (plugin default for root service)
```

Had only the plugin default activated `jvm` (neither settings nor config mentioning it), `jvm`
would still project as active, all-default provenance — activation is presence, not a value.

### 7.2 Rule paths (normative)

A defaults rule is a **subtree anchored at its head**, merged pointwise at every instance of the
head. Every leaf, record presence and extension activation written in the rule is a cell keyed
`(head, path)`: `head` is a scope of the rule's fan-out (a root → that root; a trait →
one head per carrier; an extension → the extension; a record → the record), and `path` is the
sequence of **steps** the rule body walked from the head to the body holding the cell. A step is
a `(name, scope)` pair:

- a record property step — the property name and the record type (`dep: Dep` → `dep:Dep`);
- a union-typed record property step — the property name and the branch the rule selected
  (`u R { … }` → `u:R`; `u S { … }` → `u:S`, a DIFFERENT step, so `R.p` and `S.p` never share a
  cell and a branch switch leaves the other branch's leaves unreachable, as today);
- an extension activation step — the block name and the extension (`e1 { … }` → `e1:E1`).

Nothing else is a step. A **container element has no name step**: a rule addresses a list's or
map's CONTENT through the container ops (§5/§6), never by path, and an element's position is a
fresh root — a rule headed by the element's own record type reaches it, a rule anchored above
the container does not.

```
t { p0 33, e1 { p1 42, e2 { p2 21 } } }      head T (root)

  (T, [],               p0) = 33
  (T, [e1:E1])              present            — activation of e1 on t
  (T, [e1:E1],          p1) = 42
  (T, [e1:E1, e2:E2])       present            — activation of e2 on t.e1
  (T, [e1:E1, e2:E2],   p2) = 21

svcA { dep { version "1" } }                  head SvcA
  (SvcA, [dep:Dep], version) = "1"            — svcA's dep only
Dep { version "2" }                           head Dep
  (Dep, [], version) = "2"                    — every Dep, wherever it sits
outer { inner { x 3 } }                       head Outer (extension)
  (Outer, [inner:Inner], x) = 3               — every outer's inner
```

**Matching.** A configuration instance carries its **chain**: its root, the top-level body, then one
`(name, scope)` step per record property, union branch and extension activation it descends,
started afresh at every container element. A cell `(S, P)` applies at chain `C` iff some ancestor
position of `C` is an instance of `S` and the steps from that position down to the current body
equal `P` — the head compared by scope alone, the steps by name and scope. Read from the instance,
that is "every ancestor that is a head": the body's own scope with the empty path (the type
default — `outer { … }`, `Dep { … }`), its parent with a one-step path, and so on up to the root.
The former per-target index and its "nested activation keyed on the intermediate extension" are
the length-limited special cases of this one rule.

**Precedence.** The cells that reach one leaf from several heads are folded as ONE cell under
the order every other cell already uses:

1. **layer** (the highest contributing layer wins a scalar leaf, and a container leaf folds the
   points of every layer, §2);
2. **authority** (the partial order among same-layer contributors, cross-contributor only);
3. **path length**, for the SAME contributor only: the head that names more of the enclosing
   context — the longer path — is the more specific rule, whatever the two heads' ranks;
4. **head rank** (§2's order, least specific first: `trait ‹ trait-intersection ‹ record/extension
   ‹ root`) among equal-length paths.

Path length never compares across contributors: two incomparable plugins reaching one leaf from
different distances disagree and poison, exactly as at any other cell. A container leaf folds
EVERY reaching cell's descriptors, least specific first — nearest head first, farthest last,
config backmost (§5.1). This is the per-target › type-scope tier of §7 stated once for every depth
(the type scope is the empty path), and its DIRECTION deserves saying plainly: "merged pointwise
from the root" does NOT make the root-anchored rule a base that nearer heads override; the
root-anchored rule is the most specific claim about the deepest leaf it names, because it named
the most context. Preset layers are not part of this fold: an activated layer overlays the
ambient result per `docs/specs/presets-spec.md` §6.3 (innermost invocation last, its §6.4), so a
layer's shorter path still wins over an ambient longer one — that is the layer axis, not the head
axis.

**Presence.** Record presence and extension activation stay monotonic unions of mentions: an
extension is active at a position iff any reaching head keys its step there, and its activation
origins are the union over every reaching head. Config cannot de-activate, and a config body
that mentions a nested block partially merges with the rule's subtree below it rather than
replacing it (§7's record rule, applied at every depth).

**A record that only defaults make present.** Sometimes a record-typed
property is not written in the configuration, and a body for it is written in a reaching rule. The
evaluator then materializes the record from an empty body. The schema defaults and the leaves of the
reaching rules merge into it, and a required leaf that none of them supplies is an error. A union
property whose default selects a record branch materializes that branch the same way. Two guards
keep a default from building a structure without bound:

- a record type that reaches itself through the types of its properties, directly, through other
  records, or through a list, a map or a union, is never materialized from defaults alone
  (`SchemaRegistry.isSelfReferentialRecord`);
- a materialization does not enter a record or an extension that the same descent is already
  materializing, which bounds a cycle through an extension (`defaultDescentPath` in
  `EvaluatorImpl`).

A property that a guard stops is handled as one that no rule reaches, so an optional one is absent.
A body written in the configuration is bounded by the configuration, and neither guard applies to
it.

**A read by position.** A reader may have a position but not the evaluator's descent, such as an
editor at a cursor. It reads the cells that reach the position with
`DefaultsEnvironment.cellsReaching`. It applies the matching rule above to the candidate heads of
the chain. It returns the cells of the farthest head that has a node. They hold every reaching cell,
since the build closes each node over its suffixes. With it, a reader gets the cells that the
projection reads at the same position, and implements no matching of its own. It computes its answer
at each call, and stores or caches nothing, since the environment holds no lazy state (the
`Deliberate:` of `DefaultsEnvironment` gives the reason).

**Preset layers** (`docs/specs/presets-spec.md` §6.4). A layer's cells are `(head, path)` cells
whose head is the preset's own; invoked in a configuration the layer matches by this same rule under
the invocation's chain and reaches nothing outside the invocation's subtree. Referenced from a rule
body the layer is **re-rooted at the referencing position**: at activation position
(`docs/specs/presets-spec.md` §17.2) every layer cell `(Ext, P)` becomes `(carrier, [e:Ext] + P)`;
at value position (`docs/specs/presets-spec.md` §17.5) every `(Rec, P)` becomes
`(carrier, [prop:Rec] + P)` — which is what keeps `prop ref { }` observationally equal to
`prop { … }`; a refining head (`docs/specs/presets-spec.md` §17.3) inherits the base's cells at its
own head, unchanged. The activation merge (`docs/specs/presets-spec.md` §6.3) folds a layer over the
ambient per cell path, each side contributing its longest reaching head so the merged cell is
complete. The layer wins a scalar leaf, except over an ambient cell whose layer is strictly higher
than the invoking document's, which stays; a poisoned one does not stay today (§2). A container
leaf folds the points of both sides.

**Worked example (normative).**

```
schema:  trait Svc; root SvcA with Svc { svcA { name: String  dep: Dep? } }
         root SvcB with Svc { svcB { name: String  dep: Dep? } }
         record Dep { version: String = "0" }
         extension Outer for Svc { outer {} }; extension Inner for Outer { inner { x: Int = 0 } }
rules:   svcA { dep { version "1" } outer { inner { x 1 } } }
         Dep { version "2" }
         outer { inner { x 3 } }
         inner { x 5 }

svcA { name "a" }            dep: version "1" (path 1 beats path 0 — same contributor);
                             outer active (from SvcA); inner active under it; x = 1
svcB { name "b" dep {} }     dep: version "2" (only the Dep head reaches it); no outer
svcB { name "b" outer {} }   inner active under outer (from the Outer head); x = 3
```

Two keyings preceded rule paths (§12.14). A nested record body's leaves were keyed at the record's
TYPE scope, so the first rule reached svcB's dep too, and collided with any other root's
`dep { … }` in one cell. A nested activation was keyed on the intermediate extension alone, so
`inner` reached every `outer` on every carrier. Both are gone; an author whose build relied on either
writes the record-headed or extension-headed rule that says what they meant.

## 8. Effective representation, provenance, dump

- **Node choice tracks semantics**, with DISJOINT arms: a container cell resolved from a
  SINGLE contribution point whose descriptor is a lone **`seed`** (config-only bare value, or one
  lone bare rule) projects a plain `EffectiveList` / `EffectiveMap`; anything else — ≥2 points, or
  any explicitly written op record (any `prepend`/`append`/`put`/`sort`/`remove`/`reset`/
  `restrict`, or an explicit `seed` alongside others) — projects `EffectiveComposition` with
  `Provenance.Composed`. Under AP4 every defaulted-and-configured container folds, so the rich node
  is the COMMON case for defaulted cells — accepted (AP5: no golden-stability constraint). The code
  does not meet this today for a single point whose descriptor is a `seed` with a `sort` and no
  other op. Such a point projects a plain `EffectiveMap`. So a configuration
  `m { seed [...] sort [...] }` where `m` is written in no rule gets the configuration's provenance,
  not `Provenance.Composed`.
  `isLoneSeed` in `DescriptorEquality.kt` marks it with a `TODO`.
- `EffectiveComposition`: ordered elements/entries wrapping values with
  `ElementProvenance(origin, op)` (`Config | Contribution(documentName, layer, rank)`;
  schema-base form reserved), `removed:` entries, `unmatchedRemoves` (each `remove` of a rule or a
  preset below the configuration that drops nothing here, with its origin, in fold order; the
  configuration's own `remove` is not listed, since its text shows it), poisoned-key payloads.
  Reader views
  (`asList` / `asMap`) present post-fold values; **ReactionDispatcher descends** into elements;
  the ranges of the node and its elements are `docs/specs/effective-view.md` §8.1's.
- **Dump grammar** (normative, golden-locked; fold-result order):

```
c: [String] (composed)
  [0]: "zero" (config)
  [1]: "one" (settings.gradle.xdl, settings)
  [2]: "2" (com.example.base, plugin)
  [3]: "3" (settings.gradle.xdl, settings)
  [4]: "four" (config)
  removed: "max" (removed by com.example.conventions, plugin; added by com.example.base, plugin)
           "1" (removed by config; added by com.example.base, plugin)
  unmatched remove: "one" (com.example.conventions, plugin)
versions: [String: String] (composed)
  "groovy": "4.0" (settings.gradle.xdl, settings; overrides com.example.base, plugin)
  "kotlin": "2.3" (com.example.base, plugin)
  "junit": "5.10" (com.acme.tools, plugin; also com.corp.stack, plugin)
  "checkstyle": (poisoned: com.acme.oss = "10" vs com.corp.internal = "11")
deps: [String: [String]] (composed)
  "groovy": [String] (composed)
    [0]: "core" (com.acme.core, plugin)
    [1]: "conv" (com.example.conv, plugin)
    [2]: "cfg" (config)
  "kotlin": ["k"] (com.example.conv, plugin)
```

  A map key renders as its literal in the configuration language, so a `String` key is quoted
  (`CompositionRendering.mapKeyLiteral`). After its `removed:` rows, a composed value writes an
  `unmatched remove:` row for each of its `unmatchedRemoves`, with the value or key and the origin of
  the `remove`, as for the `remove` of `com.example.conventions` above, which matches nothing below
  it. Suffix grammar: `(origin[, layer])`, `(config)` bears no
  layer; `overrides` names every overridden origin in fold order; agreement renders
  canonical-first, then names every additional affirming contributor (`; also <origin>, <layer>`, repeated) — never a bare count. A map or record
  value that is itself composed renders **recursively** — its own `(composed)` block indented under
  the key (a single-point plain value renders inline, like `kotlin` above), and a nested-value poison
  renders at that value's line. A `(poisoned: …)` marker in a projected dump **always co-occurs with
  a located error** (§6.4) — at every depth, whichever phase found it. The dump alone is never the
  only signal a value failed to resolve, so a reader may treat the marker as a rendering of the error
  rather than as a third, quieter outcome. A property whose declared type is a union renders its
  resolved branch after the `=`, at **every** value kind — the alias being a fact about the schema
  and the branch a fact about the resolved value. For a **scalar** value the branch precedes the
  literal: `<name>: <alias> = <branch> <value> (<provenance>)`. For a **compound** value (a record
  branch, or a list/map branch) the branch closes the header and the value's own children follow
  indented beneath: `<name>: <alias> = <branch> (<provenance>)`. The `=` uniformly introduces what
  the value resolved to; only where that is a scalar does the literal fit on the same line.
  Non-union properties keep the terse `<name>: <Type> = <value> (<provenance>)` /
  `<name>: <Type> (<provenance>)`.
  The same rule governs **container children**, in composed and non-composed containers alike: when
  a container's declared element type (`[U]`) or value type (`[K: U]`) is a union, each child
  renders the branch its value resolved to — `[0]: <branch> = <value>` / `<key>: <branch> = <value>`
  for a scalar or a compact container branch, and `[0]: <branch>` / `<key>: <branch>` for a record
  branch, whose fields follow indented. A child of a composed container carries its
  `(origin[, layer])` suffix last, after the value. Uniform (non-union) element/value types keep
  the terse child forms — a bare literal in a plain container, `<label>: <value> (<origin>)` in a
  composed one. A child that is itself an `EffectiveComposition` renders its own `(composed)` block
  and never repeats a branch, since that block already names the value's type. Every example in the
  block above is uniform-typed; a union-typed `[K: U]` map would instead read
  `"groovy": String = "4.0" (settings.gradle.xdl, settings)` beside a record branch's
  `"kotlin": Library (com.example.base, plugin)`. A container written in a quoted rule body dumps
  as the projection of its one descriptor, by the node choice above
  (`EffectiveContainerContribution.project`). A lone `seed` renders plain. Any other op record
  renders the elements or entries that its ops place, each `(config)`, since they are written in the
  rule's own document. The rule list dumps each rule as `[i]: <head as written> (<scope>)`, with its
  body one level deeper. That format is given at `EffectiveDefinitionDumper.appendDefaultsRules`,
  and the map form for presets at `docs/specs/presets-spec.md` §7.
- **The label of a default.** A property whose value a rule's default placed carries the provenance
  `(<layer> default for <scope>)`, such as `(settings default for root host)`. `<layer>` is the
  label of the layer of the winning contribution, as the caller of the composition names it.
  `<scope>` is the head of that contribution's rule, as `renderScopeLabel` writes it: `root <block
  name>`, `extension <block name>`, `trait <A & B>` or `record <name>`. A root or an extension is
  named by its block name, whichever spelling the head used. The scope is the rule's head and not
  the property's owner, so a leaf that `svcA { dep { version "1" } }` places reads
  `(settings default for root svcA)`. The line of a record that a default makes present, and a leaf
  of a merged `[K: Record]` value, carry the same label. A value from an activated preset carries
  the label of `docs/specs/presets-spec.md` §7 instead.
  `CompositionRendering.provenanceLabel` writes both. A leaf of a record element of a composed list
  renders `(config)` today, under an element line that names the element's contributor, such as
  `p: String = "x" (config)` under `[1]: R (plugin-b, plugin)`. Whether such a leaf should carry
  the label of a default, as a leaf of a `[K: Record]` value does, is an open question.

## 9. Quotation, extraction, pass-1

- **Op records inside quoted rule bodies are ordinary values.** They are **validated eagerly**
  against the target scope — validation is mandatory and validation *is* evaluation, so a rule body
  is evaluated once, and an invalid default is a **located hard error** at its contribution site.
  The code does not meet this today for an unknown property in a nested body of a rule whose head
  reaches no scope, such as a trait that no scope carries. The resolution of the rule then throws
  `NoSuchElementException`. `handleUnknown` in `DefaultsEntryResolver` marks it with a `TODO`.
  They are then **quoted as data**: a rule body is a pure function of its AST (never evaluated
  against its host scope), and a rule may not target a `default`-typed slot (the **closure**
  invariant). Together these make the extracted contributions a pure function of *(document ASTs,
  registry)*, so **extraction commutes with evaluation** — extracting defaults first yields
  byte-identical contributions to evaluating then reading them out of the effective tree. This
  confluence is the `defaults-as-typed-data` result (§13) on which this design's phase ordering
  depends.
- **Pass-1** (AD6): the pass-1 roots (`settings.pluginManagement` / `settings.plugins`) may be
  composed, but only by **pre-pass-1 sources** — the settings file, init scripts, and a future
  Gradle User Home local `settings.gradle.xdl` — whose contributions are identical in pass-1 and
  pass-2, so the **two-stage tower build stays monotonic** (init defaults are live in settings
  pass-1; pass-2 is the sole error authority) by construction. A default from the **plugin layer
  or later** targeting a pass-1 root is a located C-error at rule validation: its source is a
  product of pass-1's own plugin resolution (sourcing a pass-1 input from pass-1's output).
  Pass-1-eligibility is temporal (is the source known before pass-1?), orthogonal to the precedence
  layer order — so init scripts (high precedence) and the settings file both qualify while the
  plugin layer does not, precisely because pass-1 is what resolves the plugins. Pass-2
  re-validates identically.
- **Immutability, normatively**: environment cells are frozen at build; the per-instance config
  step allocates fresh nodes (including a fresh `removed:` list when config removes); the
  concurrency spec compares parallel results against a serial baseline.

## 10. Semantic deltas vs the shipped baseline (recorded, not mitigated — AP5)

*M1* (defined in §2) is the shipped defaults baseline: monomorphic and whole-value. This design's
deltas from it:

| Shipped M1 behavior | Under this design |
|---|---|
| A higher-layer container default SHADOWS a lower one whole-value | **CHANGED**: bare (`seed`) defaults set the seed (highest wins); sticky `prepend`/`append`/`put` from other layers compose; `reset`/`restrict` are the whole-value seals |
| An explicit config container value replaces the default whole-value | **CHANGED**: a bare config value is a `seed` — it wins the seed but sticky ops from below survive it; `{ reset … }` restores whole-value ownership |
| Config `[]` empties a defaulted list | **CHANGED**: `[]` is `seed []` (empty seed) — it does not discard sticky ops; `{ reset [] }` empties (+ `W-COMPOSE-NONEMPTY-EMPTY-SEED` when a non-empty result would surprise) |
| A config-supplied record shadows a whole-record default | **CHANGED** (AP2): merges pointwise; sibling leaves inherit |
| A higher-layer record default shadows a lower one whole-record | **CHANGED** (AD2): merges pointwise; lower-layer leaves inherit |
| Scalar/union/refinement cells; the descent of a record-headed rule (`R { … }`) | **unchanged** |
| Defaults-vs-defaults scalar resolution (layer/specificity/poison) | **unchanged** (the §2 coherence property) |

The affected goldens of the baseline are rewritten, the empty-record-shadows edge included, each
with its rationale, with no migration warnings and no compatibility flags (AP5). The `W-COMPOSE-NONEMPTY-EMPTY-SEED` warning stays: it is UX
(the empty-literal trap is inherent to AP4), not migration tooling.

## 11. Deferred (recorded so nothing is silently lost)

- **A Set-like container** for genuinely order-insensitive collections — the principled home for
  "just union these across plugins" that XC6 deliberately declines to guess for `[T]` (§5.4). No
  design committed; a distinct declared type, not a marker on `[T]`.
- Container schema-defaults (the bottom `seed` slot is shaped).
- Extending §4's per-instance W channel to accumulator-dependent config-side no-op removes.
- Whole-record replace (AD2 residue).
- **Full two-way immutability** at one level (seal both below and above) — the `reset` + `restrict`
  combination was rejected in favor of one-seed-setting-op-per-descriptor (§12.1); if ever wanted it is a
  distinct op, not an overloaded descriptor.
- **Pre-pass-1 default sources for the pass-1 roots** — AD6 now ADMITS them; deferred is their
  plumbing: the init-script default-extraction channel, and a Gradle User Home local
  `settings.gradle.xdl` (contributing pass-1 + pass-2 defaults machine-wide) with its
  discovery/evaluation and layer placement in the fold order. The rule leaves the door open; only
  the sources are unbuilt.
- LSP/codegen follow-ups.

## 12. Decisions

### 12.1 Seed-setting-op exclusivity — RESOLVED: one seed-setting op per descriptor

`seed` / `reset` / `restrict` are mutually exclusive within a descriptor (§4); combining two is a
located C-error. The "seal both sides" reading (`reset` + `restrict` = exactly `E`, observed nowhere
else) is rejected; full two-way immutability, if ever wanted, is a distinct op (§11), not an
overloaded descriptor.

### 12.2 XC1/XM1 agreement granularity — RESOLVED (recommendation): descriptor-level

Descriptor-level agrees only when two incomparable descriptors' payloads are V-EQ-equal as wholes
(per-plane reading, §5.2); any difference poisons. Payload-element-level would decide agreement per
element — deduping shared V-EQ elements and poisoning only the conflicting remainder — which for
**maps** the per-key taxonomy
(XM2 disjoint-commute + XM3 same-key-conflict) already delivers, so the choice only changes **list**
behavior. There it salvages the subset/superset case (`append ["a","b"]` vs `append ["a"]` →
`["a","b"]` instead of poison) but needs a *consistent-partial-order* check to be well-defined, and
any inconsistent order (`["a","b"]` vs `["b","a"]`) still poisons unless a contributor-id tiebreak is
added — the exact "soften it" relaxation deliberately rejected for append/append (§5.4).
**Recommendation: keep descriptor-level.** It is consistent with poison-by-default for
order-sensitive lists, loses nothing on maps, and is a trivial equality check rather than a
partial-order-consistency check. The only thing forgone is the list subset/superset convenience —
judged correct here (a plugin meaning "and also everything X contributes" should declare an
authority edge, not rely on subset detection). Element-level is a **safe additive relaxation later**:
it only ever turns an existing poison into a result, so deferring it forecloses nothing.

### 12.3 Dump agreement annotation — RESOLVED: keep, named

An agreed value's dump line names every additional affirming contributor
(`; also <origin>, <layer>`), not a bare count — the names are the useful provenance for auditing
a composed value ("who set this — safe to drop one?"), and the annotation is the only visible signal
that agreement (XC1/XM1) fired rather than poison.

### 12.4 `W-COMPOSE-NONEMPTY-EMPTY-SEED` severity — RESOLVED: W-class

W-class (§4), not an LSP-only hint.

### 12.5 AD6 pass-1 exclusion — RESOLVED: exclude by source phase, not blanket

The pass-1 roots may be composed by **pre-pass-1 sources** (settings file, init scripts, a future
Gradle User Home local `settings.gradle.xdl`) — pass-invariant contributors, so the two-pass build
stays monotonic by construction — but NOT by the plugin layer or later, whose contributions are
products of pass-1's own resolution (the real phase-order loop). The door stays open for init-script
and GUH-local pass-1 defaults; §11 tracks their plumbing.

### 12.6 Agreeing same-specificity tie — RESOLVED: resolve, warn `W-DEFAULT-REDUNDANT`

D5 ("agreement is free (idempotent)") and AD4 ("agreement must be free; only genuine disagreement
conflicts") govern; D7 ("same-specificity ties stay a conflict") does not reach this case. D7's
stated rationale is that a source-order tiebreak would violate order-irrelevance — but when the tied
contributions are V-EQ-equal *at the cell* (that cell's own plane reading, §5.2), deleting either
yields a byte-identical result, so there is no tie to break and nothing for order to be irrelevant
about. The value resolves normally and each
duplicate after the first earns one W-class `W-DEFAULT-REDUNDANT` warning.

A **disagreeing** same-specificity tie is unchanged and still poisons, exactly as D7 says: layer is
intra-contributor-invariant, authority cannot separate a contributor from itself, and rank *is* the
tie — the ordering machinery is genuinely exhausted, and the only remaining tiebreak would be source
order. Redundancy is judged per `(scope, property)` cell: two rules may be redundant on one property
and load-bearing on another, so the warning anchors at the duplicate's own property **assignment**
(the always-safe deletion unit), not at the enclosing rule. Anchoring the *later* copy is a stable,
actionable choice, not a semantic one — there is no semantic pick, since either copy could go.

Detection is **plane-independent**, at the single cell dispatcher (`DefaultsEngine.resolveCell`), over
the RAW candidates rather than each plane's survivors. The axis is not scalar-vs-container but
**intra-contributor same-rank duplication** (dead text, actionable by one author → warn) vs.
**cross-contributor convergence** (two plugins independently contributing the same value — blameless,
expected at scale, un-actionable → silent, with the `; also` dump annotation of §12.3 as the signal
there). `ContainerCellComposer.dedupeAgreeing` therefore stays silent by design, not by oversight; a
per-plane copy of this decision is the shape that produced the earlier leaf/cell seal-check drift.

### 12.7 Remove directionality — RESOLVED (owner ruling 2026-07-20): poset-strictly-below, not linearization-below

**The finding.** The shipped `foldList`/`foldMap` (§5.1 step 5 / §6.1 step 4) computed "strictly
below" over the ALREADY-LINEARIZED descriptor list's INDEX order — a list `:xdl-defaults`'
`ContainerCellComposer` builds by a genuine topological sort where a true precedence exists, but
falls back to a **canonical tiebreak over contributor identity** wherever the underlying points are
genuinely INCOMPARABLE (§2's "a tiebreak only, never a resolution"). A `remove` reaching "index <
mine" therefore reached whatever an incomparable sibling's canonical position happened to be —
renaming a plugin (which changes nothing about layer, authority, or specificity) could flip
whether a `remove` hit an incomparable `append`/`put`, purely because the new name sorts on the other
side of the tiebreak. Three deterministic repros pinned this: the P6 append-vs-remove
identity-swap, and two `dedupeAgreeing` survivor-choice cases (an authority-asymmetry poison flip,
and a tiebreak-position removal flip) — all three converge on one root: a presentational tiebreak was
silently deciding an OBSERVABLE outcome (the composed value), which is exactly the thing §2 promises
a tiebreak never does.

**The ruling.** `remove` reaches only points **strictly below it in the fold's genuine partial
order** — layer (total), authority (partial, within a layer), same-contributor specificity rank
— never a point the presentational linearization happened to place at a lower index. An
**incomparable** `remove`-vs-add pair is not a special case needing its own row (§5.4 XC3 stays
"commute"); it is simply **unreachable by definition** of the partial order, so the outcome is a
deterministic no-op (with the existing rule-side `W-COMPOSE-NOOP-REMOVE`) regardless of contributor
naming, generation order, or which duplicate a dedup pass happened to keep. **Comparable chains are
UNCHANGED** — §5.3's worked example (every remove there rides an explicit `dependsOn` edge or a
layer separation) folds identically before and after this ruling, as does config's own remove
(config is comparable-above every rule layer by construction, spec §2).

**The rename-stability / AD3 rationale.** AD3 (§0) requires fold order-irrelevance under an
arbitrary presentational tiebreak; a `remove`'s reach is an OBSERVABLE fact about the composed value
(whether an element/key survives), so it must be computed from a relation that is invariant under
that tiebreak — the genuine partial order, not the total order the tiebreak completes it into. Any
implementation that lets `remove` consult descriptor POSITION rather than the underlying relation
reintroduces exactly the canonical-tiebreak-became-a-resolution failure §2 forbids; this is why §2's
closing tiebreak sentence (above) now carries an explicit forward pointer to this decision.

**The agreement sub-decision.** `ContainerCellComposer.dedupeAgreeing` collapses an agreeing,
mutually-incomparable group of duplicate points to one presentational survivor ("one instance
stands", XC1/XM1, §12.2). Once `remove` reachability is computed on the genuine partial order, that
survivor's identity must not silently narrow or widen what the group is reachable BY: an element
whose backing mentions were collapsed is removable by `r` **iff every one of its backing points is
strictly below `r`** — if even one backer is incomparable to (or above) `r`, that backer's mention
stands on its own right and the element survives, exactly as if dedup had never collapsed anything.
This makes the survivor CHOICE (which duplicate a raw traversal order happens to keep) semantically
irrelevant — every backer's relation to every other point is preserved, not just the kept
representative's. The fronts/poison scans a merged survivor participates in read the group through
the same lens, and the merged relation is **asymmetric by direction** (clarified 2026-07-21, after
the direction-ambiguous "must hold for the whole group" phrasing let a dominated point survive a
front it should have dropped out of): a backed group is BELOW another point or group iff **every**
member is dominated by **some** member of the other side — universal to exclude a whole group (an
undominated backer stands on its own right, exactly as in the removability rule above), existential
to exclude a single point (domination by any one member suffices, because that member is a real
contribution that genuinely exists, so whatever it dominates can never manifest regardless of the
rest of its group). The existential half is sound precisely because dedup only ever merges
**agreeing** (V-EQ-equal) points — an over-included group member can at worst be a redundant
affirmation of the same value, never a wrong one — and the relation stays antisymmetric because
mutual group-domination would require a cycle in the strict order. The one-point-vs-group case
reduces to the removability sentence above verbatim. An implementation may realize this by merging
over a survivor's full backer set at every comparison or by re-walking raw, non-deduped points;
either shape satisfies the decision, since both make the observable result (poisoned-or-not,
removed-or-not) independent of which duplicate a traversal order happened to keep.

### 12.8 XC8-vs-XC9 diagnostic precedence — RESOLVED (owner ruling 2026-07-21): XC8 wins

When a cell carries BOTH a `reset` strictly above the lowest `restrict` (XC9's window-inversion
condition) AND a second, differently-valued `restrict` also strictly above that lowest one (XC8's
competing-locks condition), production reports XC8 (`restrictCollision`) — §5.1 step 1's earlier
prose stated the XC9 sentence first, implying the opposite precedence. Ruling: **XC8 wins**. §5.1
step 1 (and §6.1 step 1's cross-reference) are amended to check XC8 first; `ReferenceContainerFold.kt`
now matches production, and the two formerly-KNOWN-DIVERGENCE property tests
(`ContainerFoldPropertySpec`) are full agreement tests.

Rationale: **specific over generic**. Both diagnostics are already honest — neither names an escape
that does not apply (§5.4's closing paragraphs say so for each) — so no ordering choice *loses* the
user information; a window inversion is a fact about the WHOLE window, while a competing-restrict
collision names the exact two ops in direct contradiction, so leading with the more specific fault is
the more actionable diagnosis. Neither ordering saves the user a second round-trip either way — the
underlying faults (the misplaced `reset`, the disagreeing `restrict`) are independent and both still
need fixing — so this decision is purely about which single message is clearest FIRST.

### 12.9 Same-descriptor seed+put on one key — RESOLVED (owner ruling 2026-07-21): C-error

`v { seed [k: 1] put [k: 2] }` — ONE op record whose seed-setting op's map payload and whose `put`
payload both mention key `k` (full V-EQ on keys) — is a located C-error, joining the §4 family (like
"`seed` / `reset` / `restrict` all set the value — choose one", §12.1, and the empty-block error): an
abandoned-edit shape, not intent. Cross-*level* seed-vs-`put` on one key (different contributors/rules
composing the same cell) is UNCHANGED and stays legal — it composes exactly as §6.1 step 3 describes,
`put`'s highest-priority mention winning over the seed's.

Rationale: XDL's declaration order is irrelevant (a project-wide convention, and AD3 for defaults), so
`seed [k: 1] put [k: 2]` and `put [k: 2] seed [k: 1]` must mean the same thing — there is no written
order to break the tie by. That leaves two readings: pick a winner by an undocumented rule (the pure
fold's own tie-break, first-occurrence — i.e. the seed silently wins over its own `put`, surprising and
undiscoverable from the source text alone), or outlaw the construct. Outlawing is the honest choice:
two assignments to the identical key inside one block is the same shape as writing `seed` and `reset`
together (§12.1) — the author almost certainly meant to remove one of them, not compose them.
`:xdl-eval`'s pure fold (`foldMap`) stays TOTAL regardless — it never errors, since validation is upstream,
at op-record extraction — and a pinned property test documents its deterministic behavior on the
now-unreachable-from-valid-input tie, kept for the same reason the fold has to have SOME defined
answer for every descriptor list a test constructs, even one no valid config/rule can produce.

### 12.10 Dedup grouping must be an incomparability CLIQUE — RESOLVED (owner ruling 2026-07-21)

`ContainerCellComposer.dedupeAgreeing` (§12.2's "one instance stands", made decision-neutral by
§12.7) tested a candidate point for incomparability against only the group's SURVIVOR (the first
member admitted), not every member already in the group. An incomparable "bridge" point could
therefore absorb two points that are themselves genuinely COMPARABLE — a's confirmed absorption came
from checking only the group's first member, letting a third, mutually-incomparable point join even
though it is comparable to a DIFFERENT existing member — silently merging two points spec §5.4/§6.4
say must "both stand" (comparable agreeing points are never deduped) into one. Ruling: a candidate
joins a group only if it is incomparable to **every** current member of that group — the group must be
a genuine incomparability clique, not merely a chain reachable through one bridge. The canonical
processing order (identity-keyed, §12.7's `identityKey`) and the caller-order output position are
UNCHANGED from the 2026-07-20 fix; only the join TEST widens from one comparison to a full scan of the
group's existing members.

Rationale: dedup must not do BY PROXY what it may not do DIRECTLY. Two comparable, agreeing points may
never collapse into one (they compose separately, in rank/priority order, per §5.4/§6.4's own
framing) — that rule cannot depend on whether a third, unrelated point happens to be incomparable with
both and processed in between them. A clique check is the precise, minimal statement of "every pair in
this group is incomparable", which is exactly what "one instance stands" presupposes.

### 12.11 Canonical presentational order in poison construction — RESOLVED (owner ruling 2026-07-21)

`ContainerCellComposer.poisonFrom`/`poisonFromKeyValue` named a poison's two conflicting contributors,
and picked the anchor (`ContainerPoison.anchorDocumentName`/`loc`/`endLoc`), in whatever order the
caller's SCAN happened to find the pair — a topological-sort position or a raw pairwise-scan index,
neither of them the canonical order §2 already promises for every other presentational surface. Ruling:
both functions now order the two named contributors canonically by `identityKey` (§12.7's same
canonical contributor-identity key) before building the contributor list, so `ContainerPoison`'s
contents no longer depend on which of the two conflicting points a scan visits first. The anchor
convention is unchanged in SPIRIT — the canonically-**second** contribution anchors, matching the
scalar `PoisonedCell` path's "the second conflicting contribution" convention (`DefaultsEngine`'s
`winning[1]`) — only now the "second" is a canonical fact about the pair's identities, not an artifact
of argument order. The property test that used to PIN this as presentational-only, input-order-
sensitive behavior now asserts the poison's contributor list and anchor are IDENTICAL regardless of
which argument order `resolveList`/`resolveMap` is called with.

Rationale: §2 states plainly that "where a presentational order over contributors is needed it is a
single canonical total order over contributor identity... a tiebreak only, never a resolution" — this
already governs every OTHER named-contributor surface (the W-class assembly warning, the dump's
agreement annotation, §12.7's own tiebreak); a poison's own contributor list and anchor were the one
remaining surface still leaking scan order into presentation, purely because they were built before
§12.7 introduced `identityKey` as the canonical key to reuse.

**The same order for a structural poison of a nested fold.** The projection can find a window
inversion or a restrict collision in the fold of a nested value. There the configuration's
descriptor joins the rules (§6.4). That poison names its contributors in the same canonical order,
so the order of the fold has no effect on the message (`compareContributorOrigin` in
`ContainerProjection.kt`). The projection cannot call the composition's key, and its origins carry
no contributor id. It compares the label of an origin in place of the id, then its document name and
its offset, which keeps the shape of `identityKey`. The label equals the document name of every
origin that reaches there. It leaves out the key label of `identityKey`, since the poison is at one
key. The configuration is never a contributor there, since it is not a default. The code does not
name only the two contributors in conflict today, as the composition does. It names every rule of
the nested fold with a seed-setting op, so a contributor that only seeds the value is named too.
`nestedPoisonParts` in `ContainerProjection.kt` marks it with a `TODO`.

**The anchor of an order poison.** An order conflict (XM6, §6.1 step 5) is a cycle of order edges,
which can come from more than two contributions. Its poison is anchored at the contribution of the
cycle that comes last in the canonical order by `identityKey` (`orderPoisonFrom` in
`ContainerCellComposer`, carried by `MapOrderPoison`). This extends the canonically second
contribution of a pair to a cycle. Its contributors are named in the order of the cycle, which
starts at the key that comes first in insertion order (`map-ordering-spec.md` §2, Case B).

### 12.12 A struck mention takes no part in XM3's leaf scan — RESOLVED

**The finding.** `ContainerCellComposer.resolveMap`'s per-(key,leaf) poison scan (XM3, §6.4) built its
`mentionersByKey` reverse index straight off the WINDOW's descriptor images — every point that
mentions a key, unconditionally — rather than off which mentions actually SURVIVED §6.1 step 4's
directional `remove`. A mention a strictly-above `remove` genuinely struck (§12.7's genuine partial
order) therefore still stood as a leaf-conflict party: if a surviving mention at the same key
disagreed with the struck one and the two were incomparable, the scan poisoned the key anyway — a
poison naming a value (the struck mention's) that the fold itself had already excluded and that can
never appear in any projected instance.

**The ruling.** A mention that `fold.removed` records as struck (never `noopRemoves`, which by
definition struck nothing) is dropped from `mentionersByKey` entirely before the leaf scan runs — it
takes no part in XM3, XM1, or any other row, exactly as if it had never been written. Two mentions
that were BOTH struck likewise never conflict with each other (neither manifests, so there is nothing
to poison). A remove that reaches nobody (a genuine no-op, `W-COMPOSE-NOOP-REMOVE`) leaves every
mention it named untouched, so it must not suppress a real conflict between mentions it never
reached — the escape is conditioned on an ACTUAL strike, not on the mere presence of a `remove` op at
the key.

**Rationale.** This is not a new escape alongside XM3's ordinary ones (a comparable-higher mention, an
authority edge, or a differentiating rank) — it is a precondition of the row applying at all. XM3
poisons *mentions that reach the fold*; a struck mention does not reach it by construction (§6.1 step
4 already removed it before the value-cell recursion of step 3 ever runs), so scanning it for
conflicts was inspecting a fact that composition itself had already discarded. Implementation:
`scanKeyConflicts` in `ContainerCellComposer`, which `resolveMap` calls, leaves a struck mention out
of its per-key index of the points that mention a key (`mentionersByKey`). It reads the strikes off
the ALREADY-COMPUTED `fold.removed` sidecar, keyed by `valueKey(key)` and the descriptor index
`fold` itself assigned (`RemovedMapEntry.addedByIndex`, in the same `ordered`/`descriptors` index
space the scan already uses) — a filter over an existing fact, not a re-derivation of comparability
or a restructuring of the window/fold machinery.

### 12.13 Incomparable seal pairs — RESOLVED: differing payloads poison, agreeing ones are ONE seal read by reach

**Disagreement poisons, in every kind combination.** Two INCOMPARABLE seed-setters — of any kinds
(`seed`/`seed`, `seed`/`reset`, `seed`/`restrict`, `reset`/`restrict`) — whose payloads DIFFER poison
the cell: §5.4's XC4/XC7/XC8/XC9 and §6.4's XM4/XM5 generalized across kinds. The taxonomy tables
phrase XC9/XM5 POSITIONALLY ("a `reset` **above** a `restrict`"); this entry states the incomparable
case they left implicit. A linearization that places one of the pair above the other is a tiebreak,
never a resolution (§2), and here the placement is OBSERVABLE. The fold takes the seed of the highest
seed-setter of the window in the linearization (§5.1), so the linear extensions of that
partial order genuinely disagree about the composed value, through the seed. Per AD3/AD5 it must
then be an explicit conflict. The window itself does not depend on the placement, since neither
seal of an incomparable pair reaches the other (below).

`ContainerCellComposer.findSeedConflictBy` poisons on this regardless of INPUT ORDER: its cross-kind
scan (`crossKindSeedPoison`) visits EVERY member of each seal front rather than one representative
of the front, because a front member is an *agreement* representative, not a *relation*
representative — internal agreement is about payloads and says nothing about a member's relation to
a third point, so one restrict-front member can sit comparably above a `reset` (a clean seal) while
its identically-payloaded peer is a genuine XC9/XM5 conflict with that same `reset`. This is the
third instance of that one pattern, after §12.7's `dedupeAgreeing` survivor and its `compareBackers`
one-member merge (§12.7/§12.10). Pinned by `CompositionPropertySpec`'s two "P1 map/list seed-axis
fronts" tests.

**Agreement composes, as ONE seal read by REACH.** An incomparable `reset`/`restrict` pair with the
SAME payload composes — §12.7's poset-strictly-below rule applied to the seal ops. The `reset`
floors exactly the points strictly below it, the `restrict` clips exactly the points strictly above
it, and every op the poset leaves INCOMPARABLE to a bound is KEPT inside the window. Two facts make
this the only coherent reading: nothing can lie strictly between two incomparable points
(transitivity), so the window's interior is exactly the ops the poset cannot place — and neither
seal reaches the other, so the pair can never invert, whatever place the linearization gives each,
and the result is order-invariant. `canonicalKey`'s `seedRank` tiebreak still places a `reset`
lowest and a `restrict` highest among mutually-ready points (§2's canonical order), and the window
does not read that placement. Pinned by `CompositionPropertySpec`'s two "§12.13 list/map: an
incomparable same-payload reset/restrict pair is ONE seal read by reach" tests, each asserting the
floored, the clipped and the surviving contribution across every permutation of its inputs.

This is deliberately NOT a two-way seal — the hypothetical `strictly` reading, where a seal cancels
everything but its own payload (§11's deferred full two-way immutability, §12.1). A floor forbids
nothing above it and a lock forbids nothing below it, so an op that is neither strictly below the
floor nor strictly above the lock is reached by NEITHER. Agreement here is judged on the SEED payload
alone (`sameElements(seedElements)` / `mapSeedPayloadsAgree`), so two same-payload seals that differ
in their STICKY ops still compose the same way, with BOTH members' sticky ops inside the window.

**The fold reads the window by REACH.** The window used to be POSITIONAL:
`foldList`/`foldMap` step 1 took the FIRST `restrict` and the LAST `reset` in the linearization and
excluded every index outside that range. The two readings coincide whenever each seal front is a
SINGLETON — the common case, and every totally-ordered fold — but for two INCOMPARABLE same-payload
seals of ONE kind they diverge: only the tiebreak-first `restrict`'s (tiebreak-last `reset`'s) own
sticky ops survived, and its peer's were clipped (a second `restrict` landing above the range, with
no XC8 collision to catch it since the payloads agree) or floored, although nothing REACHED them.
Which one won was the contributor-id tiebreak's pick — deterministic, so the order-invariance sweeps
could not see it, and a tiebreak deciding a value is exactly what AD3/AD5 rule out.

The mechanism is §12.7's own: a reach-based floor/clip pair of SETS taken from the cell's OWN partial
order, not an index range. `sealWindowOf` (`ContainerFold.kt`) computes, for each descriptor, whether
some `reset` reaches it (floored) or it reaches some `restrict` (clipped); the structural inversion
(XC9/XM5) is "some `reset` reaches some `restrict`" and the XC8 collision is "two `restrict`s with
different payloads, one reaching the other". It consumes the SAME `Reaches` relation §12.7's removes
already used — `ContainerCellComposer` now materialises its `reachableBelow` mask for a cell that
carries a seal as well as for one that carries a `remove` (`consultsReaches`/`consultsReachesMap`),
and the composer's own scan-scoping windows — the cell's sticky-plane scan, the map cell's per-key
scan, and a nested leaf's `leafWindow` — are the identical `sealWindowOf` call rather than a
second, positional derivation that could drift. An unsealed cell reduces to the old contiguous
range exactly, and so does a cell whose points are all comparable to its only seal. A single seal
reads differently by reach where the linearization places an incomparable point on the side the
seal excludes. The positional window excluded that point, and the window by reach keeps it (§5.1
step 1). No golden moved with the change.

The window SIDECAR the reader surfaces (`WindowClip`: `floored at … — N contributions below
unobserved`, its `⌊`/`⌉` inlay chips, and `xdl.effectiveJson`'s `window` node) keeps its shape,
because it only ever carried COUNTS and ORIGINS, never index bounds: the counts are now the sizes of
the floored/clipped SETS (identical under a total order to the old `windowLow` / `lastIndex -
windowHigh`), and each origin names the seal credited with that exclusion — the highest `reset` /
lowest `restrict` that reached anything. With two incomparable floors the count covers their union
while the origin names one canonically: attribution is presentational (§2), and a LIST of origins
would change a version-frozen export shape for a fact the reader states as "unobserved", not as
"unobserved by exactly this one".

Pinned by `CompositionPropertySpec`'s six `§12.13` tests — for each container kind, two incomparable
same-payload `restrict`s (and the `reset` mirror) each keeping their OWN sticky ops while a peer the
poset genuinely places is still excluded, plus the COMPARABLE pair, which must keep losing its peer's
ops and did so before the fix too (it pins that the fix does not overshoot). `ReferenceContainerFold`
— the spec's independent transcription — reads the window by reach as well, so
`ContainerFoldPropertySpec`'s §12.7 sweeps, which drive both folds under a RANDOM partial order,
compare the two readings on every generated seal placement.

### 12.14 Rule paths — RESOLVED (owner rulings 2026-09-18, two rounds)

**Question.** A rule body's nested activation was keyed on the intermediate extension alone
(`t { outer { inner { x 1 } } }` → `(Outer, Inner)`), so `inner` activated wherever `outer` was
active on any carrier; a nested record body's leaves were keyed at the record's type scope
(`t { dep { version "1" } }` → `(Dep, version)`), so they reached every `Dep` and collided with
every other root's `dep { … }` in one cell. Reachable through `with` before extension
targets, the first became the ordinary case once `extension Inner for Outer` was legal.

**Round one.** Activations honour the rule's path; the record keying stays and the path RE-ROOTS
at a record body, for consistency with it.

**Round two, superseding.** Records are path steps too, and the model is the one §7's opening
already stated: a rule is a subtree anchored at its head, merged pointwise at every instance of
the head, every cell keyed `(head, path)`. The re-root is retired. The path stays because it IS
the merge's coordinate — "pointwise merge of the subtree at any matching `t`" is exactly one cell
per `(T, path, leaf)`, read by every ancestor head of the instance — so what changed is only that
a record is a step rather than a fresh root.

**Consequences accepted with the ruling** (each pinned by a golden):
- `svcA { dep { … } }` reaches svcA's `dep` only; two roots' nested bodies no longer collide
  in one `(Dep, leaf)` cell (they used to poison), and W-DEFAULT-REDUNDANT no longer fires across
  heads for them.
- A nested body no longer carries its head's rank type-wide: `svcA { dep { version "1" } }`
  beside `Dep { version "2" }` reads "1" at svcA's dep (path length) and "2" everywhere else,
  where the shared cell used to read "1" everywhere.
- `t { res { tags { append … } } }` composes with `Res { tags { append … } }` at `t.res`, not at
  every `Res`.
- A root-headed preset's nested record body reaches only the position it names inside the
  invocation (its `jvm { … }` no longer lands on a sibling `testJvm`).
- Value-position references re-root under the referencing property (presets-spec §17.5), so the
  reference and its plain-body twin still agree.
- The step is typed: a union-typed property's step carries the selected branch, and a container
  element starts a fresh chain (rules reach container content through ops or a record head).

**Precedence** is stated in §7.2 as the existing cell order with path length as a
same-contributor rank tier beneath layer and authority — never a read-time "farthest wins",
which would invert D2 and silently settle cross-plugin disagreements.

**Where it lives.** `:xdl-eval`'s `ActivationPath` (head + typed steps) and the single path-keyed
store in `DefaultsEnvironment` read by "every ancestor that is a head"; `EvaluatorImpl`'s chain,
pushed at property-record, union-branch and activation descents and started afresh at container
elements, maintained only when a defaults environment is in play; `:xdl-defaults`' one `CellTarget`
(a path), the engine's per-level demotion over every proper suffix (the type scope being the
empty path), `inheritLayer`'s re-rooting at both reference positions, and
`PresetActivation.mergedEnvironment`'s per-path closure.

### 12.15 Choices of the fold and its projection

The pure fold (`ContainerFold.kt`) and the projection (`ContainerProjection.kt`) make four choices
that no rule above decides. Each is stated here with the alternative it was chosen over.

1. **A union value at a map key is wrapped.** The contribution of a `[K: Union]` value is a
   `MapValueContribution.UnionValue`: its resolved branch, and the contribution of that branch. A
   record branch contributes its written leaves, and every other branch, a container included, its
   whole value. The alternative is to let the branch's contribution stand in place of the union
   value. With the wrapping, every mention at a key of a union type is the same case, whatever its
   branch. The fold and the composition then read one case of contribution for each key. A
   comparison of two union values reads the branch first, so a change of branch is found before any
   content is compared (§7).
2. **A scalar mention marks its seed with a flag.** A mention of a scalar value at a map key records
   whether it is an entry of the winning seed or a `put` (`ScalarMention.fromSeed`). The flag is a
   `Boolean`, and not the op of the dump (`CompositionOp`). The projection maps it to that op, so
   the vocabulary of the dump stays out of the fold.
3. **A lone seal is not a lone seed.** A cell whose only descriptor is a lone `seed` projects as a
   plain list or map (§8). Its contributor's value is then one literal, which a quick fix can write
   (`isLoneSeed` in `DescriptorEquality.kt`). A lone `reset` or `restrict` projects as a
   composition. The alternative is to read any lone seed-setting op as a plain value. A seal narrows
   the window of the fold, and is an op that the author wrote, not the short form of a value.
4. **A fold that cannot read the reach relation builds none.** A fold reads its `Reaches` for a
   `remove` or a seal (§12.7, §12.13). A map fold also reads it to test an order conflict (§6.1
   step 5), between the order edges of a payload or a `sort` of several keys. So `foldList` and
   `foldMap` compute the seal window only for a fold with a seal. A nested fold builds its projected
   relation only when one of its descriptors carries such an op, at any depth (`projectReaches`,
   `consultsReaches`, `consultsReachesMap`). Otherwise it takes the index order, which that fold
   never calls. The alternative, a closure for every nested fold, regressed `CompositionBenchmark` in
   `:benchmark` on its allocation (the measurement was not recorded). The corpus of that benchmark
   has no `remove` and no seal. The test for a nested map walks every depth, and not only the
   descriptors of the level. A level with none of these ops can nest a deeper map whose fold reads
   the outer relation.

### 12.16 A bare map literal is a `seed`, not a `put`

AP4 and AD1 stand for maps as for lists: a bare `[ k: v … ]` is a `seed` contribution. The
alternative weighed and declined reads a bare map literal as `{ put [ k: v … ] }`.

The two readings differ only on a cell with two or more seed-carrying points: two bare maps, or a
bare map and an explicit `seed`, `reset` or `restrict`. Where one bare literal is the only
seed-carrying point, the composed value, its keys, its removals and its poisons are the same under
both. Where they differ, the `seed` reading lets spelling decide the outcome:

- Two comparable contributors that write the same key of a `[String: Dep]` map, `Dep` a record:
  bare over bare replaces, and the lower payload is lost. Every pair in which either side writes
  `{ put … }` deep-merges the entry (§6.1 step 3, §7). Which case applies is decided by the lower
  contributor's spelling.
- Two incomparable contributors: bare and bare is the whole-cell poison XM4, while `put` and `put`,
  or a bare and a `put`, resolve key by key. The guard scenario "B9.1 GUARD XM4" of
  `composition-b9-merge.yaml` asserts the poison, and other scenarios write `{ put … }` to avoid it.

The reasons for keeping `seed`:

1. A bare literal means one thing for both containers. Under the `put` reading a bare list is a
   seed and a bare map a contribution of entries, a rule users learn per container.
2. A contributor replaces the bare payload of a comparable lower one by writing its own. Under the
   `put` reading that needs `reset`, which also floors away the lower explicit `put`s.
3. Keys left by a lower layer would persist silently. An author who writes `versions [kotlin: "2.0"]`
   expecting to own the map would still see the keys of a plugin below.
4. `[:]` would do nothing at all, which deepens the empty-seed trap of §4 before
   `W-COMPOSE-NONEMPTY-EMPTY-SEED` fires.
5. XM4 makes a person look at two plugins that each write a whole map, even when their keys are
   disjoint, where the `put` reading would merge them silently.

Lists could not follow in any case. No list op commutes with itself: two incomparable `append`s,
or two `prepend`s, are the poisons XC5 and XC6, since the order of their elements is undefined. A
per-container rule would read "a bare literal is the container's self-commuting op if it has one,
and `seed` otherwise". If the question comes back, that rule, and its cost in reason 1, is what to
weigh.

## 13. Related documents and build dependency

This spec is self-contained for *what the composition algebra is*. Its companion and source
documents — one of them a tracked **build dependency** any implementation plan must honor — are:

- **`docs/specs/defaults-as-typed-data.md` — a hard prerequisite (must be implemented first).** That design
  de-special-cases the `defaults { }` block: a defaults slot becomes an ordinary
  `defaults: [default]?` list of discriminated records, where `default` is a lowercase registry
  builtin meaning "typed quotation," recognized **type-directed** (by its declared `[default]` type)
  rather than by a magic name or AST node-kind. It adds two load-bearing restrictions — an R-class
  rule that `[default]` may only be declared on a root, and the **closure** C-rule that a rule
  body may not assign a `default`-typed property — and the **confluence** result this spec's §9
  depends on (extraction commutes with evaluation). **The container ops of this spec live as
  op-records inside quoted `[default]` rule bodies**; they have neither a well-defined input shape
  nor sound phase ordering without the typed-quotation representation and the closure invariants
  `defaults-as-typed-data` establishes. **The implementation roadmap is therefore ONE combined
  sequence: `defaults-as-typed-data` first, the six-op container composition on top.**

- **The base "defaults composition" design**, which this spec and its companions replace, is the
  source of the foundations restated in §2: the layers ladder and layer-dominance, authority as
  the plugin-reachability graph, intra-contributor specificity, the poison-is-data /
  detect-once-report-per-instance / unconditional-assembly-warning model, the two-stage monotonic
  tower build, contributor identity, and the `:xdl-defaults`→`:xdl-eval` dependency direction. §2 defines
  everything this spec uses.

**Lineage.** The "primary" design referenced in §1 is the earlier
marker-type approach (`ComposableList[T]` / `ComposableMap[K, V]`) that AP1 deletes. The seal-above
op `restrict` was formerly named `strictly` (a deferred "pin family" in earlier drafts), now
promoted into the core six-op vocabulary.

## 14. The data of a conflict diagnostic

A diagnostic of a conflict carries, beside its message, the facts that its message names. A
consumer such as a quick fix or the effective view reads them there, and never parses the message.
The alternative, a pattern over the text of the message, breaks on any change of wording. The
fields are declared on `EvalError`, `RegistryWarning` and `DiagnosticData`, whose doc comments
give each in detail.

- **Related locations.** Three diagnostics carry one related location for each contributor that
  their message names (`relatedLocations` in `EvalError.kt`). They are the error at the use of a
  poison, the error at the invocation of a poisoned preset, and the warning of a poison. A location
  is the contribution in its own document, such as the contributing assignment of a rule body or
  the key of a preset, labeled `conflicting default '<label>'`. A cross-document conflict can then
  be navigated. A contributor with no known document, such as a plugin that ships no source, gets
  none.
- **The payload of a poison at a use.** The error of `C-DEFAULT-CONFLICT` and of
  `C-DEFAULT-CONFLICT-LEAF` carries a `DiagnosticData.ConflictingDefaults`. It names the poisoned
  property, and the distinct literals that its contributors set, as candidates that a fix can write.
  Only a contributor whose value is one literal gives one. That is a primitive scalar or union
  value, or the seed of a container contribution that is a lone `seed` (§12.15). The error at a
  poisoned leaf gives none today, since a fix would write at the leaf's path, and the `TODO` of
  `DiagnosticData.ConflictingDefaults` marks it.
- **The escapes.** The payload lists, as tokens, the escapes that the detail of a container poison
  names (§5.4), in the order of the detail (`DiagnosticEscapes`). The tokens are `reset-above`, a
  `reset` at a strictly higher point, and `authority-edge`, an authority edge between the two
  contributors. They are also `opposite-plane`, the move of one side of a `prepend` or `append`
  clash to the other plane, and `specificity-rank`, a different rank for one of two rules of one
  contributor. A scalar poison lists none, since its escape is a witness (§2). A structural poison
  lists none, since it has no escape (§5.4).
- **The place of a property the tree leaves out.** A poisoned scalar cell, or a whole poisoned
  container cell, leaves its property out of the effective tree. Its payload then holds the path
  of names from the root to the property, the contributors and the detail of the poison. With
  them, the effective view marks the property as it marks a poison node of the tree. A poison
  reached through an element of a list or a map has no such path, since an element has no name.
- **The `remove` of the configuration.** A composed container records whether the
  configuration's op record names a `remove`, and the range of the last one
  (`EffectiveComposition.configWroteRemove`). The removed items alone cannot tell a `remove` that
  matched nothing from no `remove`. With the flag, a `remove` that matched nothing can be shown as
  a no-op.
