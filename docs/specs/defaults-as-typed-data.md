# Defaults as typed data — de-special-casing the `defaults { }` block

**Status: normative, implemented**, with the open question that §4.2 states. The §7 decisions
hold. This design changes only the SURFACE and the COLLECTION mechanism for defaults; the
composition semantics it sits under — layers, authority, specificity, conflict, poison — are
defined in §0 and are explicitly NOT touched. This document is self-contained. Its companion
designs, and its role as the representation and extraction substrate that composable defaults
(`docs/specs/composable-defaults-spec.md`) build on, are recorded in the closing "Related
documents" section.

§4.2 states an open question, with the code's present behavior. §2 records the code before this
design. The top level and a shared block name, which §3.1 summarizes, are specified in
`docs/specs/root-block-names.md`.

## 0. Base model (defined here; preserved unchanged by this design)

Everything the sections below lean on is defined here. This design changes how defaults are *spelled*
and *collected*; the composition model that consumes them is unchanged.

**Schema scopes, their kinds, and the registry.** A **schema scope** (or just **scope**) is a named
schema construct that owns a set of properties against which a body of property assignments resolves.
Its four kinds are the **root** (a top-level definition blueprint — the root a configuration
instantiates), the **record** (a reusable structured value type usable at property position), the
**trait** (a capability contract: a named property set a scope opts into via a `with` clause — never
itself a property type), and the **extension** (a body fragment spliced into the scopes its `for`
clause names — by trait, by root, by extension or by record; every root, record and
extension body is extensible unless declared `closed`). A root or extension is named twice — by its capitalized **TYPE name** (e.g.
`JavaLibrary`) and by its lowercase **block name** (the name a definition is instantiated or spliced
under, e.g. `javaLib`) — and the two spell the SAME scope; records and traits are referred to by
their single simple name. The **registry** is the built symbol table over all in-scope schemas —
every scope keyed by its qualified name with its resolved properties, traits, and extension
applicability — produced once by `SchemaRegistry.build` (whose assembly-time failures are the R-class
errors below) and immutable thereafter.

> The schema-language `for` above — an extension's splice target — is **not** the `for` that §1
> and §2 mention. Those sections describe the `defaults { }` micro-grammar that this design
> deletes, whose `for T { … }` entry form headed a rule by a trait or a record. A rule head has no
> `for`. It names a trait or a record by its name (§3.1).

**Defaults, layers, authority, contributor.** A **default** is a rule that supplies a value for some
property of some schema scope when the configuration does not. Default sources form a fixed
precedence ladder — the **layer** order (total): `schema ‹ plugin ‹ settings ‹ project ‹ init ‹
config`. At a scalar cell, a whole layer dominates every layer below it. A container cell folds
the points of every layer (`docs/specs/composable-defaults-spec.md` §2). Within the plugin layer,
**authority** is the partial order of the plugin-dependency (reachability) graph: a plugin's defaults
outrank those of the plugins it depends on. A **contributor** is the owning component that ships a
default — its jar or project artifact — not a file or a block.

**Rules and specificity.** A **rule** is one quoted defaults entry (a `Head { … }` targeting a
scope). **Specificity** ranks a single contributor's own competing rules, least to most specific:
`trait ‹ trait-intersection ‹ record/extension ‹ root`. The trait-intersection rank sits strictly
between single-trait and record/extension, so a rule targeting `A & B` (carriers of BOTH traits) is
more specific than one targeting `A` alone. Specificity is *intra-contributor only*: a same-specificity
tie between DIFFERENT contributors stays a conflict rather than being broken by source order — that
would violate XDL's order-irrelevance invariant, that declaration order carries no meaning. Within
one contributor, a rule whose path names more of the enclosing context is more specific than a rule
of a shorter path, whatever their ranks (`docs/specs/composable-defaults-spec.md` §7.2). Config
values and non-rule contributors rank most-specific.

**Cells, conflict, poison, value equality.** A **cell** is one slot the defaults machinery resolves:
a property at a rule path, a head scope and the steps below it
(`docs/specs/composable-defaults-spec.md` §7.2). When comparable contributions to a cell disagree,
the higher wins; when INCOMPARABLE contributions disagree — a **conflict**, two contributions the
precedence order cannot rank yet whose values are unequal — the cell is **poisoned**. Poison is
carried as DATA, not raised eagerly, and never falls through to a lower layer's value. Agreement is
free: two contributions with equal values never conflict — **value equality** compares union values
by resolved branch plus payload and map values order-insensitively. Neither the contributor nor the
place where a value is written enters value equality (`valueKey` in `:xdl-eval`), so two contributors
that write one value agree. Only genuine, incomparable disagreement poisons. Where a presentational
order over contributors is ever needed it is a single canonical total order over contributor
identity (owning-component coordinate) — a tiebreak only, never a resolution axis.

**Diagnostic classes.** Three phases:

- **R-class** — assembly-time, configuration-independent, single-error-halt (the errors
  `SchemaRegistry.build` raises). A poisoned cell is not an R-class error. The composition DETECTS
  it once, when it builds the defaults environment, also independent of any configuration. That
  build is not the registry build. It reports C-DEFAULT errors and W-class warnings.
- **C-class** — per-evaluation, multi-error collected, reported during per-project evaluation. A
  poisoned cell is REPORTED per instance here, and only when a final instance materializes the cell. **C-DEFAULT**
  is the C-class code family for located hard errors raised while building the defaults environment
  (resolving rule heads and bodies) — e.g. an unknown or ambiguous rule target, reported regardless
  of any particular project.
- **W-class** — warnings, orthogonal to the above. Each poisoned cell emits one unconditional assembly
  warning that names its contributors and self-clears once resolved — the only signal for a poison
  that no instance ever reaches.

