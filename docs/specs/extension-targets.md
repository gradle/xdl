# Extension targets and closed declarations (spec)

Status: normative, implemented.

This document specifies the bodies that an extension applies to, and what the `closed` modifier
withdraws from a declaration. The `for` clause of an extension names its targets. The registry build
of `:xdl-eval` (`libs/eval`) resolves the clause, and computes for each body the extensions that apply
to it. The evaluator reads the result where a configuration activates an extension. The root
`README.md` introduces these rules with examples, in "Extensions", "Traits", "Trait Intersections"
and "Nested Extensibility". How the language server shows the targets of an extension is §6.

The document gives each rule with its reason, and the alternatives that lost where the repository
records them. Where a declaration holds the details of a rule, the document names it and does not
restate it. The classes of the diagnostics are those of `docs/specs/defaults-as-typed-data.md` §0.
An R-class error is an error of the registry build, a C-class error an error of an evaluation, and a
W-class diagnostic a warning.

## 1. The extensible scopes

Every root, record and extension declares a body, and each of these bodies is an extensible scope
(`ExtensibleScope`). A body is extensible with nothing to opt into, and the `closed` modifier
withdraws it (§4). A record is extensible at each of its instances, wherever it sits: a property
value, a list element, a map value or a union branch.

A `with` clause means one thing at every declaration. The body carries the traits that the clause
names (root `README.md`, "Traits"). The properties of each trait merge into the body. An extension
that targets the trait applies to the body through it (§3.3). A body with no `with` clause is
extensible all the same.

The body of an extension is a scope of its own, apart from the scopes its `for` clause names. Its
`with` clause names the traits of that body (`ResolvedExtension.traits`), and its `for` clause names
its targets (`ResolvedExtension.targetTraits` and `ResolvedExtension.targetScopes`).

## 2. The `for` clause

### 2.1 What a target names

A `for` clause names one or more declarations, joined with `&`. Each is named by its declared name,
never by a block name: `for JavaLibrary`, not `for javaLib`. A name resolves as every reference of a
schema resolves (`docs/specs/schema-registry.md` §4.1).

A target names a declaration of one of four kinds:

- a trait, which targets every body that carries the trait and is not closed;
- a root, which targets the body of that root;
- an extension, which targets the body of that extension, wherever the extension is active;
- a record, which targets every instance of that record.

A type alias is the only kind that a target cannot name, an alias of a record included. A target is
a declaration, and an alias is a type. Naming one is an R-class error at the name,
`'Count' is a type alias and cannot be an extension target`. Naming a closed declaration is an error
too (§4.2). `resolveExtensionTargetRef` in `RegistryBuilder.kt` holds these checks.

A root, a record and an extension are targets of one kind, a named body. The build binds the three
alike (`ExtensionTarget.OnScope` in `RegistryBuilder.kt`, and §3.2).

### 2.2 The declared name of an extension

The declared name of an extension is a name like that of a record or a trait. It is in the namespace
that the declared names of every kind share in a package (`docs/specs/schema-registry.md` §4.1, and
`existsAsAnyKind` in `RegistryBuilder.kt`). Its consequences:

- `record Foo` beside `extension Foo` in one package is a duplicate declaration.
- `x: E`, where `E` is an extension, is the error
  `'E' is an extension and cannot be used as a property type`.
- `with E` is the error `'E' is not a trait`.
- An extension declared in the package of a reference hides an imported trait or record of the same
  name.
- An extension in one imported package and a record of the same name in another make the name
  ambiguous.

The block name of an extension is not in that namespace, and a `for` clause never names it (§2.1).

### 2.3 Named bodies are alternatives, traits are constraints

A `for` clause can join named bodies and traits with `&` (root `README.md`, "Trait Intersections").
The two halves are read differently:

- The named bodies are alternatives. A body is one declaration, so naming several means any of them.
  For example, `for E1 & E2` targets the body of `E1` and the body of `E2`.
- The traits are constraints on the alternative that matched. For example, `for T & X` targets the
  body of `T`, and only while `T` carries `X`.

With no named body, only the traits decide. `for X & Y` applies to every scope that carries both
traits and is not closed. The test is `isApplicable` in `RegistryBuilder.kt`. An extension applies
to a scope when the scope carries every trait of the clause. When the clause names bodies, the scope
must also be one of them.

The reason is the evolution of a schema. When a schema drops `X` from `T`, an extension `for T & X`
stops applying. It never widens to the other carriers of `X`. The build does not unite the named
bodies with the carriers of the traits (`populateExtensionTargetScopes` in `RegistryBuilder.kt`). A
united set would reach every carrier of `X`, and not only `T`.

