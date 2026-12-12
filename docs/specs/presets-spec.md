# Presets — named, opt-in defaults layers (spec)

**Status: normative, implemented**, with the deviations that §5.1, §6.1, §6.3, §6.4, §7, §14,
§17.3, §17.4 and §17.5 state, and the open questions of §5.1, §6.3, §7, §9, §11 and §17.2. The
decisions of §12 hold, as §14 and §17 amend them.

A preset is a **defaults rule with a name, whose application is gated by invocation instead of
being ambient**. Everything defaults already define — quotation typing, type-directed extraction,
kind-aware head resolution, eager body validation, layers × authority composition, the container
algebra, poison-as-data, provenance — applies verbatim *within* a preset name. Presets add exactly
three new semantics: a **name-resolution rule** at `NamedBlock` head positions, an **activation
priority** in the existing two-axis order, and a **provenance case** carrying the name. This
document specifies those three and the composition of the name table itself; it changes nothing
in the base model it sits on.

This spec builds on `docs/specs/defaults-as-typed-data.md` (the §0 base model: scopes, layers,
authority, specificity, cells, poison, diagnostic classes, the quotation invariants — all reused
here by reference and NOT restated) and on `docs/specs/composable-defaults-spec.md` (the
container algebra its §5/§6 folds define). Vocabulary from both is used without redefinition.

## 0. What presets are (and are not)

Given the schema

```schema
root JavaLibrary {
  javaLib {
    javaVersion: Int = 11
    debug: Bool = true
  }
}
```

and the build-level configuration

```configuration
// settings.gradle.xdl
settings {
  presets [
    java17Lib: javaLib { javaVersion 17 }
    java21Lib: javaLib { javaVersion 21 }
  ]

  defaults [
    javaLib { debug false }
  ]
}
```

a project opts into a preset by invoking its name at head position:

```configuration
// core17/build.gradle.xdl
java17Lib {}
```

whose effective definition is a plain `javaLib` definition:

```
javaLib (root JavaLibrary)
  javaVersion: Int = 17 (settings preset 'java17Lib' for root javaLib)
  debug: Bool = false (settings default for root javaLib)
```

**A preset is configuration-only.** The name exists only *between configuration documents*,
mediated by the defaults environment. It is not a schema entity: no facade is generated for it, no
reaction can bind to it, nothing about it crosses the wire formats, and the effective definition
it produces is indistinguishable from one written without it (except in provenance). Reactions
bound to `JavaLibrary` fire identically for `java17Lib {}` and for a hand-written `javaLib {}`.

**A preset is not a root.** It cannot declare properties; its body is a defaults layer over an
existing scope, not new surface.

## 1. The guiding principle: anonymous = ambient, named = addressable

The `default` builtin already exists as the typed-quotation element type of `[default]` lists.
Presets reuse it at **map-value position**: `[String: default]`. The two positions carry a
principled semantic split:

- an **anonymous rule** (a `[default]` list element) applies by *matching* — trait and
  trait-intersection heads make sense because the rule finds its carriers ambiently;
- a **named rule** (a `[String: default]` map value) exists to be *invoked* — and invocation
  requires a concrete, instantiable target.

Roots, extensions, and records are exactly the instantiable scope kinds; traits and
intersections are exactly the matching-only ones. Hence §4's head restriction is a consequence of
position, not an arbitrary carve-out — and "well-formed preset" and "invocable preset" are the
same predicate.

## 2. Schema surface

One bootstrap trait, mirroring `Defaults`:

```schema
trait Presets {
  presets: [String: default]?
}
```

carried by the same bootstrap roots that carry `Defaults` (`Settings`, `PluginDescriptor`). No
schema-language change: `default` is already a registry builtin; the new acceptance is the type
position `ResolvedMap(String → ResolvedDefaultRule)`. (`PluginDescriptor` was named
`PluginDefaults` until 2026-09-01, and the two capability traits were `DefaultsContributor` /
`PresetsContributor` until 2026-09-02; the `@PluginDefaults` annotation on the generated carrier
keeps its own name.)

**R-class declaration-site rule, generalized.** The existing rule — a `[default]`-typed property
may only be declared as a direct property of a root (directly or trait-merged) — generalizes
by predicate to every **quotation-typed** property: a type that mentions `default` (`[default]`
or `[K: default]` with `K = String`) is declarable only on a root. All other `default`
positions stay rejected exactly as today (bare scalar, union branch, map key, nested composites).
Trait-gating remains the control knob for who may declare presets: the bootstrap decides by
choosing which roots carry the trait.

## 3. Configuration surface: zero grammar change

Neither parser changes; this is the defaults-as-typed-data story repeating.

- **Declaration** is an ordinary map literal: bare-identifier keys are the one legal bare-ident
  position (`java17Lib:`), string keys are primitives, and each value is a `NamedBlock` at value
  position — all existing grammar.
- **Invocation** is an ordinary `NamedBlock` at any of its three existing positions (§6). Whether
  the head resolves to a schema name or a preset name is semantics, not syntax. Whether a list
  element and a map value are invocation positions is open (§11).
- **The declared type disambiguates**, exactly as for `[default]`: the same text under a
  `[String: Record]`-typed property is an ordinary map of records.

## 4. Named rules: heads, keys, validation, closure

**Heads must be concrete**: a named rule's head resolves in the kind-aware widened namespace of an
anonymous rule's solo head (defaults-as-typed-data §3.1), and must resolve to a root, an extension,
or a record (both spellings for a root or an extension). A head that matches only traits, and a
compound head (`A & B` — an intersection is a trait construct), are located C-PRESET errors at the
head (`a preset head must name a root, extension, or record; 'X' is a trait`, and
`a preset head must be a single root, extension, or record name; 'A & B' is a trait intersection`).
A head that matches a trait and a concrete declaration, or two concrete declarations, is the
located ambiguity error of an anonymous rule's head. The composition of the table checks these (`resolvePresetHead` in
`DefaultsEntryResolver`) and reports them with the errors of an unresolvable anonymous rule head.
The evaluator resolves the head of a rule that the table did not compose as it resolves an ambient
rule's head, and embeds that rule in the effective tree (defaults-as-typed-data §4.4). Consequence:
the "never-invocable preset" diagnostic cannot exist — the situation is inexpressible. §17.3 lets a
head name another preset.

A head may also be written QUALIFIED, `a.JavaLibrary { … }` (defaults-as-typed-data §3.1). A
qualified head resolves ABSOLUTELY, by DECLARED qname over the same concrete kinds — never by a
block name (`a.javaLib` is an unknown target whose did-you-mean is the declared qname,
`a.JavaLibrary`) — so it names at most one declaration and never widens; a qualified TRAIT gets the
trait-head error above. It never consults the preset table (§6.1): a qualified head can therefore
never refine another preset (§17.3), and one that misses is the ordinary unknown-target error, its
did-you-mean drawn from the package written in it.

The scan reads the SAME namespace an anonymous rule's solo head does, QUOTATION-ONLY exclusion
(defaults-as-typed-data §3.1) included — so a user's own `record Defaults` is reachable here exactly
as it is there, rather than permanently ambiguous against the bootstrap trait. A head naming ONLY
such a trait still gets the trait-head error above, which stays the better message at this position;
nothing else moves, a quotation-only trait having never been a legal preset head.

**Keys must be invocable names.** A preset key must lex as a configuration-language identifier
(`[a-zA-Z_][a-zA-Z0-9_-]*`); a string key that does not (e.g. `"my lib!"`) could never appear at
head position and is a located C-PRESET error at the key. Bare-identifier keys are automatically
valid. Duplicate keys within one map literal follow the ordinary map-literal duplicate-key rule.