**Quotation invariants** (this design's own, and the reason the redesign is sound). Two scopes bound
every rule: its **host scope** — the root scope that ENCLOSES the `defaults` property the rule
sits in — and its **target scope** — the scope named by the rule's HEAD, whose properties the rule
body supplies. Every invariant below turns on the same discipline: a rule body is validated and
projected against its TARGET scope and is never evaluated against its HOST scope.

- **Eager validation** (a language-level guarantee): an invalid default is a **located hard error at
  the contribution site**. A rule body is validated by evaluating it once against its TARGET scope, so
  diagnostics are authoritative right at the rule.
- **Eager, shared projection**: rule bodies are evaluated ONCE, eagerly, against the target scope; the
  projection then PLACES the pre-evaluated value wherever the default applies. A quoted rule carries a
  lightweight **scope key** — a re-resolvable handle to its target scope — rather than a resolved scope
  object.
- **Quotation**: a rule body is a pure function of its AST — it is never evaluated against its HOST
  scope.
- **Closure**: a rule body may not assign a `default`-typed property (no defaults-about-defaults).
- **Confluence** (the theorem quotation + closure give): contributions are a pure function of
  `(document ASTs, registry)`; extraction of the defaults commutes with evaluation. Evaluating a
  document first and reading the quoted rule values back out of the effective tree would yield
  byte-identical contributions.

**The single contribution protocol.** A root hosts a defaults slot when it declares a `[default]`-typed
property, in its body or through a trait it carries (§3.3). Hosts are found by that type, not by an
enumeration of roots and not by the name of the property. The extraction reads the property whose
declared type is `[default]` (§4.2, `SchemaRegistry.defaultRuleProperty`). The Gradle bootstrap
declares the capability trait `Defaults { defaults: [default]? }`, and its roots `Settings` and
`PluginDescriptor` carry it. The trait is a convenience of that schema and not a part of the
protocol. A root that declares the property in its body hosts a defaults slot as well.

**Ownership.** All user-defaults logic lives in the `:xdl-defaults` engine, which depends on `:xdl-eval`;
`:xdl-eval` stays minimal (config-or-schema default plus a defaults-environment query) and never depends
on `:xdl-defaults`. This design changes the engine's INPUT type — quoted rule lists instead of a
distinguished defaults block — but none of its semantics.

**The baseline and composable defaults.** When this design was written, a default was monomorphic
and whole-value: it supplied a complete value that replaced the whole cell, with no per-element or
deep composition, and a nested-record default was complete, not a partial merge. Composable
defaults (`docs/specs/composable-defaults-spec.md`) fold container contributions element by element
across layers, and merge records pointwise (its §7). They are built on the representation that this
document defines.

## 1. Motivation (owner's considerations)

The current `defaults { }` block is special-cased, with two costs:

1. **It robs the name `defaults` from the user namespace.** A property named `defaults` whose value
   opens with `{` is unconditionally parsed as a defaults block — no schema can declare an ordinary
   `defaults` property of record type.
2. **The block's interior is its own sub-language.** The entry forms (`head { … }`,
   `extension head { … }`, `for T { … }`, `for A & B { … }`) don't look or behave like anything
   else on the configuration-language surface.

The redesign direction:

1. `defaults` stops being a quasi-keyword — the name returns to the user namespace.
2. Defaults fit within existing configuration-language constructs, with first-class schema-language
   integration.

Two forces point at a concrete shape:

1. A defaults slot accepts *many* rules → it should be a **list container**.
2. Each rule is naturally expressed with the existing **discriminated-record syntax**
   `Discriminator { p0 v0 … }`.

The configuration syntax then becomes uniform, with no special rules:

```configuration
settings {
  defaults [
    RootProject { name "foo" }
    javaLib { debug true }
  ]
}
```

On the schema side, defaults-validation semantics hang off a **builtin type**. Two candidates:

1. A **`default` builtin** meaning "a defaults rule with the existing semantics":

   ```schema
   trait Defaults {
     defaults: [default]?
   }

   root Settings with Defaults {
     settings {
       rootProject: RootProject?
     }
   }
   ```

2. A **`data` builtin** meaning "a quoted data entry, not evaluated initially", which the defaults
   environment builder consumes — with the advantage that `data` generalizes to any place free-form
   data is desirable (`defaults: [data]`).

## 2. Where the special cases lived before this design

This section records the code that this design replaced, as it was surveyed before the work. None
of the declarations it names for the old form exists today. The redesign was smaller than it looked,
because the schema side was ALREADY type-driven:

- **The one language-level magic string** was in the parser of `:xdl-data`: a property named
  `defaults` whose value opened with `{` parsed with the `DefaultsBlock` micro-grammar
  (`parseDefaultsBlock`, entry forms above; `extension`/`for` contextual at entry-head position).
  Everything downstream keyed off the AST node kind or the schema type, not the name.
- **A builtin type already existed**: bare `Defaults` — the builtin TYPE, since retired by this
  design and unrelated to today's trait of that name — resolved to `ResolvedDefaults` at registry
  build (`DEFAULTS_TYPE_NAME` in `RegistryBuilder`), and the bootstrap declared
  `trait DefaultsContributor { defaults: Defaults? }` carried by `Settings` and `PluginDefaults`
  (then-named: the trait is now `Defaults`, the root `PluginDescriptor`; the single contribution
  protocol, §0). The evaluator recognized the slot BY TYPE, then required the value be a
  `DefaultsBlock`.
- **Collection was purely syntactic**: `DefaultsComposer.collect` walked the AST for `DefaultsBlock`
  node-kinds — registry-free. This is the crux of §4.
- **Validation was eager**: rule bodies evaluated once against the TARGET scope via a sub-evaluator
  carrying an empty defaults environment; diagnostics were authoritative at the contribution site (an
  invalid default is a located hard error there — the eager-validation invariant of §0).
  `ResolvedDefault.value` is the pre-evaluated `EffectiveValue` the projection PLACES; it carries
  `documentName` + `layer`.