A clause `for T & X`, where `T` does not carry `X`, builds with no diagnostic. The extension applies
to no scope, and activating it in the body of `T` is the C-class error of §3.5.

### 2.4 Self-targets and target cycles

A `for` clause may name the extension it belongs to, as in `extension E for E`. Two extensions may
name each other. Neither is a diagnostic, and the build has no detector of cycles.

A configuration activates an extension with a block written in it, one block at a time. It nests
extensions as deep as they are written in it, so every nesting is finite. The only descent not
written in a configuration is the materialization of a scope by a default, such as the activation
of an extension. `defaultDescentPath` in `EvaluatorImpl.kt` bounds it, since a default does not
materialize a scope that is already on the current descent.

An extension whose only target is itself builds, and applies only to its own body. That body is
reached only by activating the extension, so no configuration can activate it.

## 3. Applicability

### 3.1 The applicable extensions of a scope

The registry build computes, for each extensible scope, the list of the extensions that apply to it
(`SchemaRegistry.extensionsFor`). The evaluator reads that list at each body, and computes no
applicability. Several evaluations read one registry at once with no coordination, and no member of
the registry changes after the build (`docs/specs/schema-registry.md` §7.1).

`precomputeApplicableExtensions` in `RegistryBuilder.kt` builds the lists. For each extension, it
tests a set of candidate scopes with `isApplicable`, rather than every pair of a scope and an
extension. The candidates of a clause that names bodies are those bodies. The candidates of a clause
of traits only are the extensible scopes that carry its rarest trait.

The list of a closed scope is empty (§4.1). The list of a scope holds the extensions in registry
order (§3.7).

### 3.2 The named targets, bound in a second pass

The build resolves the extensions in declaration order. A `for` clause may name an extension
declared later, in the same schema or in another, or the extension it belongs to. The
`ResolvedExtension` it names may then not exist yet.

So the build resolves a named target in two steps. When it resolves the clause, it checks the name
and records its qname (`directTargetsByExtension` in `RegistryBuilder.kt`). After the last extension
is resolved, `populateExtensionTargetScopes` binds each qname to its scope. The first step reads the
`closed` flag of a later extension from its declaration, so a closed one is reported at the name
(§4.2).

`ResolvedExtension.targetScopes` holds the named bodies when the clause names any. Otherwise it
holds the extensible scopes that carry one of the traits of the clause. The build fills it after the
traits of every scope are set, in the same second pass.

### 3.3 Two indexes from a trait to its carriers

Two relations join a trait to a body. The body carries the trait when its `with` clause names it.
The body is extensible through the trait when it carries the trait and is not closed. The build
keeps one index for each relation (`build` in `RegistryBuilder.kt`):

- The index of the carriers holds every scope that carries the trait, a closed scope included
  (`SchemaRegistry.scopesWithTrait`). A defaults rule headed by the trait reaches each of them
  (`docs/specs/composable-defaults-spec.md` §7).
- The index of the extensible carriers leaves out the closed scopes. It gives the scopes of
  `targetScopes` that come from traits, and the candidates of §3.1.

One index would not do. With the index of the carriers only, `closed root T with X` would gain the
extensions that target `X`. With the index of the extensible carriers only, it would lose the
defaults rule `X { p 1 }`. `RegistryBuilderSpec` asserts both halves in one test, which a shared
index would fail.

`isApplicable` does not read the `closed` flag. A clause of traits that no extensible scope carries
has an empty `targetScopes`. The test then admits every scope that carries all the traits, a closed
one included. Its callers pass only extensible scopes, so no closed scope gets an applicable
extension.

### 3.4 Block names that collide in one scope

Two extensions that apply to one scope may declare the same block name. The build then reports a
W-class warning, one for each scope and block name. It is located at the first of the colliding
extensions, by document and then by offset. The build removes all of them from the list of that
scope, so none of them is usable there. An extension of another block name stays usable in that
scope.

Writing the block name in that scope is then a C-class error. It names each colliding extension with
its declaration site (`SchemaRegistry.findCollidingExtensions`).

The collision is local to a scope. Two extensions that apply to different scopes do not collide,
whatever their block names. A closed scope has no applicable extension, so no collision is reported
in it. The warnings are reported in registry order of the scopes: the roots, then the records, then
the extensions, each in declaration order (`build` in `RegistryBuilder.kt`).

An extension whose block name is a property of a scope it applies to is an R-class error, at the
extension. The properties of the scope include those that its traits merge in. The build checks this
before it removes the colliding extensions (`checkExtensionPropertyConflicts` in
`RegistryBuilder.kt`). A block name that collides with another extension and with a property is then
this error, and not the warning.