**Eager validation is total.** A named rule's body validates eagerly against its target scope
(sub-evaluator, empty environment, located errors at the rule) — and because the head is
concrete, validation is *complete*: unknown properties, type errors, and extension applicability
all surface at the map entry, before anyone invokes it. Named rules get strictly stronger
definition-site guarantees than ambient trait rules (which can only be checked against the
trait's own property set).

**Closure, both directions.** The rule-body closure generalizes by the same predicate as §2: a
quoted rule body (anonymous or named) may not *assign* any quotation-typed property — no
defaults-about-defaults, no presets-in-defaults, no defaults-in-presets, no presets-in-presets.
The *invocation* half of the closure — originally absolute (§12) — is relaxed by §14: a named
rule's body may invoke a preset, resolved at COMPOSE time over a topologically ordered,
cycle-poisoned reference graph (§14). Expansion remains non-recursive at
invocation by construction — layers are flat once composed — and cycles are detected and
poisoned where they are written. Together with quotation and the standing assignment half, the
§4.3 confluence DAG of defaults-as-typed-data survives with §14's one added lemma (§9).

## 5. Composition of the name table

The `presets` slot is a **declaration slot** like `defaults` — extracted per document
(type-directed, §9), not folded as config data. Extraction yields **named rules**, each tagged with
its preset name (`NamedRule`). A contribution carries them apart from its anonymous rules
(`Contribution.presetRules`), and the composition of the table composes them per name, apart from
the cells of the environment (`PresetComposer.compose`).

### 5.1 Per-name composition

All contributions for a name `N` form the same poset every cell already lives in — layers
(total, comparable) × authority (partial, within a layer). Composition of `N`:

1. **Heads must agree to merge.** Partition the points by head (the resolved scope key, so the
   two spellings of one scope cannot split a name):
   - **Same head everywhere** → the bodies **deep-merge per-leaf** (§12): decompose each body
     into cells at rule paths *inside the name's layer* — including nested records and extension
     activations, exactly per composable-defaults-spec §7 and §7.2 — then resolve each cell with
     the unchanged scalar-cell algorithm: highest layer wins the leaf, authority antichain within
     it, incomparable disagreement poisons **that leaf only** (the per-leaf locality of
     composable-defaults-spec §6.4), agreement dedups, disjoint leaves union. A container-typed
     leaf folds per the §5/§6 algebra among the name's own points.
   - **Different heads, comparable** → the higher point **replaces the name wholesale** (the
     lower body targets a different scope; merging is meaningless). Precisely, the reset-window
     analogue: if the maximal antichain of `N`'s points does not agree on one head, the name is
     poisoned (next bullet); otherwise the winning head's **mergeable set** is every point with
     that head NOT dominated by a foreign-head point — a foreign-head point floors everything
     strictly below it, exactly as a `reset` floors a container fold. (So with `A ‹ B ‹ C` where
     `A`/`C` share a head and `B` redefines it, `C` stands alone: `B`'s replacement wiped the
     name, and `C`'s redefinition starts fresh above it.)
   - **Different heads, incomparable** → the **name is poisoned whole** (a head conflict is a
     value-identity conflict, like a seed conflict).
2. **Poison is data.** A leaf-poisoned name still composes and invokes; the poisoned leaf
   projects as an `EffectivePoison` and raises the located C-error only if it survives to
   projection (a config assignment of that property floors it — §6.3-style escape). A
   whole-poisoned name fails at *invocation* with a located C-PRESET error naming the
   conflicting contributors; projects that never invoke it are unaffected. Either poison emits
   one unconditional W-class warning at compose time (the `W-DEFAULT-CONFLICT` shape, preset
   flavored).
3. **Shadowing.** At head resolution schema names always win (§6.1), so a preset named after a
   root/extension block name (or a record name usable at its positions) is dead: W-class at
   compose — *"preset 'javaLib' is shadowed by root block name 'javaLib' and can never be
   invoked or referenced"* (§17.4) — the extension-block name-collision (W1) shape. The
   composition still composes the name. The code does not meet this today at an activation
   position, where such a preset still has an effect (§6.1).

   Which names shadow a preset at which position is open in two cases. The composition warns of a
   preset named after any root, extension or record that a bare rule head would name
   (`firstConcreteMatchLabel` in `DefaultsEntryResolver`), but two positions do not read that name:

   - At a union-typed property, a typed head names a record branch first, so a branch's name
     shadows a preset there. At a record-typed property, typed-record syntax is refused, so the
     evaluator reads a typed head only in the table (`evaluateRecordValueNamedBlock` in `:xdl-eval`). A
     preset named after the record, `Dep: Dep { … }`, is then invoked there by `dep Dep { }`.
   - A top-level body names a root only by its block name, and an activation position names an
     extension only by its block name. A preset named after the declared name of a root,
     `JavaLibrary: javaLib { … }`, is then invoked by `JavaLibrary { }`, and a preset named after the
     declared name of an extension, `Audit: audit { … }`, by `Audit { }` in a body that the
     extension applies to. A rule head reads declared names, so `JavaLibrary` written in the head
     of a named rule names the root.

   The warning then says that such a preset can never be invoked, and a configuration invokes it. A
   named rule's body reads a name at such a position as a configuration does (`valueReference` and
   `handleUnknown` in `DefaultsEntryResolver`). A shadowed name is not a reference site, so no edge
   orders it before the referencing name (§14). The reference resolves when the composition has
   composed the shadowed name already, and is an error otherwise, so the result depends on the order
   in which the names compose. Whether a record's name should shadow a preset at a record-typed
   property, and a declared name at a position that reads only block names, is an open question.

The result per name: the target head + a composed cell layer (scalar cells, container point
blocks, presence cells, extension activations) + optional poisons — a **preset
layer**, precomputed once when the environment freezes, immutable thereafter (the
frozen-environment / parallel-evaluation discipline is unchanged).

### 5.2 Table administration ops — deferred

Because the slot is a declaration slot and not config data, the map algebra's `remove` / `reset`
/ `restrict` ops do NOT automatically apply to the table. Redefinition-by-layer covers the main
administrative need (settings redefining a plugin's preset name wins comparably); *deleting* a
name outright is deferred (§11) pending a real need — it would be a small, self-contained
extension of the extraction (op-records in the slot), not a redesign.

## 6. Invocation

### 6.1 Name resolution

At every `NamedBlock` head position, resolution order is: **schema names first, preset table
second**. Presets are config-minted, second-class names — they can never shadow a root or
extension block name, a record type, or a union branch. The table consulted is the composed
environment's (§5); the lookup happens only after schema-name resolution fails, so the
no-preset path is byte-identical to today's (hot-path guard). A position reads only the schema
names it can take: at a record-typed property, a typed head names no schema declaration, and a
top-level head or an activation position reads a root or an extension only by its block name. §5.1
states the presets that the composition then warns of though a configuration invokes them, and the
question they leave open.

"Fails" means the name matches NO schema declaration, not that it fails to name exactly one. A
shared block name written bare selects none of its declarers, and a top-level head spelling it is a
located ambiguity error (`docs/specs/root-block-names.md` §2.2 and §6.1). But it is still a schema
name. So a preset spelled like the block name is shadowed (the §5.1 warning,
`shadowed by root block name 'app'`) and never invoked, at the top level or at a rule head. A
qualified head never reaches the table either, preset names being bare — not at the top level
(`a.app { … }`, which names the root package `a` declares with that block name), not at value or
activation position, and not at a named rule's head (§4).

`:xdl-eval` stays `:xdl-defaults`-free through the **`PresetResolver`** interface, as `DefaultsRuleResolver`
keeps the resolution of rules out of it. The evaluator's default resolver, `NoPresets`, resolves no
name. Under it, as in plain evaluation and the evaluation of an ambient rule's body, every
preset-shaped head falls through to the unknown-name errors. A head that names neither a schema
declaration nor a preset gets those errors too. Their did-you-mean candidates include the names of
the *position-appropriate* presets (a top-level typo never suggests a record-headed preset).

The code does not meet the order above today at an activation position. When defaults reach a body,
the evaluator probes the table for each name of the body that no declared property takes. It does so
before it activates extensions from defaults. An extension's block name is among those names. A
preset that this block name shadows, and that targets another extension, then takes away that
extension's activation by defaults, with no diagnostic. `presetActivatedExtensionTargets` in
`EvaluatorImpl` marks it with a `TODO`.

### 6.2 The position matrix: the full set (§12)

| head kind | invocation position | semantics |
|---|---|---|
| root | top-level body | the document evaluates as a definition of the target root, layer active over the whole tree |
| record | value position — a record-typed property, or a union-typed property where the target record is a branch | the value evaluates as that record (for a union: also disambiguates the branch, like a typed record does); layer active over that value's subtree |
| extension | activation position inside a carrier the extension applies to | invocation *is* the activation (splice + `EffectiveExtension`, §9.5 handled-activation accounting unchanged), layer active over the activation's subtree |

The record row names properties only. Whether a list element and a map value are value positions
too is open, and §11 states what the code does there today.

A kind/position mismatch is a located C-PRESET error that names both sides: *"preset 'bigMem'
targets record 'Jvm' — usable at a Jvm-typed property, not as a top-level body"*.

The invocation body is an **ordinary config body of the target scope**: literals carry config
provenance and win, extensions activate, nested records nest, container op-records compose.
Completion inside the braces is the target scope's (§10-LSP).

**Double activation (normative).** Because invocation *is* the activation, an extension can be
activated at most once per body — one `EffectiveExtension` per block name, exactly as for a written
activation. Invoking an extension-headed preset whose target is already activated in that body is
a located C-class error at the invocation name, naming the prior claimant: *"preset 'fast'
activates extension 'hotReload', which is already activated directly"* when the prior activation
was a written `hotReload { … }`, or *"…, which is already activated by preset 'fast'"* when it was
another invocation. The error lands on the invocation whichever order the two are written in
(written activations are resolved first), so the wording makes no temporal claim — *already
activated* means *elsewhere in this body*. The second activation is dropped; the first survives in
the partial tree. Repeating the *same* name is the ordinary duplicate-name error instead, worded
for what the name is: *"preset 'fast' is invoked more than once"*, the twin of *"extension
'hotReload' is activated more than once"* for a repeated block name.

**Bootstrap-ordering restriction (normative):** the *settings document's own top-level head*
resolves against roots only — pass-1 (`pluginManagement`/`plugins` selection) runs before
any environment exists, so a plugin-shipped `Settings`-headed preset cannot rename the settings
document's root. Nested positions inside the settings document resolve normally in pass-2. The
same holds for any document that *hosts* the environment being built (plugin descriptors).

### 6.3 Activation priority: init wins (§12)

An activated layer's cells enter at the **activation point**:

> (the **invoking document's layer**, a new most-specific rank **preset-activation**)

with the specificity order extended to
`trait ‹ trait-intersection ‹ record/extension ‹ root ‹ preset-activation` and config values
still ranking above all rules. No new layer rung exists. The definition site supplies
provenance (§7); the invocation site supplies authority — a preset expands where it is called,
and the *choice* of bundle is the invoker's act.

Consequences (normative):

| both supply the same cell | winner | why |
|---|---|---|
| config literal (invocation body or elsewhere in the doc) vs. active preset | config | config ranks above all rules |
| init-layer default vs. preset invoked by a project script | **init** | layer dominance — the ladder is authority; the machine owner keeps override power |
| active preset vs. the invoking project's own ambient `defaults [...]` | preset | same layer; preset-activation outranks every rule rank |
| active preset vs. settings/plugin ambient defaults | preset | project layer dominates settings/plugin |
| active preset's container ops vs. ambient container points | ordered, not shadowed | container cells fold every point (§5/§6 fold); the layer's points enter as a contiguous block at the activation point, internally ordered by the name-internal poset, below the config descriptor |

The activation merges the preset's layer into the environment of the invocation cell by cell
(`mergeCell` in `PresetActivation`). A cell that only one side holds is that side's. At a cell that
is not a container cell, the ambient cell stays when its layer is strictly above the invoking layer,
and the layer's cell wins otherwise. The merge reads only the layers: the rank of an ambient rule
and the length of its path, which order the rules of one contributor
(composable-defaults-spec §7.2), take no part. A container cell that both sides hold folds again
over the points of both (the last row).

The code does not meet the second row today for a poisoned ambient cell. Such a cell carries no
layer (`PoisonedCell.layer`), since the composition, `DefaultsEngine` in `:xdl-defaults`, leaves it
unset. An invoked preset that sets the property then replaces a poisoned cell at any layer, an
init-layer one included, with no error. A clean cell at that layer stays. The poison is then lost,
against composable-defaults-spec §2, where a poison never falls through. `unionPoison` and
`resolveScalarCell` in `DefaultsEngine` mark it with a `TODO`.

A preset's list and map ops rank as if written at the invocation: in the invoking document's layer,
as that document's author, above every rule there (so above the invoking project's own `defaults`,
exactly as at a scalar), and above the ops of any enclosing invocation (§6.4's proximity: the
innermost activation wins). Each op keeps that rank for every later fold of the same cell
(`ContainerOrigin.foldedAt`), so an inner invocation merged over an outer one never drops the outer
preset's ops back to the rank of a plain rule. Display is unaffected: an op still shows where it was
defined.

A poisoned ambient container cell keeps the points it was resolved from, and the activation folds
them with the preset's like any other points. A conflict among ambient points is therefore still a
conflict where the preset is invoked, unless the preset's own points escape it the way §5/§6 allow
(a `reset` above the conflicting points); an op merely placed above them, such as an `append`, is no
escape. A preset whose own ops conflict stays poisoned wherever it is invoked.

The re-fold keeps the order that the composition of the name gave the preset's points, so a
refinement invoked over an ambient list keeps its base's ops below its body's. Every point takes the
invoking layer and author, and a rank of its own: the activation rank, less the point's level in the
preset's cell, which is the length of the longest chain of the cell's points strictly below it, or
its place in the fold order when the cell holds no `remove` and no seal (`activationPoint` and
`layerRanks` in `PresetActivation`, `ContainerCellComposer.levels`). A composition that inherits a
layer (§17.2, §17.3, §17.5) orders the inherited points of one cell by the same level, so a bundle
that invokes a refinement keeps the same order (`inheritCell` in `DefaultsEntryResolver`).

The code does not meet this in one case. Two points that the preset's cell leaves unordered, at two
levels, are ordered by the re-fold, so a `remove` or a seal of the upper one reads the lower one,
which the cell's own fold did not. Such a pair needs two contributors at one layer that authority
leaves unordered, both reaching the name. `activationPoint` marks it with a `TODO`.

### 6.4 Instance scoping and proximity

Ambient defaults are **head-scoped** — a cell keyed `(head, path)` reaches every instance of its
head, wherever it sits (composable-defaults-spec §7.2); an activated layer is **instance-scoped**:
its extent is the invocation node's subtree, nothing else. Two sibling invocations of different presets
(`jvm bigMem {}` next to `testJvm smallMem {}`) cannot interact — sibling subtrees share no
cells.

Along one path, nested activations totally order by **proximity: the innermost activation wins at
overlapping cells** (it names the instance; the per-target-over-type-scope tier is the precedent,
and nesting depth is structural, so order-irrelevance holds). A rule body invokes no preset at
evaluation. A reference in a named rule's body is resolved when the table is composed, into cells of
the referencing layer (§14, §17.2). So the nesting of a configuration document is the only source of
overlapping layers at invocation, and no new poison class arises from activation. Activations along
a path are proximity-ordered, and activations off the path are disjoint. The code does not meet this
today for a container cell that a nested invocation folds again with an outer one's (§6.3).

**Re-invoking an applied preset composes** (amendment, 2026-11-04; team decision 2026-11-18,
#141). The "invocation-free rule bodies" premise above no longer holds since §14/§17: a bundle may
reference a preset, so an invocation can meet a position where the invoked preset is already
applied — `stack { deps { … } }` where `stack` itself applies `deps`, `relaxedHot { heating hot {} }`
where `relaxedHot` places `hot`, or `dep tagged { inner tagged {} }` where the outer layer already
reaches the inner instance. A preset is applied **once per position**:

- **Invoking a preset already applied at the position composes.** Only the invocation's body
  applies; the preset is not applied again, so everything an enclosing bundle customized on top of
  it — a property the preset declares included — stays. `relaxedHot { heating hot {} }` is exactly
  `relaxedHot { heating {} }`. "Applied" counts the presets a preset's head refines (§17.3): under
  `veryHot: hot { … }`, `hot` is applied too, so re-invoking `hot` there keeps `veryHot`'s values.
- **Invoking a different preset applies it on top.** A preset adds to a position; it is not a
  union-branch switch. Where the new preset declares a property, its value wins; everything else
  stays — the previous preset's undeclared properties and the customizations made on top of it
  included. Two presets with disjoint properties both take effect.
- **The same written op is folded once** wherever it arrives from several routes under different
  names (`p1` and `p2` both referencing `deps`): a point is identified by the written op that
  produced it, not by its value, and the copy the invoked layer carries enters the fold once, at
  the invoker's authority. Two different written ops stay two contributions even when their values
  are equal — the ordinary §5/§6 fold. One written activation is likewise one activation origin.

Applied presets are recorded per position in the defaults environment (each with the preset that
applied it there), and carried by compose-time references and refinements like the cells they copy.

**Name the most specific applied preset** (`W-PRESET-RESPECIFIED`). Naming a position by something
less specific than the preset applied there keeps that preset applied, which the text no longer
shows. A configuration that writes the record type (`heating Heating { … }` over an applied `hot`),
the extension's block name (`hot { … }` over an applied `deps`), or a preset the applied one refines
(`heating hot { … }` under `veryHot`) gets a warning naming the preset to write instead:

> preset 'hot' is still applied here by preset 'relaxedHot'; use 'hot { … }' instead of 'Heating { … }' to avoid confusion

Re-invoking the most specific applied preset, or writing a plain block (`heating { … }`), does not
warn. Of the presets applied at a position, one ranks above another when it refines it, when a
refinement applies it over its base's (§17.2: `relaxedWarm: relaxedHot { heating warm {} }` puts
`warm` above `hot`), or when an inner invocation applies it inside an outer one (the innermost
activation wins). Naming one of those ranked below warns, naming the one above it and why: `preset 'warm' is still
applied here by preset 'relaxedWarm', in place of the 'hot' that preset 'relaxedHot' applies, since
'relaxedWarm' refines 'relaxedHot'`, or, for an inner invocation, `since 'breezy' is invoked inside
'hotAndOften'`. Presets no other ranks above are all most
specific, as two contributors' presets at one position are, and any of them may be named; the
less specific names warn listing them all.

**A preset's `remove` means remove-if-present.** A preset is written to be invoked in contexts
its author does not know, and the context of an invocation may or may not hold the element or key
that the preset removes. A `remove` in a named rule drops what it meets where the preset is
invoked, and where it meets nothing it drops nothing, with no diagnostic: neither the composition,
which cannot see the contexts, nor the evaluation at an invocation reports it. The defaults-side
`W-COMPOSE-NOOP-REMOVE` (composable-defaults-spec §5.1) stays for ambient `defaults [...]` rules,
whose context is the build they are written for. A `remove` that drops nothing at a position is
still a fact of the fold there, and the effective definition records it beside the elements it
dropped (`unmatchedRemoves`, composable-defaults-spec §8), so that tooling can show it, as the dump
does in its `unmatched remove:` rows.

## 7. Projection, provenance, rendering

**Provenance.** A new sibling variant beside `UserDefault`:

```
Provenance.Preset(name, source: ScopeKey, documentName, loc, endLoc, layer)
```

where `documentName`, `loc`, `endLoc` and `layer` are those of the definition site, so that
navigation leads to the preset's definition and not to its invocation. The layer of the invoking
document orders the composition, and no label shows it.

Which point of the definition the range names is an open question. Today it is the assignment of
the leaf in the body of the rule, as for a `UserDefault`, and the chip of the effective view
navigates there (`docs/specs/effective-view.md` §5). The other reading is the key of the preset's
map entry, which goto-definition on an invocation head reaches (§10). The leaf says which line set
the value, and the key says which preset did.

Its label, mirroring the `UserDefault` form of composable-defaults-spec §8:
`<layer> preset '<name>' for <scope>` — the dump suffix in §0's example. For containers, `CompositionOrigin.Contribution` gains
an additive `preset: String? = null`. So a composed element's suffix names the preset too, as
`(<origin>, <layer> preset '<name>')`, and so does a leaf of a merged `[K: Record]` value.

The code does not meet the last clause today. A leaf of a merged `[K: Record]` value renders as an
ambient default, `(<layer> default for <scope>)`. The header, the map entry and a scalar property of
the same preset name it. `recordLeafProvenance` in `ContainerProjection.kt` marks it with a `TODO`.
The effective view has the same deviation (`docs/specs/effective-view.md` §3.4).

**Declaration-site rendering.** The `presets` property dumps as the map twin of the `[default]`
list form — `<key>: <head as written> (<kind> <name>)`, body indented as ordinary properties:

```
presets: [String: default] (config)
  "java17Lib": javaLib (root javaLib)
    javaVersion: Int = 17 (config)
  "java21Lib": javaLib (root javaLib)
    javaVersion: Int = 21 (config)
```

(String map keys dump quoted and the rule label carries the resolved scope's kind + block name —
both the established corpus conventions, which are canonical over this document's earlier draft.)

The per-entry `EffectiveDefaultsEntry` embeds as the map entry's value exactly as it embeds as a
list element today (dispatcher skip, `EffectiveValueFinder` descent, rule-body inlays/goto all
generalize by the same dispatch).

**Use-site rendering.** The effective definition header stays canonical — the preset name is
provenance, not identity (§0's example is normative). A poisoned leaf that survives projection
renders as `EffectivePoison` and raises the located per-instance C-error, per
composable-defaults-spec §6.4.

## 8. Diagnostics

R-class (registry build, single-halt):
- quotation-typed property declared off-root (§2 generalization of the existing rule; same
  message family, map form included).

C-class (located, collected; C-PRESET family unless noted):
- head not concrete: trait head, compound head, unknown head — at the head (§4).
- cross-namespace ambiguous head — at the head (§4), carrying `C-AMBIGUOUS-TARGET` (owner ruling
  2026-09-22) with the candidates a qualified head could spell as its suggestions: the matches'
  declared qnames, minus the traits (a qualified trait head is not invocable either) and minus any
  single-part qname (a declaration in no package has no qualified spelling). The message still
  lists every match; with no candidate left the error carries no code.
- key not an invocable identifier — at the key (§4).
- rule body assigns a quotation-typed property (closure; shared with C-DEFAULT) — at the
  assignment (§4).
- kind/position mismatch at invocation — at the invocation head (§6.2).
- invocation of a whole-poisoned name — at the invocation head, naming contributors (§5.1).
- surviving poisoned leaf at projection — per instance, the existing poisoned-cell report (§7).
- unknown head (no schema name, no preset) — the existing unknown-name errors, did-you-mean
  widened position-appropriately (§6.1).

W-class (unconditional, compose time):
- name/leaf conflict (`W-DEFAULT-CONFLICT` shape, preset flavored, naming contributors) (§5.1).
- shadowed preset name (W1 shape) (§5.1).
- an interposition between a reference and the name it references (`W-PRESET-INTERPOSITION`)
  (§15.3).

## 9. Extraction and confluence

Extraction of the named rules is a pass of its own beside that of the anonymous rules
(defaults-as-typed-data §4.2), with the same reading of a document. For each top-level body whose
head resolves to a root, `DefaultsComposer.extract` takes the rules of the `[default]`-typed
property, and `DefaultsComposer.extractPresets` the named rules of the `[String: default]`-typed
property: one `NamedRule` for each map entry, with the name and the range of its key and its doc
(§13). `DefaultsComposer.contributionsFor` joins the two into the contributions of a document. Each
pass is registry-light (one root lookup + a declared-property scan), evaluates no body, and gives
one input per property occurrence. Both read the host of a document as defaults-as-typed-data §4.2
says, by its head or from a `host` that a caller passes. The R-class declaration-site rule limits
where such a property is declared, and not how many a root declares. Each pass reads only the first
property of its shape that the body assigns (`SchemaRegistry.defaultRuleProperty`,
`SchemaRegistry.presetRuleProperty`). What a second slot of one shape should do is open
(defaults-as-typed-data §4.2).

A value that is not a map, an op record included, gives no named rule. Neither does an entry whose
value is not a rule, or whose key is neither an identifier nor a string. The evaluation of the host
document reports each of them. The composition of the table reports a key that is not an invocable
name (§4).

The §4.3 confluence argument of defaults-as-typed-data extends unchanged: quotation keeps rule
content a pure function of the AST; closure (both the assignment form and the invocation form,
§4) guarantees projection can never inject a quotation slot — or an invocation — into any rule
that extraction did not see. Invocations in ordinary config consume the environment but cannot
alter extraction's inputs. The dataflow stays a DAG; extraction commutes with evaluation.

Pass-1 never sees either slot (`presets` is not in `PASS1_PROPERTIES`; selecting mode skips
the properties it does not select). Visibility follows contribution folding, as for defaults:
settings/plugin (/init) presets are build-wide; a project-declared preset (possible only if a
plugin schema puts the `Presets` trait on a project root) folds only into that project's own
evaluation.

## 10. What does not change (the invisibility inventory)

- **`:xdl-text`, `:xdl-schema`, `:xdl-data`, tree-sitter** — zero. No grammar, lexer, or corpus change.
- **Facade codegen** — the existing skip-quotation-typed-property predicate generalizes to the
  map form; no other change. No facade exists for a preset.
- **Reaction dispatch, `ConfigurationNode`, the wire formats, sync** — zero. The effective tree
  below the provenance layer is indistinguishable from a non-preset evaluation.
- **The composition model** — layers, authority, specificity ranks 0–3, value equality, poison
  semantics, container algebra, deep-merge: all consumed, none modified. The one extension is
  the preset-activation rank (§6.3).
- **The transport to the language server**: no change. The language server reads the settings
  host through the `defaults` selector of the manifest (`docs/specs/multiverse-manifest.md` §4.2),
  and the presets of the host come with it. No field of the manifest and no `FORMAT_VERSION` changes.

The language server serves presets with these features:

- completion of the names of presets at the three positions of an invocation, each filtered by its
  position (§6.2);
- hover on an invocation head and on the key of a preset's map entry: the preset's `///` doc (§13),
  its target, its definition site and its defaults. The ordinary hover of the position follows,
  which at an invocation head is the hover of the scope;
- goto-definition from an invocation head to the key of the preset's map entry, in the document that
  defines it. For a binary plugin, that document is a copy that the server writes. A name poisoned as
  a whole has no single definition site, and goto follows none;
- find-references: the keys that define the name, and every head that invokes it, across the
  contexts that compose it;
- rename: the keys and the invocations together. The rename refuses a name that is not an identifier
  of a preset key, a name of a root, an extension or a record, which would shadow the preset (§6.1),
  and the name of another live preset. It refuses a key in a document that may not be edited, such
  as the copy of a binary plugin's descriptor, since a rename of the invocations alone would leave
  them naming no preset;
- the chips and the navigation of the effective view through `Provenance.Preset`
  (`docs/specs/effective-view.md` §5), and `xdl.explainValue`, which names the preset in the chain.

A preset is a name of the configuration and not of the schema (§0), so it is no target of the
features that read the schema. The node of an invocation in the effective tree resolves to the
declaration of its scope, which is not the preset. The server therefore resolves a cursor to a
preset first, in this order (`PresetSupport.resolveAt` in `:xdl-lsp`):

1. the key of a map entry, read on the AST;
2. an invocation read on the effective tree, a head whose written text names a preset of the table
   and does not spell the name of its scope;
3. an invocation read on the text, for a head that has no node in the tree, such as the invocation
   of a name poisoned as a whole (§5.1).

The text is read by position, as the build reads it (`PresetSupport.liveInvocationEntry`). A
top-level head and a value position try the schema names first, and the table only where they miss
(§6.1). A rule head reads by its slot. An ambient `[default]` head never names a preset, since an
ambient rule folds with no preset resolver. The head of a named rule reads the table only where it
misses every schema name, and never names a shadowed preset (§17.3). A qualified head never reads
the table, since a preset name is a key and always bare. Find-references and rename take the
invocation heads from the same reading (`AstWalk.collectPresetInvocationSites`), so a head that a
cursor resolves to a preset is a head that a rename of the preset rewrites.

The code does not meet these features today in four places:

- A property or an extension activation in the body of an invocation does not resolve on the text.
  Hover and goto there fall to the effective tree, and the walk of the invocations misses an
  invocation nested in such a body. The `TODO` of `OwnerResolver.resolveContainingScope` states the
  work.
- A rename of a preset among the plugin sources that no build applies returns an empty edit. The
  `TODO` of `Coordinator.computePresetRename` states the work.
- In a plugin descriptor, completion offers the presets of a plugin that it reaches only through
  another plugin, and the use of one is the visibility error of §15.1. In a settings document,
  completion offers a root-headed preset at the top-level head, and hover and goto resolve it, where
  §6.2 refuses that head. The two `TODO`s of `Coordinator.presetTableForHover` state the work.
- A rename accepts `true` and `false` as the new name, which no head can invoke (§4). The `TODO` of
  `PresetSupport.isValidPresetName` states the work.

## 11. Deferred (recorded so nothing is silently lost)

- **Table administration ops** (`remove`/`reset`/`restrict` over the name table) — §5.2.
- **Trait-headed presets** (cross-carrier named bundles) — additive if ever wanted; would rejoin
  as matching-only entities with their own invocation story, a separate design.
- **Preset-invokes-preset** — GRADUATED 2026-07-28: composition demand arrived; specified as
  compose-time references in §14.
- **`data`-builtin interaction** — unchanged from defaults-as-typed-data §7.3: `default` remains
  the typed quotation; a future `data` is the untyped substrate.
- **Preset invocation at a list element and a map value.** Whether a list element and a map value
  are invocation positions is open (§3, §6.2). The code does not treat them alike today:
  - at an element of a `[R]` or `[U]` list, a record-headed preset is invoked on every path;
  - at a `[K: Union]` map value, it is invoked when the evaluator reads the map as a plain literal
    (`resolveUnion` in `EvaluatorImpl`). When a default or an op record makes the map a fold, the
    value is extracted as a `MapValueContribution` instead. The preset is then refused as
    `not a valid branch` (`unionContribution`). So a configuration that evaluates today fails once a
    default reaches that map;
  - at a `[K: Record]` map value of a fold, any head is read as the body of the record, so a
    preset written there is not applied, with no error. `recordContribution` in `EvaluatorImpl`
    marks it with a `TODO`.

  Invoking a preset at the value of a fold would thread the preset's resolved cells into the fold of
  composable-defaults-spec §6.5. They would be a third source of contributions, beside the rules and
  the configuration.

## 12. Decisions (owner, 2026-07-27)

1. **Concrete heads only** — preset heads are roots, extensions, and records; traits and
   intersections are ambient-only (§1's principle; §4).
2. **Init wins** — activation enters at the invoking document's layer with the
   preset-activation rank; no new layer rung; init-layer ambient defaults outrank a project's
   invoked preset (§6.3).
3. **Per-leaf deep-merge** — same-head cross-source contributions to one name merge per leaf with
   the poison locality of `composable-defaults-spec.md` §6.4; different-head comparable replaces wholesale; different-head
   incomparable poisons the name (§5.1).
4. **Full invocation-position set** — root/record/extension heads all invocable at their
   matching positions in v1 (§6.2).
5. **Closure forbids nested invocation** — a rule body may neither assign a quotation-typed
   property nor invoke a preset; expansion is non-recursive by construction (§4).
   *(AMENDED 2026-07-28: the invocation half is relaxed to compose-time reference resolution —
   §14; the assignment half stands absolute.)*

## 13. Preset documentation

Doc comments in the configuration language are specified in `docs/specs/xdl-doc-comments.md`
(uniform next-item attachment; this section amends §3's "zero grammar change" claim, which holds
for the milestone as shipped — doc comments are a deliberate, separately-specified addition).
This section defines what a doc MEANS on the quotation surfaces:

- **A documented preset entry** (`/// … \n name: Head { … }` — the doc attaches to the map
  entry): extraction carries the doc on the `NamedRule`; the composed `PresetLayer` carries it as
  definition-site metadata beside documentName/range/layer. **Merged-name winner rule (owner
  ruling): the definition-site anchor's doc wins** — the same winning contribution that already
  anchors goto navigation supplies the doc; other contributors' docs are not concatenated. A
  whole-poisoned name surfaces no doc (the conflict rendering is the information).
- **A documented ambient rule** (a doc attached to a `[default]` list element): carried the same
  way on the rule (`EffectiveDefaultsEntry` gains the doc), shown by the rule-oriented surfaces.
- **Surfaces**: completion items for a documented preset carry the doc as their `documentation`
  (markdown — the agent-facing win: purpose is visible at the point of choice); invocation-head
  hover leads with the doc, before the target/definition-site/bundle block; the effective view
  and the declaration-site dump render the doc as `/// …` line(s) above the entry (additive — an
  entry with no doc renders as before); `explainValue`'s preset link includes it.
- **Evaluation semantics: none**, by the rule of the root `README.md`, "Documentation", for every
  doc comment. A doc never influences composition, precedence, poison,
  equality (two contributions differing only in doc AGREE), or projection.

## 14. Preset references

A preset body MAY invoke another preset from the composed table — bundles built from bundles:

```configuration
presets [
  myExtensionPreset: myExtension { option1 true  option2 42 },
  myRootPreset: myRoot {
    myExtensionPreset {}   // reuse, not duplication
  }
]
```

This amends §4's closure rule and the closure decision of §12, and graduates §11's
preset-invokes-preset deferral. The closure rule SPLITS: the **assignment half stands absolute** —
a rule body still may not assign any quotation-typed property (confluence depends on it) — while
the **invocation half relaxes** to compose-time resolution:

- **References resolve at compose, over a topologically ordered name graph.** After extraction,
  the reference graph is derived before any evaluation. Its edges go from a name to the table names
  that its rules reference: the head of a block value (a value-position reference) and the name of
  a property (an activation-position reference), in the body and in every block value nested in it
  (the value of a property, not an element of a list or a map), and
  the rule's own head when it is bare (§17.3). An occurrence is an edge when its text is a table
  name and it names no root, extension or record, since §6.1's order applies inside rule bodies too
  (`PresetComposer.referenceSites`). The derivation may take more occurrences than the references,
  since a spurious edge only reorders the composition (§17.3). Names compose in topological order,
  ties broken by name, and each body resolves with a resolver exposing only already-composed
  layers. A reference site resolves the referenced layer through the resolver that invocation uses,
  merged over the empty environment, and the layer's cells enter the referencing name's fold as
  inherited points of the referencing rule (§17.2); the results become ordinary cells of the
  referencing layer. **Layers are flat once composed — the invocation path is byte-identical to
  a reference-free build, and a runtime expansion loop is inexpressible.** A value-position
  reference contributes the cells of its bundle under the referencing property, as the bundle's
  plain body would (§17.5). The layer of a chain of such references then holds the cells of one
  nested record per hop, which projection materializes as the equivalent literal would. So
  "byte-identical" holds per shape, not per chain depth.

  `PresetBenchmark` in `:benchmark` measured the invocations of chains, with 5 presets and 1,000
  usages, configurations that each invoke one of them (`presetCount=5`, `usageCount=1000`). Each
  figure below is in ms/op, from a single fork, and the two kinds of chain were measured apart
  (warm-up, iterations and platform not recorded):

  - a chain of value-position references (`chainDepth`): the usages (`evaluatePresetUsages`) took
    0.200, 0.297, 0.386 and 0.609 at depths 0, 1, 2 and 4, and their direct twins
    (`evaluateDirectUsages`), which invoke nothing, took 0.515, 0.661 and 0.917 at depths 1, 2
    and 4. With the composition of the table measured too (`resolveAndEvaluateAll`), the usages
    took 0.197 at depth 0 and 0.688 at depth 4;
  - a chain of head refinements (`refineDepth`, §17.3): the usages took 0.197 and 0.202 at depths
    0 and 4, and 0.230 and 0.309 with the composition.

  A direct twin is defined at `PresetCorpus.directSource`, and what the difference between the
  usages and their direct twins compares is stated at `PresetBenchmark`.
- **Cycles poison at compose**: an SCC over the graph poisons every name in it
  (`preset reference cycle: a → b → a` — W-class at compose naming the chain, located C-error on
  invocation, the names still occupy the table). **Poison propagates up the DAG**: a reference to a
  cyclic/poisoned name is a located error at the reference site and poisons the referencing name,
  whose poison names the chain (`references poisoned preset 'b' (via …)`). Self-reference is the
  1-cycle.

  The code does not meet the located-error clause today for an edge from an occurrence that the
  resolution of the body does not read as a reference. Such an edge still poisons the referencing
  name, with no located error at the occurrence. It is a spurious edge (§17.3), which
  `PresetComposer.referenceSites` marks with a `TODO`, or an edge from the body of a rule whose head
  does not resolve, a body that the composition never walks, which `propagatePoison` in
  `PresetComposer` marks with a `TODO`.
  That rule's head still has its own located error.
- **Late binding**: a reference binds to the fully COMPOSED name — a higher layer's redefinition of
  the referenced name flows into every referencer automatically. The reference scope is the whole
  composed table: plugin-shipped names are referenceable from settings bundles and vice versa,
  subject only to the graph order.
- **Reference bodies refine**: a non-empty reference body's assignments override the referenced
  layer's cells for that subtree, exactly as an invocation body's literals would (§17.2). How a
  reference written in another reference's body orders against the outer reference's layer is open
  (§17.2).
- **Positions**: value position for record-headed and activation position for extension-headed
  references, per the §6.2 matrix; a root-headed name inside a body remains a kind mismatch
  (no top-level position exists there). A value-position reference is the typed head of a value,
  `prop ref { … }`. An activation-position reference is the name of a property that the scope does
  not declare, `ref { … }`, read after the block names of the extensions, as §6.1 orders it.
- **Provenance names the innermost preset**: a cell arriving through a reference keeps the
  REFERENCED preset's definition site, doc, and name; the invocation-time stamp fills only cells
  that carry no name of their own (the same cell-stamp-wins priority the hover override uses).
- **Eager validation stays total**: bodies still resolve completely at compose; every reference
  error is located at the rule, never at a use site (except the poisoned-name invocation error,
  as for any poison).
- **Confluence**: the §9 DAG gains one lemma — the reference graph is a pure function of
  (document ASTs, registry, extracted name set), all pre-evaluation inputs — so composition
  remains a pure function of the same inputs, now graph-then-topological-fold.

**Narrowings of the implementation, recorded, not silent:**
1. References are legal in NAMED (preset) rule bodies only; an AMBIENT `defaults [ … ]` rule
   body still resolves with the null resolver (a reference there is today's ordinary
   unknown-name error, golden-locked). Ambient rules are graph sources without names — ordering
   them needs an occurrence-level pass, a materially different problem deferred until asked for.
2. (Lifted by §17.1.) A container-typed leaf living only inside a REFERENCED extension's layer is
   adopted outright rather than re-folded through the §5/§6 algebra (the real-invocation refold
   machinery is not yet wired at compose-time reference sites).
3. (Superseded by §17.5.) A record/union-typed value-position reference is placed WHOLE (evaluated once via the
   invocation machinery — which is what makes refinement and nested provenance free) rather than
   decomposed per leaf; it therefore does not cross-source deep-merge leaf-by-leaf against a
   different contributor's plain-body contribution to the same cell.

## 15. Reference binding model and the plugin dependency declaration

§14's late-binding ruling gets its authoring-time counterpart: **validate local, bind final**.
There is ONE resolution semantics — a reference resolves against the current composition's
full table — evaluated in two worlds. At plugin-authoring time the author's world contains
nothing above the plugin layer, so "the final table of my world" IS the plugin environment:
the plugin's own build (codegen shift-left) and the editor validate and content-assist by
running the SAME multi-source composition (contributions × layers × authority) the consuming
build runs, over the author's downward-closed world. At apply time the same rule runs in the
consumer's world and §14's late binding falls out. No second binding mode exists; composition
semantics, flat-once-composed, and the zero-cost invocation path are untouched.

Rationale record (the lexical-vs-dynamic debate, resolved): configuration is an authority
tower, not a peer scope — the outer context is sovereign by design, which is why the domain
keeps re-inventing late binding (Nix overlays, OO open recursion, `LD_PRELOAD`, make
`override`). Lexical expansion (close each contribution over its definition environment,
compose closed values) was considered and rejected: it forks the namespace into N frozen
views of one name, and it silently defeats override-once — ambient cells below the invocation
layer are shadowed at activation (§6.3), so redefining the NAME is the settings owner's only
targeted retune channel, and late binding is what makes that channel reach through references.

**Names are API** (α-equivalence corollary): late binding makes preset names semantically
load-bearing across sources — renaming or dropping a plugin-shipped preset is a breaking
change, with the same version-skew semantics schema names already have (old-downstream +
new-upstream binaries meet at apply compose as a located, chain-named error in the
downstream's text).

### 15.1 The `plugins` declaration

The bootstrap root `PluginDescriptor` declares `plugins: [String]?`, the ids of the plugins on whose
defaults this plugin's defaults depend. `settings-bootstrap.xdls` in `xdl-runtime` states it for
plugin authors. The declaration is the source of three facts, each about a plugin that it names
directly:

- Reference visibility. A reference in plugin P's contribution is legal when the name has a
  contribution of P or of a plugin that P declares directly. A plugin that P reaches only through
  the list of another plugin orders the authority, and grants no reference. A reference to a plugin
  that P never declared would be a dependency that P does not state. The composition at the plugin's
  build still folds the whole transitive closure of the declarations, as a consuming build does.
  Only the check of visibility is direct, and stricter than the composition.
  `presetVisibilityViolations` in `:xdl-defaults` holds the check and its message, which asks to declare
  the plugin that defines the name. The plugin's build and the language server both call it
  (`docs/specs/conventions-charter.md` §4).
- Authority. The authority order of the plugin layer is the order that the declarations give, and
  the dependency classpath only checks them. Two plugins that do not declare each other are
  incomparable, and a conflict of the two is reported as one. An order derived from the classpath
  would have made such a pair comparable by accident.
- Implication. A build that applies P applies every plugin that P declares, transitively and once
  each. A cycle of declarations ends, since the closure is a set, and the authority order makes the
  plugins of a cycle peers. The build applies a declared plugin whole, and not only its defaults.
  The schemas of a build come from its whole classpath, while its defaults and presets come only
  from the plugins it applies. Without implication, a reference that the plugin's build checked
  could miss at a consuming build. That build has the referenced plugin on its classpath, and does
  not apply it. `applyImpliedPlugins` in `XdlApply` of `xdl-provider` applies them, in the window
  where the build applies the plugins of its settings. A settings file has the property already. Its
  second pass runs after its plugins apply, and it declares its `plugins` itself.

The type is `[String]?`, with no version and no `apply: false`. A version belongs to the dependency
metadata of the JVM, and a second source of versions could disagree with it. An `apply: false` would
bring back the half-applied plugin that implication prevents. The declaration is the `plugins` of a
settings file one level down, without the knobs that only a consuming build has.

The carrier of the plugin writes the declaration, sorted, to `@PluginDefaults(dependsOn)`
(`platforms/dsl/docs/xdl/gradle-scripting-language.md` §9.3c). A consuming build reads its
authority edges and its implication from there. The plugin's build checks the declaration before it
writes the carrier (`generateCarriers` in `Codegen.kt` of `xdl-plugins`):

- each declared id is the id of a plugin of the dependency classpath, or of another descriptor of
  the project. Any other id is an error at its element of the list, with a suggestion among those
  ids when one is close;
- a descriptor that declares its own id is an error at that element;
- a reference to a preset of a plugin that is present and not declared is the visibility error
  above, which names the plugin to declare.

The rule is the same at every layer. A contribution may reference the presets of the plugins that
its own level declares. A plugin cannot reference a preset that a settings file defines, such as a
hook for the consuming build to fill. Its build reports the name as unknown, since no plugin of its
world defines it. §14 lets a reference resolve against the whole table of the consuming build, and a
plugin that its build checked never reaches upward through it.

A project may hold several descriptors, one plugin each, in one source set. The plugins that a
descriptor can declare are those of the dependency classpath and the other descriptors of its
project, its siblings. A declared sibling has the three effects above. At a consuming build, its
descriptor and its carrier are in the same jar, and the lookup of any other descriptor finds them.
When a sibling and a plugin of the classpath have one id, the plugin's build reads the sibling. What
the project ships takes precedence, and a different copy on the classpath is a skew that the
project's author owns.

In the editor, the language server reads the declaration of a plugin from its descriptor when the
descriptor is in the workspace and parses, and from the manifest of the last sync otherwise. The
live `plugins` list then gives the authority order of the plugin, in place of the `dependsOn` of the
manifest (`docs/specs/multiverse-manifest.md` §4.4). The `defaults` and `presets` slots of the live
descriptor likewise take the place of the defaults text of the manifest. The list can change
between two syncs, and the manifest's list would then hide a conflict, or report one that no
longer holds. The plugins that the build applies, and those that each implies, still come from the
manifest. When a live list and the manifest's differ as sets, the server warns that these may be
out of date until the next sync (`Coordinator.pluginContributions` in `:xdl-lsp`).

### 15.2 Validated ≠ invariant — residual apply-time divergence

Authoring validation proves a reference resolves to a compatible head *in the author's
world*. The consumer's world can still change meaning; the classes, all located and named:

- **(a) Same-head interposition** — a higher-layer redefinition deep-merges per-leaf under
  the author. This IS late binding working as designed; §15.3's warning makes it loud.
- **(b) Comparable different-head redefinition** — wholesale replace (§5's reset-window); the
  author's reference body was written against the old head, so its assignments can fail
  against the new head's scope → located C-error in the plugin's text, in the consuming
  build. Not eliminable by authoring validation.
- **(c) Cycles are a final-graph property** — plugin `x→y` plus settings `y→x` is acyclic in
  each world and cyclic in the union → §14 poison, chain-named. Authoring acyclicity does
  not compose.
- **(d) Schema-first capture** — a consumer universe can introduce a schema name that
  captures what was a table reference in the author's world (§6.1 order; the shipped shadow
  warning covers it).

### 15.3 Interposition warning (W-class)

At apply compose, when a reference resolves through points at a layer strictly above the
referencer's own contribution, warn. The composition of the table reports `W-PRESET-INTERPOSITION`
at the reference site. It names the referencing preset, the referenced name, and the highest such
layer with the document of its first point there:
`preset 'bundle' references 'base', which a higher 'settings' layer contribution (settings.gradle.xdl) redefines`.
The check reads the layers of the referenced name's merged points (`PresetLayer.contributingLayers`),
O(1) per reference edge, and checks only the merged points of the referencing name. A reference to a
poisoned name gets no such warning. The audience is the consumer — the interposer — not the plugin
author. A redefinition that changes the referenced name's head adds a clause (§17.3). `sealed`
presets (a name opting out of interposition) remain a §11-class deferral for the
accidental-collision hole.

## 16. Related documents

- **`docs/specs/xdl-doc-comments.md`** — the configuration-language doc-comment grammar this
  spec's §13 consumes.
- **`docs/specs/defaults-as-typed-data.md`** — the base model (§0: scopes, layers, authority,
  specificity, cells, poison, diagnostic classes, quotation/closure/confluence) and the typed
  quotation + extraction substrate this spec extends to map-value position.
- **`docs/specs/composable-defaults-spec.md`** — the container algebra (§5/§6 folds, §7 uniform
  deep-merge, §8 effective representation) reused for container leaves inside preset layers and
  for the per-leaf merge/poison vocabulary.
- **`docs/specs/effective-view.md`** — the rendering/provenance surface the §7 additions extend.

## 17. Compose-time refold, the inherited plane, and preset head refinement

These sections amend §4, §5.1 and §14's narrowings, and are implemented. The inherited plane of
§17.2 is the mechanism that §17.1, §17.3 and §17.5 build on. A named rule's head may name another
preset (§17.3), while an ambient rule's head names only schema declarations (§17.3).

### 17.1 Compose-time reference refold (lifts §14's narrowing 2)

A container-typed leaf reached through a compose-time reference re-folds through the §5/§6
algebra instead of being adopted outright: the referenced layer's descriptors enter the referencing
name's fold as inherited points (§17.2), with the referencing rule's own op-records. Where layer and
authority leave two of them unordered, an op-record of the referencing rule is above an inherited
descriptor. §14's narrowing 1 (references in NAMED rule bodies only) stands, and §17.5 supersedes
its narrowing 3.

### 17.2 The inherited plane

A reference site's referenced-layer cells enter the referencing name's per-name fold as
contributions of the REFERENCING point — its layer, its contributor — on an **inherited
plane** strictly below that point's own written body. The inherited plane has two levels, by
where the content comes from (amendment, #213): a preset referenced in the body (§14, §17.5) is
**referenced**, and the base a head refines (§17.3) is **refined**, below it. Within one
contributor's preset the order is written > referenced > refined: a preset combines its own
contributions first. Across contributors only written > inherited holds, and referenced and refined
content stay level. The plane is a final comparability axis, consulted only where the existing axes
are silent: **layers decide first, authority second, plane third** — a plane orders two points only
when they are otherwise incomparable. Consequences, spelled out:

- **Written beats inherited, cross-contributor** (same layer, no authority edge): a literal
  beats another contributor's inherited cell with NO poison — delegation is benign, and a
  higher-layer retune of the referenced name can never manufacture new conflicts between
  referencers and writers.
- **Inherited meets inherited as equals**: two contributors' inherited cells at one leaf agree
  (same value — convergence, silent) or take the ordinary incomparable per-leaf poison (the
  per-leaf locality of composable-defaults-spec §6.4), whichever level each came from. An earlier
  implementation spliced a referenced layer whole, and the first reference won with no diagnostic.
- **A refinement overrides its base** (#213): within one contributor's preset, referenced orders
  above refined, so a refinement's body reference overrides the base it refines, exactly as a
  literal in the same body does. `refined: bundle { thermals warm {} }` gives `warm`'s value where
  `warm` and the bundle's own preset disagree, where both used to meet as equals and conflict.
- **One op, one point**: an op reached by two routes (a refinement whose base and whose body both
  reference one preset) is folded once, as the copy on the highest plane.
- **Fold participation is real, not a bypass**: a higher-layer point's inherited cells still
  dominate a lower point's written ones (layer first), and an authority-dominant contributor's
  inherited cells dominate its dominated peer's written ones (authority second). "Written beats
  inherited" is the tie rule of last resort, never an override of the poset.
- **Containers**: an inherited descriptor orders below a written one at otherwise-incomparable
  pairs — so a written `seed`/`reset` genuinely restarts above an inherited plane's
  contributions via the fold's own window, and same-plane pairs keep today's taxonomy
  unchanged. Same-contributor written-vs-inherited (the single-point case — a rule body's own
  op-record over its reference's layer) orders by plane before rank. Display provenance stays
  the DEFINITION site's: an inherited point takes the referencing identity for ORDERING only, and
  carries the origin of its definition site, which the composed cell shows
  (`ContainerPoint.displayOrigin` in `ContainerCellComposer`) — the contract §6.3's invocation
  refold upholds too ("the activation layer is a precedence fact, not a display fact").
- **Redundancy (composable-defaults-spec §12.6) is a written-plane fact**: an inherited cell
  duplicating a written one is delegation, not dead text — `W-DEFAULT-REDUNDANT` never fires on the
  inherited plane.
- **A poisoned inherited leaf** (the referenced layer's own per-leaf poison) is adopted iff NO
  cell resolved at that leaf at all — a resolved cell on EITHER plane discards it (a written cell
  because the writer never consulted the poisoned delegate; another reference's clean inherited
  cell because the fold reached a verdict the poisoned delegate never influenced). Adoption never
  re-raises the warning the referenced name's own compose already made.
- **Presence and activation markers** keep their monotonic union semantics unchanged. Every node
  of the referenced layer takes part in the expansion, its nested paths and its activation origins
  included, re-rooted under the referencing position (the whole layer environment participates, not
  just the head scope's leaves). At an activation position, a path of the layer starts at the
  extension. It becomes the path of each carrier of the referencing body at which the extension
  applies, followed by the step of the activation (composable-defaults-spec §7.2).

Whole-name poison propagation (§14: a reference to a poisoned NAME poisons the referencer,
chain-named) is untouched — a poisoned leaf inside a live layer is a cell fact, a poisoned name
a table fact.

Two cases are open:

- The rules above do not decide a leaf with a written point W, an inherited point X above W in
  authority, and an inherited point I that authority leaves unordered against both. Written beats
  inherited over W and I, and inherited meets inherited as equals over X and I. The scalar fold
  drops W by authority before it reads the plane, and poisons X and I when they disagree
  (`antichainSurvivors` in `DefaultsEngine`). The container fold, which compares the points pair by
  pair (`compareSingle` in `ContainerCellComposer`), was not traced for this case. Which points
  survive is an open question.
- A reference written in another reference's body, such as `c: proj { refA { refB {} } }` at an
  activation position or `a refA { inner refB {} }` at a value position, enters the fold of the
  referencing name with the outer reference. Both layers are inherited points of one rule, at one
  rank, so the fold orders neither above the other. Two differing values at one leaf then poison as
  defined at the same specificity. §14's "reference bodies refine" and the proximity of §6.4 read as
  the inner reference winning. Which reading holds is an open question.

### 17.3 Preset head refinement (amends §4's "heads must be concrete")

A NAMED rule's head may be another preset name: `refined: basePreset { … }` defines `refined` as
`basePreset`'s layer refined by this body. §1's principle is upheld, not weakened — a composed
preset IS backed by a concrete, instantiable scope (`PresetLayer.scope`); what §4 excluded,
before §14 existed, was resolution through the table, not instantiability. Semantics, each piece
reusing shipped machinery:

- **Resolution order is §6.1 verbatim**: schema names first, then the table — at
  head position exactly as at every other. A preset whose own name collides with a
  root/extension/record is therefore un-refinable (the head captures the schema entity);
  its declaration-site shadow warning (§17.4) is the guard. Only a BARE head refines: a qualified
  one (§4) resolves absolutely by declared qname and never consults the table, preset names being
  bare, so `refined: a.basePreset { … }` is an unknown target rather than a refinement.
- **The head is a reference edge**: the rule's own head text joins the §14 reference graph by
  the same pre-evaluation test as a body site (table name ∧ no concrete schema match;
  overapproximation stays safe — a spurious edge only reorders). Topological order guarantees
  the base is composed before the refiner resolves; cycles through heads (self-refinement is
  the 1-cycle) take the existing SCC poison, chain-named; a poisoned base whole-poisons the
  refiner, with a located error at the head (`references poisoned preset 'base' (via …)`).
  §15.1's visibility check reads the same sites (`PresetComposer.referenceSites`).

  The code does not meet the safety of overapproximation today. The test takes the name of every
  property of the body and of its nested block values, and the head of every block value, whatever
  the position reads there, so a property that the scope declares is a site when its name is a
  table name. A
  spurious site can close a cycle, which poisons each name on it: `debug: javaLib { debug false }`
  references itself through its property `debug`. A spurious site that names a poisoned preset
  poisons the rule's name with no located error (§14). `PresetComposer.referenceSites` marks it
  with a `TODO`.
- **Head agreement is resolved-scope agreement**: two points for one name agree
  iff their heads resolve — transitively through the table — to the same scope; the §5.1
  window otherwise applies unchanged (a foreign-RESOLVED-scope point floors strictly-below
  points; incomparable distinct scopes whole-poison).
- **The base layer is the refiner point's inherited plane** (§17.2) at the rule's root fan-out,
  at its **refined** level, below the body's own references: one mechanism for body references
  and head refinement, two levels. A refinement overrides its base with what its body names, a
  literal or a preset, and never ties with it. Kind is inherited: the
  refiner's position matrix, invocation dispatch, and every reader of the table read the composed
  entry's scope, so a refined name is root-/extension-/record-headed exactly as its base
  resolves.
- **Kind/scope is API** (§15's "names are API", strengthened): a higher-layer
  redefinition of the base may change the refiner's resolved scope — legal (the window
  floors), with the refiner's body re-validating against the new scope as located compose
  errors in the refiner's own text (§15.2(b)'s class, now reachable via a head). The §15.3
  interposition warning gains a head-kind clause naming the flip
  (`…, redefining its head from record Jvm to record Other`). The clause names the scope of the
  highest floored point at or below the layer of the reference, and the scope of the composed name
  (`headFlipClause` in `PresetComposer`).
- **Out of scope, deliberately**: AMBIENT rule heads stay concrete/matching (the analogue of §14's
  narrowing 1 — ambient rules are unnamed graph sources); §13's anchor-doc winner rule extends
  unchanged (the refiner's own anchor doc names the refined entry; inherited leaves keep the
  innermost name's doc/provenance via the fill-only-null stamp).

### 17.4 Shadow warning text

The §5.1 declaration-site warning becomes `"preset '<x>' is shadowed by <kind> '<x>' and can
never be invoked or referenced"`, where `<kind>` is `root block name`, `extension block name` or
`record` — "invoked" alone has understated the dead-ness since §14 shipped (a shadowed name is
never a reference edge either), and §17.3 widens the same fact to head position. The composition
reports it at the key of the name's first contribution, and composes the name all the same.

The code does not meet this text today for a preset named after the declared name of a root or an
extension. The warning then names that declaration's block name:
`preset 'JavaLibrary' is shadowed by root block name 'javaLib' and can never be invoked or
referenced`. `firstConcreteMatchLabel` in `DefaultsEntryResolver` marks it with a `TODO`. Whether
such a preset is shadowed at a position that reads only block names is open (§5.1).

### 17.5 Value-position references decompose — a preset is a bundle, not a value

Supersedes §14's narrowing 3, by the **uniformity rule**: one merge model at every position. A
record/union-typed value-position reference inside a NAMED rule body no longer contributes a whole,
pre-evaluated value; it **decomposes exactly as the equivalent plain body would**, with the
referenced bundle riding §17.2's inherited plane. The normative statement is a desugaring:

> `prop ref { body }` inside a named rule contributes what `prop { body }` contributes
> (presence + the body's ordinary WRITTEN decomposition, container ops included), plus the
> referenced bundle's cells as INHERITED-plane contributions of the referencing point —
> innermost-name stamps preserved, definition sites untouched.

The code does not meet the desugaring today when a rule body nests one value-position reference in
the body of another and one container leaf is written in both, as in
`c: holder { a refA { inner refB {} } }` where `inner { tags … }` is written in `refA` and `tags` in
`refB`. The composition of the table then throws an `IllegalStateException`.
`COMPOSE_INVOKING_LAYER` in `PresetComposer` marks it with a `TODO`. Which of the two references a
leaf takes is open (§17.2).

Consequences, each deliberate:

- **Same-base references compose.** Two incomparable contributors delegating one property to the
  SAME bundle — one bare, one refining (`dep base {}` vs `dep base { tags { append ["foo"] } }`)
  — converge on the inherited leaves and compose the refinement above them, instead of the
  whole-value poison the same intent used to produce. This is the motivating case: the same-name
  mergeable set is already a per-leaf deep-merge context, and whole placement was a granularity
  cliff inside it.
- **Different-base references leaf-merge — the disjoint union is SILENT.** A preset is a bundle of
  contributions, not a value: two bundles meeting at one property union their disjoint leaves
  silently (like any other agreeing-or-disjoint contributions), converge silently where they agree,
  and take the ordinary per-leaf poison of composable-defaults-spec §6.4 where they disagree —
  labels naming the REFERENCING contributors (the actionable identities), related locations at the
  bundles' own text. There is deliberately NO "distinct bundles merged" advisory: announcing it
  would re-specialize references against the plain bodies they now desugar to. Per-leaf provenance
  (each leaf names its own innermost bundle) is the visibility mechanism.
- **Reach is inherited from the plain-body semantics**: the bundle's cells are re-rooted under
  the referencing property — `(R, P)` becomes `(carrier, [prop:R] + P)` — exactly where a plain
  body's own leaves land (composable-defaults-spec §7.2), so a reference is observationally its
  bundle's plain body, including that reach: the referencing position, not every `R`.
- **Written still beats inherited** (§17.2, unchanged): a body literal or op inside ANY
  contributor's reference — or a plain body beside someone else's reference — orders above the
  inherited plane where the poset is silent. The former mixed-shape collision (a whole-placed
  reference meeting a plain body at one cell), which an earlier implementation left as an engine
  crash rather than a defined outcome, is structurally unreachable: no whole-value producer
  remains, so there is nothing to mix.
- **Unions resolve at branch granularity first**: the reference contributes its base's branch as
  an inherited branch cell (+ leaves under the branch step); cross-contributor branch disagreement
  stays the one branch-switch poison — no cross-branch leaf chimera is expressible.
- **Display is unchanged**: the rule's embedded effective tree (hover, effective view,
  `explainValue`) still renders the evaluated merged record — decomposition changes what a
  reference CONTRIBUTES, not what it shows.
- **Config-side invocation is untouched**: this section is compose-time rule-body semantics
  only; a `.xdl` document's own value-position invocation keeps §6.2/§6.3's activation-merge
  behavior verbatim.

§14's narrowing 1 (references are legal in NAMED rule bodies only) is now the last standing
narrowing, unchanged.

## Open issue: a container contribution applied once per invocation

A preset can be invoked by another preset's bundle, and again in the config body. It then
contributes its container ops at both invocations:

```
presets [
  deps: hot { names { append ["n"] } }
  stack: app { deps {} }
]
```

With the config `stack { deps {} }`, `hot.names` evaluates to `["n", "n"]`. The configs `stack {}`
and `app { deps {} }` each give `["n"]`. §6.2 rejects two invocations of one extension in one body.
The bundle's invocation and the config's are in different bodies, so nothing rejects them. The fold
then counts the contribution once for each invocation. Scalar leaves are not affected, since the
later invocation takes precedence.

A ruling is required on the second invocation of a preset that the bundle already applies. It can be
a no-op, an error, or the duplication that it is now. The visual editor does not offer the preset at
an extension that the bundle already activates. A reproduction is the
secret gist https://gist.github.com/h0tk3y/5b7523c2a744a435990df5f59007e763.