- **Head resolution was kind-aware but syntax-assisted**: bare head → root block name; `extension`
  head → extension block name; `for` head → trait ∪ record simple names (one shared namespace with
  kind resolution — precedent for widening), `for A & B` → trait intersections (which rank between
  single-trait and record/extension targets in the specificity order, §0).
- **Everything else keyed off kind/type**: dispatcher skipped `EffectiveDefaults` by sealed kind;
  facades never emitted the slot; the dumper rendered `for root|extension|trait|record`; the LSP
  host set was manifest-driven (`role: "defaults"`), block handling node-kind-driven.
- **defaults-about-defaults was un-enforced**: no hard evaluator rejection — the invariant
  "a block can't nest a block" lived in comments, a completion filter, and the engine's structural
  assumption. A rule body that set a `Defaults`-typed property silently produced an empty subtree.
  The redesign closes this (§3.3).

## 3. Proposed design

### 3.1 Surface

- **Delete the `DefaultsBlock` micro-grammar.** A defaults slot's value is an ordinary **list**
  whose elements are ordinary **discriminated records**. Each element is a `NamedBlock` at value
  position, the data-language AST node of a `Head { … }` form. Top-level bodies and value-position
  typed records parse to it too. A `NamedBlock` is a head followed by a brace-delimited body of
  property assignments. Its head is a scope expression, one or more components joined by `&`, each
  a qualified name of one or more segments, such as `Dep` or `a.Dep` (`NamedBlock.head` and
  `QualifiedName` in `:xdl-data`). The completion probe of the language server tracks the `[ … ]` of
  such a list as a frame of its own (`BodyFrame.Brackets` in `CompletionContext`, in
  `:xdl-lsp-core`). `extension` and `for` cease to be contextual keywords in configs. The name
  `defaults` returns to the user namespace — the bootstrap merely *uses* it conventionally via the
  trait.
