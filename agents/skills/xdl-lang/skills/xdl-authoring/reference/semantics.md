# XDL semantics & legality rules

The rules a change must honor. Grouped by topic. When authoring or modifying, check the
relevant rule *before* writing; when reading/explaining, use these to reason about what a
file means.

## Properties, defaults, optionality

- Every declared property is **required** unless it has a default (`x: Int = 8`) or is
  **optional** (`x: Int?`).
- **An optional property cannot have a default.** `x: Int? = 3` is a schema error. (Optional
  already models absence; a default would contradict it.)
- A required property must be **supplied** — by the config, or by the composed **defaults
  environment** a build layers under it (a `defaults [ … ]` rule contributed at the plugin /
  settings / project / init layer, or a preset layer an invocation activates; see
  `effective-values.md`). The evaluator consults the config first, then that environment, then
  the schema default: only when all three supply nothing is the config invalid (`missing
  required property 'name' on 'Pizza'` — the message always names the owner). A rule headed
  on a record TYPE supplies that record's leaves but never conjures the property that HOLDS
  one — `R { p "42" }` alone leaves `missing required property 'r' on 't'` firing. A rule
  that writes the property's own body (`S { r { … } }`) does satisfy it: the nested body
  contributes a presence marker, so the record materializes even when the config omits it,
  and only its own uncovered required leaves then error.
- A property with a default may be omitted; its **effective value** is then the default, with
  **provenance = default** — unless a defaults rule overrides it, in which case provenance is
  the winning `userDefault` (e.g. `settings default for root javaLib`) or `preset`.
  If supplied in the config, provenance = config. (Provenance is
  machine-queryable — `xdl-lsp-client effective` / `explain`; see `effective-values.md`.)
- A property may be assigned at most once in a config (`property 'x' is assigned more than
  once`).
- Config value types must match the schema (`type mismatch: expected String, got Int`).
- **A map key must be a primitive or a refinement of one.** `[K: V]` accepts any type as its
  value, but `K` must be `Bool`, `Int`, `Float`, `String`, `Symbol`, a refinement of one of
  those (a `Symbol` set refinement included), or a transparent alias that resolves to either.
  A record, list, map or union key is not supported — a union is rejected even when every
  branch is a primitive: `map key type 'Rec' is not supported: a map key must be a primitive
  type (Bool, Int, Float, String, Symbol) or a refinement of one` (R-class, registry build,
  located at the key type expression). Key by a primitive and put the compound part in the
  value: `[String: Coord]`, not `[Coord: String]`. The rule holds wherever a map type is
  written — a property type, an alias RHS, a union branch, a list element, a nested map value.

## Roots, records, extensions, traits

- A **root** is a top-level blueprint with one block name block. A config picks its
  root by the top-level block name, bare or qualified by the root's package (*Root
  block names* below). A file has exactly one top-level body (`multiple top-level bodies are not
  yet supported`).
- A **record** is a reusable property bag used as a property type. Records are written in
  config anonymously (structural) or typed (`Name { … }`).
- A **trait** is a capability contract. It may declare properties or be a bare marker. A
  trait is **not** a type — you cannot use a trait as a property type.
- Types opt into a trait with `with` (`root T with Trait`, `record R with Trait`,
  `extension E with Trait`). Trait properties are **merged** into the owner, so a trait
  property collides if the owner also declares it (`property 'name' declared in both root
  'T' and trait 'X'`).
- An **extension** is an optional fragment spliced into the bodies its `for` clause names: a
  **trait** (every body carrying it), a **root** (that root body), another **extension**
  (its block, wherever that extension is active) or a **record** (every instance of it,
  wherever it sits — list element, map value, union branch). A type alias is the one thing a
  `for` cannot name. Extensions are always optional; an applicable-but-unused extension is
  **inactive**.
- Activating an extension requires its `{ ... }` block (`extension 'dependencies' must be
  activated with a '{ ... }' block`).