### 3.5 Why an extension does not apply to a body

A name written in a body is an unknown property when no property and no applicable extension takes
it, and it invokes no preset. A block name that collides in the scope gets the error of §3.4.
Otherwise, when some extension declares the name as its block name, the error gives the reason that
each such extension does not apply (`SchemaRegistry.applicabilityFailureReason`). The reasons are
tested in this order:

1. The scope is closed: `extension 'E' cannot be activated on closed root 'T'` (§4.3).
2. The scope lacks a trait of the clause, and is not in `targetScopes`, as in
   `extension 'Sbom' is only applicable to record 'Library' and requires trait 'LibraryEntry'`.
3. The scope lacks a trait of the clause, as in
   `extension 'E' requires trait 'X', but root 'T' does not declare it`.
4. The scope is not in `targetScopes`, as in
   `extension 'Sbom' is only applicable to root 'A', 'B' and record 'Library'`.
5. The build removed the extension from the scope because its block name collides there (§3.4).
   Only a preset invocation reports this reason, since a written block name that collides gets the
   error of §3.4 first: `preset 'auditPack' activates extension 'Audit', which is invalid here:
   'Audit' (at schema.xdls:4:1) and 'LegacyAudit' (at schema.xdls:5:1) both declare block name
   'audit'`.

An empty `targetScopes` counts here as holding the scope, as it does in `isApplicable` (§3.3).
Reasons 2 and 4 list `targetScopes` grouped by kind (`formatTargetScopes` in `SchemaRegistry.kt`).
The roots come first, then the records, then the extensions, each group in the order of
`targetScopes`.

The list is to name only the scopes that the extension applies to. The code does not meet this
today. For a clause of several traits and no named body, its `targetScopes` holds every extensible
scope that carries one of the traits, and the list names each of them. With `for A & B`,
`root P with A` and `root Q with B`, a third root reports
`extension 'E' is only applicable to root 'P', 'Q' and requires traits 'A', 'B'`, and `E` applies
to neither. A clause that names bodies beside a trait lists each named body too, also one that
lacks the trait. With `for T & X`, where `T` does not carry `X`, a root `U` reports
`extension 'E' is only applicable to root 'T' and requires trait 'X'`, and `E` applies to no scope.
The `TODO` of `applicabilityFailureReason` marks the work for both cases.

When no extension declares the name, the error suggests near names
(`SchemaRegistry.unknownPropertySuggestions`). They are drawn from the properties of the scope, the
block names of its applicable extensions, and the names of the presets that activate one of them
(`docs/specs/presets-spec.md` §6.1). An activation in a defaults rule body reports the same reasons
(`SchemaRegistry.extensionApplicabilityError`). An extension-headed preset invocation names the
extension and then gives the reason (`SchemaRegistry.applicabilityFailure`), as in
`preset 'p' activates extension 'E', which cannot be activated on closed root 'T'`.

### 3.6 Structural inference

An anonymous block at a value of a union type selects a record branch by its keys (root `README.md`,
"Structural Inference"). The keys that a record branch accepts are its properties and the block
names of its applicable extensions (`SchemaRegistry.recordBranchAcceptsKeys`). So a block name that
only an extension contributes still selects the branch. A block name that collides in the record
(§3.4) is not among them, and a closed record accepts its properties only.

### 3.7 The order of the activated extensions

The activated extensions of a body (`EffectiveRecord.activeExtensions`) are in two groups:

1. The extensions that a written block or a default activates, in the order of the list of the
   scope, whatever the order of the configuration.
2. The extensions that a preset invocation activates, in the order of the invocations in the body.

The list of a scope is in registry order. That is the order of the schemas given to the build, then
of the declarations in each. The second group follows the evaluation. An invocation is found after
the first group is complete, in the scan of the names that no property and no applicable extension
took. That scan is in `evaluateRecordBody` in `EvaluatorImpl.kt`. The dump and the effective view
write the extensions in this order.

## 4. Closed declarations

### 4.1 What `closed` withdraws

`closed` is a modifier written before `root`, `record`, `trait` or `extension` (root `README.md`,
"Names And Keywords"). On a root, a record or an extension, it withdraws the body from extension. No
extension applies to the body, through a trait it carries or by name (`ExtensibleScope.closed`).
Every body is extensible otherwise (§1), so `closed` is the only way a schema refuses extension. A
`with` clause does not decide it.

`closed` takes nothing else from a declaration:

- the body evaluates as an open body does;
- the `with` clause still carries its traits and merges in their properties;
- a defaults rule headed by a trait the body carries still reaches it (§3.3).

Closedness belongs to one body, and is never deep. Closing a root says nothing of the records that
its properties use. Each record is closed or not by its own declaration.