- **Rule heads resolve kind-aware in one widened namespace**, type-name spellings included: root
  block names ∪ root TYPE names ∪ extension block names ∪ extension TYPE names ∪ trait simple names
  ∪ record simple names for a head of one bare name, and trait simple names ∪ record simple names
  for each bare component of a compound head. The two spellings of one scope (`javaLib { … }` /
  `JavaLibrary { … }`) resolve to the SAME target — dedup, specificity, and conflict all key on the
  resolved scope key, so mixing spellings across contributors cannot split a cell. A head that
  matches several declarations, of one kind or of several, in one package or in several, is a
  located ambiguity error (type-name spellings raise the capitalized collision surface with
  records/traits, covered by the same rule). Specificity ranks derive from the RESOLVED kind, not
  the syntax or spelling — the value-equality and specificity rules of §0 are unchanged. **One
  exclusion**: a QUOTATION-ONLY trait — one declaring at least one property, every one of them a
  `[default]` / `[String: default]` slot (the Gradle bootstrap's `Defaults` and `Presets`) — is not
  in the SOLO head namespace, because a single-trait rule's body may assign only that trait's own
  properties and a rule body may never assign a quotation slot (§3.3's closure rule), so every body
  such a head could carry is empty or an error; heading one is its own located error (§4.4). A
  COMPOUND head keeps every trait (`Defaults & Named { … }` selects the scopes carrying both and
  assigns the OTHER component's properties), as does an EMPTY marker trait, which declares no slot
  to be blocked by. The exclusion also frees the bootstrap's very generic simple names for a user's
  own same-named record or root — the bootstrap is folded into every Gradle universe. The exclusion
  cannot reach a COMPOUND component, which keeps every trait: `Defaults & X` beside a user
  `record Defaults` stays ambiguous written bare. **Qualified heads close that case**: a head component may
  be written as a qualified name (`xdl.gradle.bootstrap.Defaults & X { … }`) and a MULTI-PART one
  resolves ABSOLUTELY by qname, exactly as a qualified type reference does, while a single-part one
  keeps the widened simple-name namespace above unchanged. The grammar admits a qualified component
  at EVERY `NamedBlock` position — top-level body, value-position typed record, `[default]` rule
  element, `[String: default]` preset entry, and each component of a compound head independently —
  and the type system decides what each position accepts, the compound-head precedent exactly.

  Three consequences follow from declared names sharing ONE namespace per package (`RegistryBuilder`
  rejects a duplicate qname across every kind). There is **no kind prefix** and none is needed: at
  most one of root/extension/record/trait can answer to a given qname, so the cross-kind tie a
  bare head reports (`widget` matching a record's simple name, a root's block name and an
  extension's block name at once) dissolves into three distinct qnames. **A qualified rule head names
  a declared name, never a block name**: `a.JavaLibrary { … }` is the root, while `a.javaLib { … }`
  at a rule head names nothing — and, since its last segment is the block name of a root or an
  extension declared in the package written in it, its did-you-mean is the qname of each such
  declaration, sorted, after the reason (`unknown target 'a.javaLib' in a defaults rule; a
  qualified rule head names a declaration by its declared name; did you mean 'a.JavaLibrary'?`),
  replacing the near-miss pool, at a solo and a preset head alike; a compound component names a
  trait, which has no block name, and keeps its traits-only pool. And the **preset table is never
  consulted for a qualified head**, preset names being map keys and always bare.

  A tool that maps a qualified head to its document reads its last segment as the occurrence of the
  declaration, since that segment spells the declaration and the package qualifier names a package.
  So in the language server find-references reports, and rename rewrites, the last segment of each
  qualified component, and leaves the qualifier as written. Hover and goto answer on any segment of
  the component. `AstWalk.collectRuleHeadLocations` in `:xdl-lsp` holds the rule-head walk, and
  `EffectiveRecord.nameLoc` in `:xdl-eval` gives a typed record the range of its last segment.

  The TOP LEVEL is the one position that reads the other namespace. A top-level body names a root
  by its BLOCK NAME, bare or qualified, and never by a declared qname. So `a.JavaLibrary { … }`
  there is an error, whose did-you-mean is the root's qualified block name `a.javaLib` where it has
  one, the mirror of the rule-head hint above. A block name is shared when several roots declare it,
  in one package or in several. The top level, the diagnostics of a shared block name with their
  ways out, and the suggestions at a top-level head are specified in
  `docs/specs/root-block-names.md` (§2, §4 and §5). How a rule head and the other positions read a
  shared block name is in its §6.1.

  The existing "qualify the name to disambiguate" advice is therefore actionable, and the ambiguity
  error carries the matching qnames structurally (`C-AMBIGUOUS-TARGET` +
  `DiagnosticData.Suggestions`) so the language server offers one `Qualify as '<qname>'` code action
  per candidate that would resolve — at a compound component neither a record nor a trait another
  component of the head already names, since a record combined with `&` is refused and a repeated
  trait is refused (below). Completion offers a qualified name only as the CONTINUATION of one the
  author has begun. An earlier design offered a dotted partial nothing. Head completion keeps
  offering bare names, and never a package name or a package's first segment, while a partial
  already containing a `.` — a TRAILING one included, `x.` being one keystroke before `x.D` — is
  offered, where a head may be written qualified, the declarations in EXACTLY the package typed that
  resolve there spelled qualified, each by that position's own resolution rule: a qualified block
  name at the top level (one whose bare block name is shared included, a same-package duplicate not,
  since it has no qualified spelling), a declared name at a `[default]` head (roots and extensions
  by type name, records, the traits that are not quotation-only — never a block name), traits alone
  at a compound continuation (none the row already names), concrete declarations alone at a
  `[String: default]` head (never a trait, and never a preset name, the table never answering a
  dotted head), and a union's record branch at a value — plus the next segment of every deeper
  package holding such a declaration, which re-opens completion when accepted. Each item replaces
  the text from after the last dot before the cursor to the end of the dotted name, so a cursor in
  an inner segment replaces the segments after it too. Typing the `.` never
  opens completion by itself — it is no trigger character — so the continuation is always an
  explicit request (an invoked completion, or a client re-querying as letters follow the dot). A
  dotted partial where no qualified name is legal — a body's property or extension-activation name,
  a plain value, a `Symbol` set, a map key, a record-typed value (typed-record syntax being union
  disambiguation) — is offered nothing. At a compound continuation (`A & |`) head completion offers
  TRAITS only — the component's own did-you-mean pool, since a record combined with `&` is refused —
  and none a component the row has already written names, however it was spelled, since a repeated
  one is refused too; the did-you-mean leaves those out the same way. A symbol literal is not a
  dotted partial: `:a.b` is one token whose dots are its own, so a `Symbol` set refinement's dotted
  members complete at every value position — a union mixing the set with a record branch included —
  and each item there replaces the literal from its `:` (a server-side `textEdit`), since no
  client's word rules know the token.

  **A compound head names each trait once.** Each component resolves to a trait, by its simple name
  or by its qname, and a component that names a record is an error
  (`record 'X' cannot be combined in a trait intersection`). A component that names a trait that an
  earlier component of the head already names is an error at the repeat, whatever the spelling of
  either: `Dup & a.Dup` repeats `Dup` as `Dup & Dup` does
  (`repeated component 'a.Dup' in a trait intersection; '&' is idempotent, so each trait may appear
  once`). `&` is idempotent, so the repeat would change no scope. It is refused rather than removed,
  since a removed repeat would read `Dup & Dup` as the solo head `Dup`, whose rank is that of a single
  trait and not that of an intersection (§0). The key of an intersection is the set of its traits, so
  `A & B` and `B & A` are one key (`docs/specs/root-block-names.md` §7).
- **The declared type disambiguates rule-vs-record**: `RootProject { name "foo" }` under a
  `[default]`-typed property is a quoted rule. Under a property typed by a union with a
  `RootProject` branch, the same text is an ordinary record value, the typed record that selects
  that branch (`README.md`, "Typed Record Definition"). Under a `RootProject`-typed property it is
  an error, since typed-record syntax is reserved for union disambiguation
  (`evaluateRecordValueNamedBlock` in `:xdl-eval`). There the record value is `{ name "foo" }`.
  Uniform syntax, type-directed semantics — no grammar context needed.

### 3.2 Schema side: the `default` builtin (recommendation: option 1)

`default` is a builtin element type; a slot is `[default]` (optional in practice:
`defaults: [default]?` — optionals can't carry schema defaults, and absent-contributes-nothing is
the intent). Recognition stays at REGISTRY level exactly like today's `Defaults` (no schema-lexer
change; `default`/`Default` is not a schema keyword — verified). Semantics: **typed quotation** —

- the element value must be a `NamedBlock` whose head resolves in the rule namespace (§3.1);
- the body is NOT evaluated against the host scope; it is eagerly validated against the TARGET
  scope exactly as today (sub-evaluator, empty environment, located errors at the rule — the
  eager-validation and eager-projection invariants of §0);
- the effective representation is a quoted rule value (per-rule analogue of today's
  `EffectiveDefaultsEntry`: scope key + pre-evaluated properties + ranges) inside an ordinary
  `EffectiveList`.

**Why `default` over `data`:** both are quotation; the question is whether the quotation is typed.

1. The eager-validation guarantee (§0) locks "invalid default = located hard error at the
   contribution site" as a language-level property. `default` keeps validation in the evaluator.
   `data`, by its own definition, defers interpretation to its consumer — the guarantee would demote
   to a promise of the Gradle integration's environment builder.
2. Tooling derives behavior from the type: head completion from the rule namespace, body completion
   against the target scope, goto/hover into rules, the conflicting-defaults quick fix, provenance
   hover. With `[data]`, none of that is derivable from the schema — the LSP would have to
   special-case "the property named `defaults` on the `Defaults` trait" BY NAME, reintroducing
   exactly the coupling this redesign removes, one level up.
3. `data` answers a different question (an uninterpreted escape hatch) and weakens the schema
   contract; no second concrete use case is in hand today.

**Engineering caveat that keeps option 2 free:** implement `default` as two separable layers —
(a) a quoted-tree value representation, (b) rule validation on top. A future `data` builtin is then
layer (a) alone: same parser behavior, same effective substrate, near-zero rework, and `default`
retroactively becomes its typed specialization. Decide `data` when a real free-form need appears.

### 3.3 Two placement restrictions (new, load-bearing for §4)

- **R-class — declaration site**: a `default`-typed property may only be declared as a DIRECT
  property of a root, in its body or through a trait it carries. Trait-property merging makes it a
  declared property of the root either way. Not on records, not inside extension bodies, not as a
  union branch. As a map value, `default` is legal only in a String-keyed map of presets,
  `[String: default]`, under the same rule (`docs/specs/presets-spec.md` §2). Only a root then hosts
  a slot, as the single contribution protocol (§0) states, and this is what makes extraction
  registry-light (§4.2). Relaxing it later is additive.
- **C-class — rule-target closure**: a rule body may not assign a quotation-typed property, a
  `[default]` list or a `[String: default]` map (defaults-about-defaults), at any depth of the body.
  The resolution of the rule reports a located C-DEFAULT error at the property's name, such as
  `a defaults rule may not assign '[default]'-typed property 'defaults' (no defaults-about-defaults)`,
  and the property contributes nothing (`walkBody` in `DefaultsEntryResolver`). It checks the body of
  a named rule in the same way (`docs/specs/presets-spec.md` §4). This is not just hygiene — the
  confluence argument (§4.3) needs it.

### 3.4 The intersection-target problem — DECIDED: option (a), compound discriminators

`for A & B { … }` (trait intersections — the rank between single-trait and record/extension targets,
§0) has NO equivalent in the uniform surface: `A & B { … }` is not valid data-language syntax, and
the parser is schema-free, so "only inside `[default]`" context-sensitivity is not available.
Options:

- **(a) General grammar extension — compound discriminators** *(recommended)*: make
  `Ident (& Ident)* { … }` a valid `NamedBlock` head form EVERYWHERE in the data language. The
  `&`/AMP token ALREADY EXISTS in the data lexer (it was added for the current micro-grammar's
  `for A & B` form), so this is one parser production + the tree-sitter mirror + corpus regen —
  no lexer change. The type system rejects compound heads outside `[default]`. This is a
  principled reading — the discriminator becomes a *scope expression* — and keeps the parser
  schema-free with zero context-dependence.
- **(b) Drop intersection targets in v1**: rules target single names only; the specificity order
  keeps the intersection rank slot for a later re-add. Semantic regression: `A & B { p v }`
  (carriers of BOTH) is not expressible as `A { p v }` + `B { p v }` (carriers of EITHER; different
  fan-out AND different specificity). Acceptable only if no real-world usage exists yet — owner call.
- **(c) Schema-side named intersections** (`trait AB = A & B` aliases): a bigger schema-language
  feature; out of scope here.

Decision (owner, 2026-07-03): **(a)** — the only option that preserves current semantics AND full
uniformity; (b) and (c) are recorded as rejected.

### 3.5 Alternatives considered (whole-shape, beyond the chosen list-of-discriminated-records)

Prior art frames the space: systems that need selector-plus-specificity either grow a **selector
micro-language** (CSS, XSLT match patterns — expressive, specificity derived from selector shape,
but a sub-language needing dedicated tooling; today's `defaults { }` block is this camp) or encode
**selectors as structured data** (Kubernetes `matchLabels`/`matchExpressions`, ESLint flat-config
objects — fully uniform, verbose, tooling interprets structure instead of syntax). The chosen
design is the CSS lesson applied minimally: concede exactly ONE production (the compound head)
inside otherwise-ordinary syntax; everything else stays in the structured-data camp.

**A. Map-shaped slot — selector as map key.** `defaults [ javaLib: { debug true },
"Component & Publishable": { … } ]`. Zero grammar change TODAY (bare-ident map keys are the one
legal bare-identifier position; string keys are primitives; anonymous blocks are legal map
values); map-key uniqueness structurally enforces one-rule-per-target-per-contributor. Rejected
because: (1) intersections become selectors-in-STRINGS — the composition sub-parses key content,
and every tool that gets head tokens for free (completion, rename, semantic tokens, goto) must
parse string interiors; a trait rename produces string-content edits (the classic stringly-typed
selector failure mode). (2) Mixed lexical treatment (ident key for simple, string key for
compound) is a wart at exactly the boundary users hit. (3) A quiet expressivity regression: two
same-target rules with DISJOINT property sets are legal today (no cell conflict); key uniqueness
forbids the second entry outright.

**B. Fully structural rule records (Kubernetes/ESLint shape).**
`defaults [ { on [:Component, :Publishable] set { … } } ]`. Zero grammar change; intersection is
just a LIST of scope references; generalizes to selector algebra (negation, wildcards) if ever
wanted. Rejected because splitting target and body into SIBLING properties surfaces a deep
problem: the body's validation scope then depends on a sibling property's VALUE — dependent
typing, which the schema language rightly lacks — so `set` must be untyped quotation, dragging
the deferred `data` builtin in as a day-one REQUIREMENT and moving body validation out of the
type system into the composition layer. The discriminated-head form is precisely what keeps
selector and body in one syntactic unit so the head types the body. Also: permanent verbosity on
the common case, and symbols/strings-as-name-references (renames don't refactor) enter the
language. Worth revisiting ONLY if selector algebra beyond conjunction is ever needed.

**C. Schema-named intersections (trait aliases).** `trait Publishable = Component & Auditable` in
the SCHEMA; config heads stay simple idents (Rust's `trait Alias = A + B` is the precedent).
Rejected as the sole mechanism by an ownership inversion specific to this architecture: a
build-scripts universe has NO local `.xdls` surface (bootstrap + plugin schemas only), so the
build owner — the person who most plausibly needs a CROSS-PLUGIN intersection the plugin authors
never anticipated — cannot declare the alias without writing a plugin. Attractive as a future
COMPLEMENT (plugins naming their own common intersections), or if builds ever gain a local schema
file.

**Dead ends recorded:** nested selector refinement (`Component { Publishable { … } }`, CSS-nesting
style — a nested `NamedBlock` puns fatally with a property-of-record value); juxtaposed heads
(`Component Publishable { … }` — free grammar space that reads as a typo and collides with the
deliberate bare-identifier error class); extension indirection (an `extension x for A & B`
targeted by block name defaults the EXTENSION's properties, not the intersection carriers' own —
not equivalent, though plugins shipping such extensions may absorb some real-world intersection
demand); contextual `with` in heads (`Component with Publishable { }` — same change class as `&`,
wordier, overloads a schema keyword; strictly dominated).

## 4. The chicken-and-egg problem, thoroughly

### 4.1 Why there is a cycle at all

The composed `DefaultsEnvironment` is consumed by the same evaluation that contains the
contributions. A settings document has rules written in it and is evaluated under them: a
settings-layer default can satisfy a property of `settings { }`. A project build script has the same
shape, since its host folds the build's contributions with the project's before it evaluates the
script. A host that evaluates such a document runs these steps:

```
parse once
→ bootstrap registry
→ first pass (selecting {pluginManagement, plugins}, with no defaults)
→ plugin chain → complete registry
→ extract the document's contributions (type-directed, §4.2)
→ extract the plugins' contributions (against the complete registry)
→ compose the environment (DefaultsComposer.resolve, which needs the registry)
→ second pass = Evaluator.evaluate(registry, the same parsed file, sourceMap, defaults, rule resolver)
```

The second pass projects the environment onto the document itself. Before this design, the cycle
never bit because collection was syntactic: `DefaultsBlock` was a distinguished AST node, found
without a registry and so without an environment (§2).

The redesign deleted the distinguished node. A rule list is an ordinary `[ NamedBlock… ]`, and only
its declared type makes it a quotation slot, while types come from the registry. So extraction
became type-directed, and this section answers whether it can run after the registry exists but
before, and independently of, the environment.

### 4.2 The extraction pass (type-directed, environment-free, registry-light)

With the R-class declaration-site restriction (§3.3), extraction is:

```
extract(document AST, registry):
  for each top-level body B in the document:              (config invariant: exactly one)
    T ← registry.rootAtTopLevel(B.head)               (one map lookup: the top-level
                                                           reading of §3.1, a bare or qualified
                                                           block name)
    if T = null → no contributions from this document     (no such root, a compound head, or
                                                           a bare block name several roots
                                                           share: the top-level error is reported
                                                           by normal evaluation; nothing to
                                                           compose)
    for each AST property p of B:
      if T.declaredProperties[p.name].type == [default]:  (trait-merged props are declared props)
        for each element e of p.value:                    (a ListValue of NamedBlocks; any
          quote e (AST subtree + documentName + loc)       other value or element contributes
                                                           nothing, and the evaluation of the
                                                           document reports it, §4.4)
```

`DefaultsComposer.extract` runs this pass, and reports no error. A caller that knows the host of a
document from the document's role passes that root (`host`), and the pass then reads every body of
the document against it and does not read its head (`docs/specs/root-block-names.md` §6.1).

**A root with two slots of one shape is open.** The pass above extracts every `[default]`-typed
property that a body assigns. The registry build accepts a root that declares two of them. The
declaration-site rule (§3.3) limits where a slot is declared, not how many. The code extracts only
the first slot that the body assigns (`SchemaRegistry.defaultRuleProperty`, and
`SchemaRegistry.presetRuleProperty` for a map of presets). The rules of a second slot are then in
the effective tree but contribute nothing. The entries of a second map of presets are missing from
the table of presets.
Whether the registry build should reject a second slot of one shape, or the extraction should read
every slot, is an open question.

Properties of this pass, each load-bearing:

1. **Needs the registry, not the environment.** One root lookup plus a name-indexed
   declared-property scan. No body evaluation, no union resolution, no extension applicability
   scan, no recursion — all excluded by the declaration-site restriction. This is strictly less
   machinery than `evaluateSelectingNested` already uses in pass-1.
2. **Available exactly when needed.** In the settings flow (§4.1) the complete registry is joined
   (the `complete registry (worker, joined)` step) before composition (the `compose environment`
   step); extraction slots between them. The one ordering change:
   settings contributions are today collected CONCURRENTLY with registry assembly (pre-join,
   because syntactic); they move to after the join. The collect is microseconds against a
   millisecond-scale flow — no meaningful loss of overlap.
3. **Independent of pass-1.** Pass-1 (bootstrap registry, selecting mode) never touches the slot:
   `defaults` is not in `PASS1_PROPERTIES`, and selecting mode skips unselected properties
   wholesale. The current `evaluateDefaultsSlot` selecting-mode deferral is subsumed rather than
   ported.
4. **Project flow unchanged in shape**: `evaluateProject` runs extraction against
   `state.registry` (complete, frozen) before the re-fold — same slot in the sequence where
   `DefaultsComposer.collect` sits today.
5. **LSP flow**: hosts stay manifest-declared (`role: "defaults"` marks watch/refresh targets);
   extraction runs against the context's universe registry, which every defaults path
   (`contextDefaultsFor`, `ownDefaults`, `projectedDefaultsFor`) already has in hand. Degraded
   mode is not regressed: today a broken registry already yields no composition (collect is
   syntactic but resolve needs the registry), so "no registry → no contributions" is the status
   quo, reached one step earlier.
6. **Plugin wire**: the carrier still ships normalized TEXT (the closure invariant requires
   re-validation against the CONSUMING build's registry regardless of representation). The re-host
   becomes type-sound instead of name-magic: the carrier's `defaults [ … ]` and `presets [ … ]`
   texts re-parse as an ordinary body headed by the qualified block name of the bootstrap
   `PluginDescriptor`, `xdl.gradle.bootstrap.plugin { … }`, so that a root of another package with
   the block name `plugin` neither takes nor drops its slots. Extraction finds the slots because
   that root carries the traits — the same path as any other contributor document.
   `CarrierGenerator` slices the `[ … ]` list source by the property's declared type instead of by
   name + node-kind.

### 4.3 The confluence argument (why extract-then-evaluate is coherent)

Extraction reads the LITERAL rule lists from the AST; pass-2 later evaluates the same document
WITH the composed environment and embeds quoted rule values in the effective tree. For the design
to be sound, the two must agree — the environment must not be able to change the set of
contributions that produced it. Two invariants make this a theorem rather than a hope:

- **Quotation**: a `default` element's body is never evaluated against its host scope; its quoted
  content is a function of the AST alone. Defaults projection can therefore not alter what a rule
  *says*.
- **Closure** (the new C-class rule, §3.3): a rule body may not assign a `default`-typed property,
  so projection can never INJECT a rule into any document's effective tree that extraction did not
  see in its AST. (Before this design, an engine assumption papered over the hole. The resolution
  of a rule now enforces the rule, §3.3, since the design's soundness depends on it.)

Given quotation and closure together: contributions are a pure function of `(document ASTs,
registry)`. The environment is a pure function of `(contributions, layers, authority, registry)`.
Pass-2 consumes the environment but cannot feed back into either input. The dataflow is a DAG:

```
ASTs ──extract──► contributions ──compose──► environment ──► pass-2 / project evals
  ▲                                   ▲                          │
  └── parse (once) ───────────────────┴── registry ◄─────────────┘ (no back-edge: quotation + closure)
```

Equivalently: extraction commutes with evaluation — evaluating first and then reading quoted rule
values out of the effective tree would yield byte-identical contributions. (We extract first only
because pass-2 *wants* the environment; the commutativity is what makes that ordering safe.)

The same argument covers the self-projection subtlety (a settings default satisfying a settings
property — supported today, preserved) and the project re-fold: in both cases the environment
influences VALUES of ordinary properties, never the rule lists.

### 4.4 Edge cases, each with a defined outcome

| case | outcome |
|---|---|
| top-level root unknown or its bare block name shared by several roots (§3.1) / config parse-broken | extraction contributes nothing; the normal evaluation reports the located error (status quo — composition never had input) |
| `defaults` property present but not a list of rules | extraction contributes nothing from it; the evaluation of the host document reports the located C-class error: `type mismatch: expected [default], got Int` for a value that is not a list, `'defaults' is a rule list and has no composition ops; write the rules directly` for an op record, and `expected a defaults rule ('Head { … }')` for an element that is not a rule |
| rule head unknown / ambiguous | located C-DEFAULT error at the head, in the widened namespace of §3.1; an ambiguous head carries its rewrites (§3.1) |
| solo rule head names a QUOTATION-ONLY trait: a bare head that names nothing else, or a qualified head | located C-DEFAULT error at the head naming the reason (`trait 'X' cannot head a defaults rule on its own: every property it declares is '[default]'- or '[String: default]'-typed, which a rule body may not assign (no defaults-about-defaults); use a compound head ('X & <trait>') to target the scopes carrying it`) — never the generic unknown-target + did-you-mean, since the name does exist. A compound head with such a component is unaffected |
| rule body assigns a quotation-typed property | located C-DEFAULT error at the property's name (the closure rule, §3.3); before this design, an empty subtree with no error |
| duplicate heads within one list | unchanged: the specificity rule (§0) — intra-contributor only, a disagreeing same-specificity tie is a conflict and an agreeing one a redundancy warning (`docs/specs/composable-defaults-spec.md` §12.6), no source-order tiebreak. The list's order is deliberately NOT given semantics — order-irrelevance survives the container change. Revisiting last-wins is possible later but is a change to the composition semantics, out of scope |
| `[default]` declared on a record / extension / union branch | R-class located error at the schema (declaration-site restriction) |
| pass-1 | never sees the slot (not in `PASS1_PROPERTIES`; selecting skips unselected properties) |
| resolve-once fold | survives, keyed by the rule's node; see below |

**The resolve-once cache.** The evaluator embeds each rule of a quotation slot in the effective tree
as the entry that a rule resolver gives it (`DefaultsRuleResolver`). The fold of the environment
already resolved each rule of its contributions, so `DefaultsComposer.resolve` gives a resolver that
reuses those entries, keyed by the identity of the rule's `NamedBlock`. A caller that builds the
environment from a parse, and then evaluates the same parse with this resolver, resolves each rule
once. The entries of the named rules, from the folds of the preset table
(`docs/specs/presets-spec.md` §5.1), join the same cache, so the evaluator embeds a named rule as
the table composed it, a reference and a refined head included. The resolver resolves any other rule
again, with no preset table, such as a rule of another parse of the same text. Nothing writes the
cache after the fold, so parallel evaluations share the resolver.

### 4.5 Feasibility verdict

**Feasible, with the two §3.3 restrictions as necessary conditions.** The cycle is broken exactly
where it is broken today — contributions are computable before the environment exists — with the
mechanism upgraded from "syntactic node-kind walk" to "one root lookup + declared-property
scan," which is available at every point the current flow needs it (settings composition, project
re-fold, LSP overlay, plugin re-host). The confluence argument (§4.3) additionally requires
closing the defaults-about-defaults hole, which is a semantic improvement in its own right.

## 5. What must not change (locked decisions this design preserves)

- **Eager, shared projection** (§0) stands: rule bodies are evaluated ONCE, eagerly, against the
  target scope, and the projection places the pre-evaluated values; quoted rules carry lightweight
  scope keys. The resolution of a rule walks its body once and gives two results: the entry of the
  rule that the evaluator embeds in the effective tree (`EffectiveDefaultsEntry`), and the
  contributions that the composition folds into cells (`DefaultsEntryResolver`). The body of a
  value-position reference is the exception, walked twice (`docs/specs/presets-spec.md` §17.5).
- **Eager validation** (§0) stands: an invalid default is a located hard error at the contribution
  site.
- **The whole composition model of §0 is preserved**: the layers ladder with layer-dominance, the
  plugin-authority order, value equality, intra-contributor specificity (same-specificity ties
  across contributors stay conflicts; declaration order carries no meaning), poison-as-data,
  detect-once (at the environment build) / report-per-instance (C-class), the unconditional
  per-poison assembly warning (W-class), the canonical contributor comparison used only as a
  presentational tiebreak, and the `:xdl-defaults` engine owning all of it. The engine's INPUT type
  changes — quoted rule lists instead of a distinguished defaults block — but its semantics do not.
- **The single contribution protocol** (§0) holds as built. A host is found by the declared type
  of its slot, which the extraction reads, and not by a trait it carries. The `defaults` role of a
  selector in the multiverse manifest names the scripts that can hold defaults rules
  (`docs/specs/multiverse-manifest.md` §4.2), and does not make a root a host.
- The question that this design left open, whether a nested-record default is partial or
  complete, is answered by composable defaults, which merge records pointwise
  (`docs/specs/composable-defaults-spec.md` §7). They are built on this representation.

## 6. Migration inventory (relocations, not redesigns)

- `:xdl-data` parser — delete `parseDefaultsBlock`/`parseDefaultsEntry` + `DefaultsBlock`/
  `DefaultsEntry` nodes; add the compound-head production (decided, §3.4 — the `&`/AMP token is
  already in the lexer).
- tree-sitter-xdl — drop `defaults_block`; mirror the compound head; regen corpus; `XdlTranslator`
  in lockstep.
- `:xdl-eval` — `ResolvedDefaults` → `ResolvedDefault`-element builtin under `ResolvedList`;
  `evaluateDefaultsSlot` becomes list-element rule evaluation (quotation + eager target
  validation); new R-class declaration-site check; new C-DEFAULT closure check;
  `EffectiveDefaults(+Entry)` → quoted-rule value inside `EffectiveList` (per-rule node keeps the
  `EffectiveDefaultsEntry` payload); dumper re-renders (goldens change shape).
- `:xdl-defaults` — `DefaultsInput`/`Contribution` carry quoted rule lists; `DefaultsEntryResolver`
  keeps kind-aware resolution with the widened bare-head namespace; engine unchanged.
- `xdl-provider` — `DefaultsComposer.collect` call sites become `extract(ast, registry)` and move
  after the registry join; re-host string unchanged in spirit (`plugin { defaults [ … ] }`).
- `xdl-plugins` — `CarrierGenerator` slices the list by declared type.
- `:xdl-lsp` — completion inside rules (head namespace + target-scope body) re-derives from the
  type; the no-nested-defaults completion filter becomes redundant with the closure rule; defaults
  goto/hover/quick-fix/provenance re-plumb onto the new effective node; `InlayHintProvider.Defaults`
  class unaffected.
- Bootstrap schema — `defaults: Defaults?` → `defaults: [default]?` (one line; `Settings` +
  `PluginDefaults` — then-named, now `PluginDescriptor` — roots unchanged otherwise).
- Scenario corpus — defaults YAMLs rewrite surface + dumps; the composition scenarios' semantics
  stay identical (good regression signal: only `configuration:`/`dump:` sections should change).

## 7. Decisions (owner, 2026-07-03)

1. **Builtin casing/name — DECIDED: lowercase family for structural builtins.** The element type is
   `default` (the slot reads `defaults: [default]?`); a future `data` inherits the rule. Lowercase
   deliberately marks *structural* builtins as a lexical class distinct from the capitalized value
   builtins (`Int`, `String`, …).
2. **Intersection targets — DECIDED: compound discriminators** (§3.4 option a). `A & B { … }`
   becomes a general `NamedBlock` head form; gates the data-parser production + tree-sitter mirror
   work items (the `&`/AMP token already exists in the data lexer).
3. **`data` — DECIDED: deferred.** The design keeps it recoverable as the untyped substrate
   (§3.2's two-layer engineering caveat is therefore a requirement, not a suggestion).
4. **Sequencing — CONFIRMED:** land this before M2 parametric containers; M2 builds on the final
   representation.

## 8. Related documents

This document is the representation/extraction substrate for defaults: it defines how a default is
spelled (typed quotation, `[default]`), how defaults are collected (type-directed extraction), and
why that is sound (quotation + closure ⇒ confluence, §4.3). The composition algebra that consumes
the collected contributions is defined elsewhere and builds ON this substrate.

- **`docs/specs/composable-defaults-spec.md`** — the composable-defaults composition algebra:
  the six-op container fold (`seed`/`prepend`/`append`/`remove`/`reset`/`restrict`, plus the
  map-only `put`) over cells. Its op-records live INSIDE the quoted `[default]` rule bodies this document defines, and it
  names this document a hard prerequisite (the typed-quotation representation and the closure
  invariant are what give it a well-defined input shape and sound phase ordering). Implementation is
  one combined sequence: this design first, the container composition on top.
- **The base "defaults composition" design**, which this document and its companions replace, is the
  source of the composition foundations restated in §0: the layers ladder and layer-dominance, authority
  as the plugin-reachability graph, intra-contributor specificity, the poison-as-data /
  detect-once-report-per-instance / unconditional-assembly-warning model, contributor identity, the
  two-stage monotonic tower build, and the `:xdl-defaults` → `:xdl-eval` dependency direction.
- **The effective-defaults design**, which this document replaces, is the source of the
  eager-projection and scope-key details restated in §0 (rule bodies are evaluated once and the
  projection places the pre-evaluated value; the effective-definition dumper renders the effective
  defaults value; a quoted rule carries a re-resolvable scope key rather than a resolved scope
  object).

The declarations that §2 names locate the special-case handling that this design replaced, and are
not companion documents.