- Using an extension whose required trait the target lacks is an error (`extension 'X'
  requires trait 'Y', but root 'T' does not declare it`); using one somewhere it does not
  target at all names the bodies it does, grouped by kind (`extension 'Snapshots' is only
  applicable to extension 'Dependencies'`).

## Trait intersections & nested extensibility

- `with A & B` requires **all** listed traits — the owner carries every one.
- In a `for` clause the two halves read differently: named bodies are **alternatives**
  (`for E1 & E2` applies to either), while traits are **constraints** on whichever body
  matched — `for T & X` applies to `T`, and only while `T` carries `X`. Drop `X` from `T` and
  the extension stops applying rather than widening to every other `X`-carrier.
- **Every root, record and extension body is extensible by default.** There is nothing to
  opt into; `closed` (below) is the only way to opt out, so anyone can extend anyone's body
  unless its author closed it.
- `with <Trait>` means one thing everywhere: this body **carries** that trait. The trait's
  properties merge in, and trait-targeted extensions find the body through it. It does not
  decide extensibility.
- Clause order is uniform and fixed: `name` → `with <Trait>` → (extensions) `for <Target>`.
  In `extension E with U for T`: `for T` = where E splices in; `with U` = the traits E's body
  carries. The two are independent.
- Self-targeting (`extension E for E`) and target cycles (`A for B` plus `B for A`) are legal.
  Nesting is written block by block in the configuration, so it is always finite.

## `closed`

Bodies are extensible by default, and `closed` is the opt-out: it **withdraws a body from
extension**. It is a modifier before the declaration keyword (`closed root T { … }`,
`closed record R { … }`, `closed trait X`, `closed extension E for X { … }`); there is no
`closed type`.

- **No extension applies to a closed root, record or extension body** — not through a trait
  it carries, not by name. Activating one there is `unknown property 'e'; extension 'E' cannot
  be activated on closed root 'T'`.
- **Naming a closed declaration as a `for` target is a schema-build error at the reference**:
  `'T' is closed and cannot be extended`. A **closed trait** is not a target at all —
  `'X' is closed and cannot be an extension target` — while every type that carries it is
  unaffected.
- **Nothing warns in the schema.** An extension left with no body to splice into is as quiet as
  one whose target trait nobody carries.
- **`closed` takes nothing else away.** `closed T with X` is legal: X's properties still merge
  into T, T still carries X, and a trait-headed defaults rule (`default X { … }`) still reaches
  T. The body evaluates exactly as an open one does.
- **Closedness is per body, never deep.** Closing a root says nothing about the records it
  uses as property types.
- Closing a declaration other schemas already extend **breaks them on purpose**, at their `for`
  clause rather than silently at runtime.

## Union types

- Unions are **alias-only**: `type U = A | B`. Inline `|` in a property type is a syntax
  error (`union types must be declared via 'type' alias`). To use a union, name it with a
  `type` alias, then reference the alias.
- Unions compose (`type T = U | Int`) and may contain primitives, records, refinements,
  lists and maps.
- **At most one branch per primitive type, one list branch and one map branch** — three
  categories, each capped at one. A refinement counts as its base primitive (`Small | Int`,
  `Small | Tiny` are rejected) and a transparent alias counts as the shape it aliases
  (`type L = [Int]` then `L | [String]`). Diagnostics:
  `union branch 'Int' collides with branch 'Small': both ground to Int; …`,
  `union branch '[String]' collides with branch '[Int]': both are list types; …`,
  `… both are map types; …` (R-class, registry build). The reason is dispatch and addressing:
  a container literal is picked by its bracket shape (an empty `[]` cannot tell `[Int]` from
  `[String]`), and a structural branch has no name, so shape is the only handle tooling has
  on it.