On a trait, `closed` makes a `for` clause that names the trait an error (§4.2). The bodies that
carry the trait are not closed by it.

### 4.2 A closed declaration named as a target

Naming a closed declaration in a `for` clause is an R-class error at the name. A closed root, record
or extension reports `'T' is closed and cannot be extended`. A closed trait has a message of its
own, `'X' is closed and cannot be an extension target`. It is not a target at all, while its
carriers can be (`resolveExtensionTargetRef` in `RegistryBuilder.kt`).

The suggestions for a name that does not resolve at a `for` target leave out the closed declarations
(`docs/specs/schema-registry.md` §5.2).

### 4.3 An extension activated in a closed body

Writing the block name of an extension in a closed body is the C-class error of an unknown property.
Its reason is the closedness, as in
`unknown property 'e'; extension 'E' cannot be activated on closed root 'T'`. The reason is tested
first (§3.5). A closed scope is in no `targetScopes`, so the other reasons would report that
consequence, and not its cause.

### 4.4 A closed carrier is silent

`closed root T with X` is legal and silent, also when `T` is the only carrier of `X` and an
extension targets `X`. No diagnostic reports that the extension then applies to no body. An
extension that targets a trait no body carries is silent in the same way.

### 4.5 Closing a declaration breaks its extensions

A schema that closes a declaration breaks the extensions that other schemas declare for it. This is
by design. When the extension names the declaration, its `for` clause is an R-class error at the
next registry build (§4.2). The break is reported at the target, and is not a difference of behavior
at evaluation. When the extension reaches the declaration through a trait, the extension no longer
applies to it. A configuration that activates it there reports the C-class error of §4.3.

## 5. Extensions and defaults

A defaults rule activates an extension by writing its block in the rule body. The activation is
keyed by its path from the head of the rule (`docs/specs/composable-defaults-spec.md` §7.2). So a
nested activation reaches only the position that the rule names. A rule body that activates an
extension on a closed carrier is a located error of the rule (§7 of the same spec).

## 6. How tooling shows a target

A `for` clause says where an extension can be activated. That is a fact of dispatch, and says
nothing of what the extension is: `extension M with Tagged for Named` carries `Tagged`, and applies
to `Named`. Two views of a schema in the language server show what a declaration is, and leave the
targets out.

- The type hierarchy reports a schema relation. A declaration is a subtype of each trait that its
  `with` clause names, and of each union that admits it as a branch. The `for` clause is left out
  in both directions, so `M` is a subtype of `Tagged` only, and `Named` does not list `M`. With the
  targets folded in, the subtypes of a trait would mix two relations, the bodies that carry it and
  the extensions that target it. The exclusion is of the clause, whatever kind of declaration it
  names (§2.1). `TypeHierarchyProvider` in `:xdl-lsp` holds the relation.
- The outline of a schema shows under a declaration a group for each trait of its `with` clause,
  with the properties that the trait supplies. It shows no `for` target of an extension, since a
  target supplies no property to the body of the extension (`SchemaDocumentSymbols` in `:xdl-lsp`).

Since the two views leave the targets out, the hover of an extension is where the language server
shows them. Below the title of the extension, it gives two lines (`SchemaDecls.formatExtensionHover`
in `:xdl-lsp-core`):

- `for …`, the clause as the author wrote it;
- `applies to: …`, the scopes the extension applies to, read from the applicable extensions of
  each scope (§3.1).

The second line can leave out a body that the names of the clause reach: a named body that lacks a
trait of the clause (§2.3), a scope where the block name of the extension collides (§3.4), and a
closed body that carries a trait of the clause (§4.1). The doc comment of `formatExtensionHover`
gives why the line reads the applicable extensions and not `targetScopes`, how it labels a scope,
and the line of an extension that applies to no scope.

Find-references and rename read a `for` clause as they read a `with` clause or a property type: as
a reference to the declaration that it names. Each target spells the declared name of a trait, a
root, an extension or a record (§2.1). So find-references from a declaration, or from a `for`
mention of it, reports every `for` clause of the universe that names it, and a rename of its
declared name rewrites each one. A rename that left a clause would leave it naming nothing. A
qualified target, such as `a.Server`, is reported and rewritten by its last segment, and the package
qualifier is kept as written (`docs/specs/defaults-as-typed-data.md` §3.1). A rename of the block
name of a root or an extension leaves every `for` clause alone, since no clause spells a block name.
The type hierarchy leaves the clause out because a target says nothing of what an extension is,
while a reference says where a name is written. `FindReferences` and `Rename` in `:xdl-lsp` hold
the walks.
