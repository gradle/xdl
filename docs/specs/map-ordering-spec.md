# Map entry ordering (spec)

**Status: DECIDED (2026-11), IMPLEMENTED.** This spec owns the contract for how a composed
`[K: V]` map's **entry order** is determined. It is the detailed home of what
`reaction-dispatch-order.md` D2 summarizes and what `composable-defaults-spec.md` §6.1 step 5 defers
to; `ContainerFold.foldMap` composes entry order from the order edges, the `sort` op is live, and
an incomparable same-layer order conflict poisons the cell's order. Map entry order is a dispatch concern because
record-valued map entries are visited in entry order within a plugin's pass — the
layout-independence framing lives in `reaction-dispatch-order.md` and points here for the rule.

The code does not meet the spec today where §1 and §3 say so, each with the declaration that has
the deviation or the section of `docs/specs/composable-defaults-spec.md` that names it. §1 states
two open questions, with the code's present behavior.

> A section reference with no path, §1 to §3, is to this spec. The taxonomy / axiom labels
> (`XM3`, `XM4`/`XM5`, `XM6`, `AD4`) are `composable-defaults-spec.md`'s; the map composition
> algebra this ordering sits on top of is defined in its §6.

## 1. The contract

**Map entry order carries meaning and is composed from explicit ordering constraints
over an insertion-order default.** A map's entry order is a fact about the value, like a list's
element order — the difference being that a map's order is *composed* across contributors rather
than taken from a single sequence. Everywhere a map surfaces — dispatch (record-valued entries
visited in entry order within a plugin's pass), `EffectiveValueNode.asMap`, and the dump — it
presents a **deterministic, layout-independent, contractual** order; it is never freely reordered
by the dispatcher and never sorted by key. This **resolves** the former open question (how
composed layers' orders are reconciled); the contract and worked examples are below (§2).

**Any multi-key map payload carries ordering; `sort` adds ordering without keys (maps only —
lists keep `composable-defaults-spec.md` §5's data + prepend/append model).** A payload with
**two or more keys** written in it — a `seed` (a bare `[ k: v … ]` literal is a `seed`), a `put`, or
a `reset`/`restrict` payload — imposes an **all-pairs transitive** ordering over those keys in
written order: `[a, b, c]` means a<b, a<c **and** b<c, not only the adjacent pairs. (All-pairs is
load-bearing: a contributor's a<c must survive even when a higher-priority `remove` strikes the
intermediate b, so an adjacent-only reading would silently lose it.) A single-key payload imposes no
ordering — it contributes its key to insertion order and nothing more.

- **`put [k1: v1, k2: v2, …]`** adds or updates keys (the existing additive map op, §6 of
  `composable-defaults-spec.md`) and carries ordering as above. To add several keys *without*
  constraining their relative order, put them one key at a time (or let insertion order place them).
  The code does not meet this today for the `put`s, or the `sort`s, of one op record: it joins their
  payloads into one key sequence, so their keys take order edges across the ops (the first `TODO` of
  `parseMapOpRecord` in `EvaluatorImpl.kt`).
- **`sort [k2, k1, …]`** is **ordering-only**: it contributes the same all-pairs transitive edges
  over the keys it names but never adds a key or affects presence. A sort edge whose endpoint is
  not in the final key-set is dropped (the constraint is a no-op); a `sort` of a rule naming a key
  that **no** contribution ever put raises the W-class no-op warning `W-COMPOSE-NOOP-SORT` (the
  ordering twin of `remove`'s `W-COMPOSE-NOOP-REMOVE`). A `sort` of the configuration raises none,
  as a `remove` of the configuration raises none (`composable-defaults-spec.md` §11). The code does
  not meet this today for a `sort` in a nested fold, that of the map value of a key or of a map leaf
  of a key's record value. Only the `sort`s of the cell's own fold warn. `resolveMapCell` in
  `DefaultsEngine` marks it with a `TODO`.

  Which writes count as a put for that warning is an open question. The code counts the writes of
  the winning seed and of the `put`s of the window, a write that a `remove` strikes included
  (`NoopSort` in `ContainerFold.kt`). So it warns for a key written only in a losing seed, or in a
  contribution sealed away. The key is written in such a contribution, which contributes no keys to
  the map (below, "no ghost order"). Whether such a write counts as "ever put" is undecided.

**Single-source maps keep their written order.** A `[ k1: v1, k2: v2, … ]` literal with no
defaults composing into it surfaces its entries in source order, everywhere they surface — the
literal is one multi-key `seed` whose key sequence is its own uncontested all-pairs ordering, so it
is honored verbatim. This is what the evaluator already does; it is now a *consequence* of the
general rule, not a special case.

**Default order is insertion order.** A surviving key that no constraint pins lands at its
**insertion position**: the order in which keys are **first mentioned scanning contributions
low→high** in the fold's priority order (base layers first, higher layers appending their new keys
after; within one contributor, its own written order). Insertion order is the tiebreak that places
unconstrained keys and breaks ready-set ties in the topological sort — a pure fallback, never a
hard constraint, so it never itself conflicts. The resulting order is **contractual** (a documented
function of the contributors and their constraints), replacing the earlier design's explicitly
non-contractual unordered-key position.

**Composing constraints across layers — higher wins.** The order edges — from every surviving
multi-key payload (the winning `seed`, the surviving `put`s, and any `reset`/`restrict` payload)
and every `sort` — form one hard-constraint graph. Edges accumulate in **descending fold priority**
(the contributor order of `composable-defaults-spec.md` §2 — layer-major, authority-topological,
specificity rank — highest-first; within one contributor, its own source order). An edge that would
contradict an already-accepted, **strictly-higher-priority** edge (comparable by *any* axis — layer,
authority, or same-contributor rank) is **dropped**: a lower-priority ordering never overrides a
higher one. This is cross-layer "higher takes precedence," and it reuses the exact partial order
that governs `remove` reach (`composable-defaults-spec.md` §12.7) and per-key value poison (XM3).
The accepted (acyclic) edge set is linearized by Kahn's algorithm, ready-set ties broken by
insertion order.

**Only contributions that reach the composed key-set contribute edges — no ghost order.** An
order edge is read from a payload only when that payload actually reaches the fold: the **winning
seed**, each **surviving `put`**, and each in-window `sort`. A seed that a higher seed/reset/restrict
**overwrote** (a *losing* seed contributes no keys, §6/§6.1 step 3 of `composable-defaults-spec.md`)
contributes **no** edges — even for a key that is present via some other contribution — and a
contribution a `reset`/`restrict` **sealed away** likewise contributes none; an edge whose endpoint
was struck by `remove` or is otherwise absent from the final key-set is dropped. So overwriting a
map's value also overwrites its order: the lower seed's sequence cannot linger as a phantom
constraint once its value is gone (worked in §2 Case E). The code does not meet this today for a
losing seed (`composable-defaults-spec.md` §6.1 step 5).

**Same-layer conflict is an error.** When two contradicting edges come from points the fold's
partial order **cannot separate** — same layer, no authority/dependency edge between the plugins,
different contributors — neither dominates, so there is no principled winner. This **poisons the
map cell's order**, the direct analogue of XM3's per-key value conflict (highest-priority wins;
incomparable → poison) applied to "which key comes first." The poison is recorded with a W-class
compose warning at assembly and, if the final instance **materializes** the map, raises a located
error naming the conflicting constraints and the resolution: **remove the conflicting order in the
layer, or pin the preferred order in a higher layer.** The *values* still fold (map value equality
stays order-insensitive, AD4), but a map with no defined order cannot be presented, so the cell
errors — the same lazy-poison model as the seal conflicts XM4/XM5 (a poison errors only if the
instance materializes it). The code does not meet this today in two cases where the
configuration's order edges take part (`composable-defaults-spec.md` §6.4).

**A cycle through both a strictly-higher edge and an incomparable one is an open question.** Take
the other edges of the cycle that an arriving edge would close. When one of them comes from a point
strictly above the arriving edge and none from an incomparable point, the arriving edge is dropped
("higher wins", §2 Case C). When one comes from an incomparable point and none from a point strictly
above, the order is poisoned (a same-layer conflict). A cycle can hold both an edge strictly above
the arriving one and an edge incomparable to it, and which rule applies is undecided. The code poisons it, since a path that closes the cycle
holds an incomparable edge (`resolveMapEntryOrder` in `ContainerFold.kt`). Its message then calls
every contributor it lists incomparable, a strictly-higher one included (`renderMapOrderConflict`).

**A self-contradiction is a located error at the descriptor.** A cycle formed entirely by **one
contributor's own** constraints — one rule carrying `put [a, b]` and `sort [b, a]`, say — is
reported immediately as a located error at that rule, independent of the cross-contributor poison
above. It is an author bug (a contradiction written in one place), the ordering twin of
`composable-defaults-spec.md` §4's existing rule that one descriptor's own `seed` and `put` may not
both mention a key — not a coordination failure between layers. The code does not meet this today
for a key sequence that contradicts itself when the op record has no other sequence
(`composable-defaults-spec.md` §4).

**Order is semantic for presentation, not for value equality.** Entry order governs how a map is
*presented and iterated*; it does **not** enter value equality. Two map cells with the same
keys→values are equal regardless of order, and two contributors writing the same keys→values
**agree on value** (never poison on value — the per-key fold's value-equality is order-insensitive,
`composable-defaults-spec.md` AD4). What AD4 no longer exempts is **ordering**: when incomparable
contributors assert *contradicting* orders through any multi-key payload (`seed` / `put` /
`reset` / `restrict`) or a `sort`, they conflict on order even though they agree on value — two
incomparable plugins that bare-seed the same keys in opposite orders poison on order, exactly as two
conflicting `put`s do. Agreement stays free where the orders *agree* — two
contributors both writing `[a, b]` simply reinforce a<b.

## 2. Worked examples

One `[String: String]` map cell, composed across layers. The examples exercise `put`/`sort`/seed
ordering, the insertion-order default, cross-layer "higher wins," unrelated keys placed by
insertion-order tiebreak, the incomparable same-layer conflict, a higher seed overriding a lower
`put` (Case D), and an overwritten seed leaving no ghost order (Case E).
(`composable-defaults-spec.md` §6.3 forward-references this section for the case where a
higher-priority sequence overrides a lower one.)

Contributors low→high: two **incomparable** plugins `com.a` and `com.b` (same layer, neither
depends on the other), then `settings`, then `config`.

**Case A — cross-layer override (higher wins).**

```
schema:            menu: [String: String]
com.a (plugin):    menu { put [file: "", edit: "", view: ""] }   // file<edit, file<view, edit<view
settings:          menu { sort [view, file] }                     // view<file
```

Edges accumulate highest-first. `settings.sort` is the higher layer, so `view<file` is accepted
first. Then `com.a`'s edges, in its own source order:

- `file<edit` — no cycle with `{view<file}` → **accepted** (`view<file<edit`).
- `file<view` — contradicts `view<file` (a 2-cycle) and `com.a` is strictly lower → **dropped**.
- `edit<view` — would cycle (`view<file<edit`, then `edit<view` closes it) → **dropped**.

Accepted acyclic set `{view<file, file<edit}` linearizes to **`view, file, edit`**. The settings
layer's `view`-before-`file` flips `com.a`'s file-first ordering; `com.a`'s uncontested `file<edit`
survives. All three keys are present, each value `""` (agreement, no value poison).

**Case B — incomparable same-layer conflict (error).**

```
schema:            menu: [String: String]
com.a (plugin):    menu { put [file: "", edit: ""] }   // file<edit
com.b (plugin):    menu { put [edit: "", file: ""] }   // edit<file
```

`com.a` and `com.b` are incomparable (same layer, no dependency edge). `file<edit` and `edit<file`
form a 2-cycle between points the fold's partial order cannot separate — neither dominates. The
**values agree** (both `""`, so no XM3 value poison), but the **order is poisoned**. The assembly
phase records a W-class compose warning; if the instance materializes `menu`, it errors:

```
map 'menu' has no defined entry order: "file" → "edit" → "file" forms a cycle:
  com.a requires "file" before "edit"
  com.b requires "edit" before "file"
the contributors are incomparable (same layer, no dependency edge between them).
Remove the conflicting order in one plugin, or pin the order in a higher layer (e.g. a settings 'sort [...]')
```

The warning of the assembly phase has the first four lines, with no period after the fourth.

The message **names the whole cycle, not just two contributors**: the first line is the key loop as
an arrow summary (`"file" → "edit" → "file"`), and each following line attributes one hop to the
plugin that requires it. For a *transitive* cycle across three plugins — `com.a` requires `a<b`,
`com.b` requires `b<c`, `com.c` requires `c<a`, all incomparable — the summary is
`"a" → "b" → "c" → "a"` and all three constraints are listed, where a two-contributor message would
have silently dropped `com.b`'s `b<c` edge (the one that makes it a cycle rather than a direct
contradiction). The cycle is rotated to start at the key earliest in insertion order so the summary
is stable and reads "first-mentioned key → … → back to it."

Adding a higher-layer `settings: menu { sort [file, edit] }` resolves Case B exactly as Case A
resolves its conflict — the higher edge is accepted and the incomparable pair no longer decides.

**Case C — cross-layer conflict with unrelated keys (higher wins, no error).** Two `put`s at
*different* layers whose key sequences overlap *and* each carry a key the other does not — so the
merge must override the conflicting order, keep the compatible order, and still place the two
unrelated keys deterministically.

```
schema:            menu: [String: String]
com.a (plugin):    menu { put [a: 1, b: 2, c: 3] }     // a<b, a<c, b<c
config:            menu { put [c: 30, a: 10, d: 40] }  // c<a, c<d, a<d
```

Edges accumulate highest-first. `config` is the higher layer, so its edges are accepted first:
`{c<a, c<d, a<d}`. Then `com.a`'s edges, in its own source order:

- `a<b` — no cycle with the accepted set → **accepted**.
- `a<c` — contradicts the higher `c<a` (a 2-cycle), and `com.a` is strictly lower → **dropped**.
- `b<c` — closes the cycle `b<c<a<b` through the higher `c<a` and the just-accepted `a<b` → every
  other edge of the cycle is `com.a`'s own or strictly higher, so the lower arriving edge yields →
  **dropped**. (A cycle that also held an incomparable edge is the open question of §1.)

Accepted acyclic set `{c<a, c<d, a<d, a<b}`. Kahn emits `c` (in-degree 0), then `a`; now **both `b`
and `d` are ready** — no surviving edge relates them (they never co-occur in one `put`), so the tie
breaks by **insertion order** (keys first-mentioned low→high: `com.a` gives `a, b, c`, then `config`
adds `d` → `a, b, c, d`), placing `b` before `d`.

```
entry order:  c, a, b, d
values:       {a: 10, b: 2, c: 30, d: 40}   (per-key higher-wins: config's a=10, c=30; b, d uncontested)
```

What this shows: `config`'s `c<a` flips `com.a`'s `a<c` (cross-layer, higher wins — no error,
because the pair is comparable by layer); `com.a`'s uncontested `a<b` survives; the unrelated keys
`b` (plugin-only) and `d` (config-only) are pinned by the surviving constraints (`a<b`; `a<d`, `c<d`)
and, where those leave them tied, by insertion order. Had these two `put`s instead been at the
**same** layer with no authority edge, the `a<c`-vs-`c<a` contradiction would be the incomparable
conflict of Case B (order poison) rather than a silent override.

**Case D — a higher-layer seed overrides a lower-layer `put`'s order.** A bare literal is a `seed`,
and a multi-key seed carries hard ordering, so a higher layer can reorder a lower `put`'s keys with
nothing but a literal.

```
schema:            menu: [String: String]
com.a (plugin):    menu { put [a: 1, b: 2] }   // a<b
settings:          menu [b: 2, a: 1]           // bare literal = seed (higher layer) → b<a
```

The higher `settings` seed contributes `b<a`, accepted first. `com.a`'s `put` contributes `a<b`,
which contradicts it and is strictly lower → **dropped**. The seed is porous, so the `put` still
survives for *value* (here both agree on `a: 1, b: 2`), but the higher seed's order wins:

```
entry order:  b, a
values:       {a: 1, b: 2}
```

So `settings` reorders the map by writing a literal — no `sort` needed; a bare literal and an
explicit `settings: menu { sort [b, a] }` do the same thing here.

**Case E — a seed overwritten by a higher layer leaves no ghost order.** When a higher layer
*replaces* the seed, the overwritten seed contributes neither value nor order — its key sequence
cannot survive as a phantom constraint.

```
schema:            menu: [String: String]
com.a (plugin):    menu [a: 1, b: 2]        // seed: a<b
settings:          menu [b: 20, c: 30]      // seed (higher) WINS the seed competition
```

Both are seed-setting ops; `settings` is higher, so it wins the seed and `com.a`'s is a **losing
seed**, which contributes no keys (§6/§6.1 step 3 of `composable-defaults-spec.md`) and therefore no
order edges. `a` is gone (it existed only in the overwritten seed), and the `a<b` edge is never
read from a losing seed:

```
entry order:  b, c
values:       {b: 20, c: 30}
```

The lower seed's `a<b` leaves no trace — overwriting the value overwrote the order with it. The same
holds if `settings` instead sealed `com.a` away with `reset [b: 20, c: 30]`: a sealed-below
contribution contributes neither value nor order. The only way `com.a`'s order would survive a
higher seed is through a surviving **`put`** (a porous seed does not seal a `put` away) — and then
its order composes with `settings`' by higher-wins, exactly as in Case D.

## 3. Implementation status

**Implemented.** Single-source order is what the evaluator produces for a lone literal. The
composed-cell ordering — the payload/`sort` edge merge, the insertion-order linearization, and the
incomparable-conflict poison — lives in `ContainerFold.foldMap` (the all-pairs edge build +
highest-first acceptance + Kahn linearization in `resolveMapEntryOrder`); `:xdl-defaults`'
`ContainerCellComposer` carries the resulting `orderPoisons` on the composed cell, the conflict of
the cell and those of its nested map values, each a poison apart from the leaf poisons of the map,
so that a reader of a cell that has both reports both (`MapOrderPoison`).
`EvaluatorImpl.projectMapProperty` raises the per-instance order error when an instance materializes
a conflict that the configuration does not resolve (`composable-defaults-spec.md` §6.4 states two
cases the code does not meet). `EvaluatorImpl.evaluateMap`, `asMap`, and the dumper iterate the
entries as produced; the ordering is **presentation** order only (a `remove`'s reach stays on the
fold's partial order, `composable-defaults-spec.md` §12.7, never the entry-order linearization). Map
entries stay **un-shuffled in `DispatchOrderPermutationSpec`** — map order is semantic, so shuffling
a composed map's source would be a semantic change, not a layout one. Descriptor dedup
(`DescriptorEquality`) is order-aware: two descriptors equal in value whose key sequences contradict
stay two descriptors and are not deduplicated into one, so the fold has both sequences and reports
their order conflict rather than swallowing it.

**Every multi-key payload carries order, not just `put`.** `foldMap` composes order edges from every
in-window seed (and `reset`/`restrict`), not only the value-winning one, so two incomparable bare
seeds in opposite order poison exactly as two conflicting `put`s do (§1). It also takes the edges of
a seed that a higher seed-setting op beats, against §1's "no ghost order"
(`composable-defaults-spec.md` §6.1 step 5 states the deviation).

**A nested `[K: [K2: V2]]` inner-map order conflict stays local**, as a conflict of values stays
local to its leaf (`composable-defaults-spec.md` §6.4, XM3). Each nested map value carries its own
conflict from the recursive fold; `ContainerCellComposer` collects them onto the cell keyed by path
(alongside the whole-cell one), so the error names the key (`map 'm' key "k" has no defined entry
order: …`) and — unlike a whole-cell conflict, which omits the property — leaves the outer map
present, its inner map rendered in fallback order. The code does not collect every nested conflict
today, in two cases. It does not enter the record value of a `[K: Record]` map, so the order
conflict of a map in a leaf of such a record gives no warning and no error, and the dump renders its
keys in the fallback order. And it does not enter the map values below a nested map that has a
conflict, so with conflicts at `k` and at `k.x` only the one at `k` is reported.
`collectNestedOrderPoisons` in `ContainerCellComposer` marks both with a `TODO`. The configuration,
above every rule, may resolve any of them (whole-cell or nested) with a higher-priority order at the
use site, including a `reset` that floors the conflict away and re-seeds.