- **Named branches must have distinct names.** A record's or refinement's name is the address
  a typed record definition (`Rec { … }`), a `[Union.Branch]` doc reference and a generated
  facade's dispatch all use, so `type U = a.Rec | b.Rec` is rejected — nothing a config could
  write would reach the second. Several record branches are still normal; two of them
  answering to one name is not. Diagnostic: `union branch 'b.Rec' collides with branch
  'a.Rec': both are named 'Rec'; a union's named branches must have distinct names — a value
  selects its branch by name` (R-class). When a pair collides on both counts (two same-named
  refinements over one base) the ground-primitive message is the one reported.
- **A union is a set.** Composing unions (`type U3 = U1 | U2`) flattens them and *merges* a
  type both carry, so `U1 = R | S` with `U2 = R | T` gives exactly `R | S | T` — first
  occurrence wins, keeping its `///` docs. The caps and the distinct-name rule are checked on
  the merged result, so composing two unions that each carry a *different* list still
  collides. What never merges is one type written twice as direct branches of a single
  declaration — `R | R`, or `type AR = R` then `AR | R` (an alias is a spelling, not a
  composition): `union branch 'R' collides with branch 'R' (via 'AR'): both are R; a union may
  list a type only once`.
- **Resolution order for a config value:** (1) **structural inference** — pick the branch
  whose properties unambiguously match; (2) if ambiguous, the author must use a **typed
  record** (`Branch { ... }`). An unresolvable ambiguity is an error (`ambiguous record value
  matches branches [This, That]; clarify with 'BranchName { ... }'`).
- A typed record must name a real branch (`'Other' is not a valid branch of union
  [This, That]`).
- **A typed head names the record itself, not an alias to it.** With `type AR = Rec` and
  `type U = AR | Int`, a config writes `Rec { … }`; `AR { … }` is not a branch name. A record
  answers to its own name. A *refinement* alias behaves differently — `type Port = Int where …;
  type AP = Port` makes the branch answer to `AP`.
- Structural inference **widens** for extensions: a record-with-trait still matches even when
  the value carries a block name contributed by one of that trait's applicable extensions.
- Ambiguous unions are legal but discouraged — prefer distinct property sets so inference
  works without typed records.

## Refinement types

- `type X = Base where <predicate>`, base must resolve to a **primitive**.
- Predicate vocabulary is closed (comparisons, `in` range, `in` set, `length`, `matches`).
- Predicate/base must agree: `length` and `matches` are String-only; range membership needs
  Int/Float; set/comparison literal types must match the base.
- You **cannot refine a refinement** (`base type 'A' is itself a refinement`).
- A value failing the predicate is an **evaluation** error, not a parse error (`value does not
  satisfy refinement 'Port': expected it in 1..65535`).

## Names, packages, resolution

- Symbol tables are keyed by fully-qualified name (package + simple name). Empty-package
  schemas use single-part names.
- **Single-part** name resolution: own package first, then each imported package; a tie is an
  error (`ambiguous reference 'Foo'; defined in 'a', 'b'`). **Multi-part** (qualified) names
  resolve absolutely.
- Config files need no imports — the root is selected from the validation environment by
  the top-level block name.
- A configuration **block head** follows the same split: a bare name resolves as its position
  always has — a root block name at top level, a record's simple name at a typed record, and at a
  `[default]` rule head any root or extension block name or type name, trait, or record — while a
  **qualified** one (`pkg.Name`) resolves absolutely. Everywhere but the top level it resolves by
  **declared** qualified name: because a package declares each name once across every kind, it names
  at most one declaration — so there is no kind prefix and none is needed. At the **top level** a
  qualified head is a qualified **block name** instead (`pkg.javaLib` names the root package `pkg`
  declares with block name `javaLib`), since the top level only ever names roots by block name. The
  two spellings do not cross, and each miss points at the other: `a.JavaLibrary { … }` at the top
  level is `'a.JavaLibrary' is not a valid root; a top-level body names a root by its root
  name; did you mean 'a.javaLib'?`, and `a.javaLib { … }` as a rule head is `unknown target
  'a.javaLib' in a defaults rule; a qualified rule head names a declaration by its declared name;
  did you mean 'a.JavaLibrary'?`.
- In the editor, completion never offers a package name by itself, and typing `.` never opens it.
  Invoked after a package and its dot — at the top level, a rule head, or a head at a union value —
  it offers what that package declares that resolves there written qualified (a block name at the top
  level, a declared name at a rule head), each replacing only the segment after the dot, plus the
  next segment of any deeper package (`com.` → `example`). A dotted name where nothing qualified is
  legal — a property name, a plain value — gets no suggestions.

## Root block names

- A block name is not a qualified name, so two roots in different packages may declare the same
  one. The schema still builds and both roots stay fully usable (extensible, trait carriers,
  `for` targets, reachable by declared name), but the bare block name no longer names either at the
  top level: it is **poisoned**.
  - The schema build **warns** at each declarer (`W-ROOT-BLOCK-NAME-SHARED`): `roots 'a.App'
    (at a.xdls:3:3) and 'b.App' (at b.xdls:3:3) both declare block name 'app'; a top-level body must
    write it qualified, as 'a.app' or 'b.app'`. Its advice is for a top-level body alone, the one
    position the block name is poisoned at.
  - A config headed by the bare block name is an **error** naming every declarer and how to reach
    each: `ambiguous block name 'app': 'a.App' (at a.xdls:3:3) and 'b.App' (at b.xdls:3:3) both
    declare this block name; qualify it as 'a.app' or 'b.app'`. Write the head qualified —
    `a.app { … }` — which the editor offers as a **Qualify as 'a.app'** quick fix. The qualified
    block name is always accepted, shared or not.
  - Only a package separates two roots. Two declaring the same block name in **one** package, or
    one declared in **no** package, have no qualified spelling; the message says so (`they cannot be
    qualified apart, so one of them must be renamed`, or `'App' is in no package and cannot be
    qualified, so reaching it requires renaming it`), and renaming a block name is the only fix — one
    per same-package group, which is why the advice comes one clause per package when there are
    several (`'d.One' and 'd.Two' cannot be qualified apart, so reaching them requires renaming
    one; 'e.One' and 'e.Two' …`).
  - As a `[default]` rule head a shared block name is simply ambiguous (`ambiguous target 'app' in a
    defaults rule; it matches a.App, b.App — qualify the name to disambiguate`) — qualify it by the
    root's **declared** name (`a.App { … }`), the rule-head spelling.
  - A shared block name is never offered bare by completion or suggested by a did-you-mean, and a
    `[root:app]` doc reference to it is ambiguous (its declared name still resolves). Its
    qualified spelling is offered once the package is typed: invoking completion after `a.`
    offers `app`, replacing only the segment after the dot.

## Block name collision rules (extensions)

- Among the extensions applicable to one body, block names must be unique, and must not collide
  with that body's declared properties. Both are computed at schema build, but they surface
  differently:
  - two extensions sharing a block name for the same scope → a build **warning**, not a build
    failure (`in root 'T': extensions 'E1' and 'E2' (declared at …) both declare block name
    'shared'; both will be unusable in this scope until renamed`). The hard error is **per config,
    on activation**: a config writing `shared { … }` fails with `extension 'shared' is invalid:
    'E1' (at …) and 'E2' (at …) both declare this block name`, while a config that never activates
    the block name evaluates fine (the warning still stands);
  - extension block name vs a property → build error, no config needed (`extension 'E1' blockName
    'shared' conflicts with property 'shared' on root 'T'`).
- The same block name may mean different things under different bodies — uniqueness is per body,
  not global.

## Error discipline (how failures are reported)

- **Schema build** halts on the first error (R-class); **config evaluation** collects multiple
  (C-class). Every diagnostic carries `file:line:column`.
- A few schema-build findings are **warnings** (W-class): they don't fail the build, and the
  matching hard error, if any, fires per config (the extension-block name collision above, a root
  block name two roots share).
- When a config property/element fails, evaluation omits just that node and continues, so you
  can get several diagnostics from one file.
