# The branches of a union and their labels (spec)

Status: normative, implemented, with the open question of §6 and the gap in the checks that §5
states.

This document specifies the branches of a union type of the schema language. It states the set of
branches that a union alias resolves to, and the label by which each branch is addressed. It also
states the unions that the registry build rejects, and how a reader reports the branch of a value.
The syntax of a union, and how a configuration selects a branch, are in the root `README.md`,
"Union Types", "Structural Inference" and "Typed Record Definition". The registry build of `:xdl-eval`
(`libs/eval`) enforces the rules.

The document gives each rule with its reason, and the alternative it was chosen over where the
repository records one. Where a declaration holds the details of a rule, the document names it and
does not restate it. Every declaration it names is in `:xdl-eval`, unless the text gives another
module.

## 1. A union is a flattened set

### 1.1 Flattening

A union type is declared only by a type alias, as in `type U = A | B`. The registry build resolves
its branches into a list that holds each type at most once (`resolveUnionType` in
`RegistryBuilder.kt`, and `ResolvedUnion.branches`).

A branch whose type is a union is flattened. The branches of that union take its place, in their
order, and the union itself is not a branch. With `type A = Int | String` and `type B = A | Bool`,
the branches of `B` are `Int`, `String` and `Bool`. A transparent alias of a union, such as
`type AU = U`, is flattened the same way.

### 1.2 The merge

A type that a union reaches a second time through a flattened union merges into the branch that is
already there (`mergesInto` in `RegistryBuilder.kt`). A union composed of two unions that share a
type then has that type once. With `type U1 = R | S`, `type U2 = R | T` and `type U3 = U1 | U2`,
the branches of `U3` are `R`, `S` and `T`.

A branch written in the declaration itself merges with a branch of a flattened union in either
order. With `type A = Int | R`, both `type B = A | R` and `type C = R | A` have `R` once.

Without the merge, a block that only `R` accepts would match two branches of `U3`. The evaluator
would report it as ambiguous between `R` and `R`.

Two branches are the same type when their resolved types are equal. Every kind of branch merges:

- a record only with itself, since a `ResolvedRecord` compares by identity;
- a primitive with a primitive of its kind;
- a list or a map with a list or a map of equal element, key and value types;
- a refinement with a refinement of the same alias name, base and predicate.

A refinement reached through a transparent alias has the name of that alias. With
`type AP = Port`, the branch `AP` is a type distinct from `Port`, and the two do not merge. They
then collide by shape (§2.1).

### 1.3 What the kept branch keeps

The branch that is kept is the first occurrence. It keeps its position in the list, its `///`
comment, and the alias it came through, which a message of §3 names. Each branch of a flattened
union keeps the `///` comment written on it in the union that declares it. A `///` comment
written on a branch that names a union documents that union as a whole, and is dropped when the
union is flattened.
`UnionBranchMergeSpec` checks the order, the kinds of branch that merge and the comment kept.

### 1.4 A type written twice in one declaration

The merge is a property of composition. A type written twice as direct branches of one declaration
does not merge. Its two branches have one label or one shape, and collide (§2). A transparent alias
is a spelling of its type and not a composition. So `R` is written twice in `type AR = R` and then
`type U = AR | R`. A direct branch merges into a flattened one only once. So with
`type A = Int | R`, `R` is written twice in the declaration `type D = A | R | R` as well.

## 2. The label of a branch

Each branch of a union has a label, the name by which the branch is addressed. A label is one of
three kinds of name:

- a named branch, a record or a refinement, has a name of the schema (§2.2);
- a primitive has the name of its kind, `Bool`, `Int`, `Float`, `String` or `Symbol`;
- a list or a map has its shape, `[]` for a list and `[:]` for a map, the configuration
  language's empty-list and empty-map literals. A shape has no element type.

The three kinds never share a name. The primitive names are reserved, so no declaration has one
(`README.md`, "Names And Keywords"). No name of the schema starts with a `[`. The two rules below
make each label unique within its union, by shape and by name. A union is then a set of branches
with pairwise distinct labels.

### 2.1 By shape

A union has at most one branch for each primitive type, one list branch and one map branch. The
rule, with how a refinement, a container and a transparent alias count and its examples, is stated
in `README.md`, "Union Types". This section holds its reasons.

A record has no shape. A union may have several record branches, and a configuration selects one
by its keys or by a typed head (`README.md`, "Structural Inference", and §6).

The first reason is the binding of a value that is not a block. A configuration binds a scalar to
the branch of its primitive kind (`branchAcceptsKind` in `EvaluatorImpl.kt`). It binds a list
literal to the list branch, and a map literal to the map branch. With one branch for each shape, at
most one branch accepts such a value, and the binding has no tie to break. A refinement branch
accepts a scalar of its base when its predicate holds. A container literal is bound by its brackets
and not by its content. An empty `[]` could not choose between `[Int]` and `[String]`.

The rule also makes the shape an address. A list or a map branch has no name, so its shape is its
only label. A doc reference names such a branch by its shape, as in `[U.[]]`
(`docs/specs/xdls-doc-references.md` §2), and so does the label of a value (§4). With the rule, a
shape is a unique address in every schema that builds, and not a convention that a schema could
break.

### 2.2 By name

The named branches of a union, its records and its refinements, have distinct labels (`README.md`,
"Union Types", with an example). The label of a named branch is `renderTypeName` of its type:

- for a record, its simple name, the last segment of its qualified name. A transparent alias of
  the record does not change it, since the alias resolves to the record;
- for a refinement, the name of the alias it is written as. A transparent alias of a refinement
  gives the branch its name. So with `type AP = Port`, the label of the branch `AP` is `AP`.

So a union of a refinement `a.Name` and a record `b.Name` is rejected. Two unions may each have a
branch named `Rec`, since the rule holds within one union.

The label is the name by which a reader outside the declaration addresses a named branch:

- a typed record with a bare head, such as `Rec { … }`, selects the record branch of that simple
  name (`ResolvedUnion.recordBranchNamed`);
- a doc reference `[U.Rec]` names the branch of that label (`XdlsDocResolver.branchName`);
- a message, and the dump of an effective definition, name the branch of a value by its label
  (`renderTypeName`);
- a reader of an evaluated value may switch on the label of its branch (§4).

With two branches of one label, each of these would name two branches. A qualified head,
`b.Rec { … }`, would still select one of them (§6), but none of the other readers has a qualified
form. The rule makes the label of a named branch a unique address, as §2.1 does for a shape.

The rule replaced an earlier design, in which two named branches could share a simple name. A doc
reference to either was then reported as ambiguous, and no form of reference named one of them
(`docs/specs/xdls-doc-references.md` §8, Q1). With the rule, such a union is an error at its
declaration, and that ambiguity cannot arise.

## 3. The errors

A union that breaks a rule of §2 does not build. The error is an error of the registry build, an
R-class error (`EvalError`). The build resolves every type alias before any property, an alias
that no property names included (`docs/specs/schema-registry.md` §1.2 and §2, step 5). So such a
union fails the build whether a property uses it or not. Its error comes before the error of any
property, and a registry build reports only its first error (`docs/specs/schema-registry.md` §3).

`checkBranchDistinctness` in `RegistryBuilder.kt` checks the rules over the merged list of §1, in
its order. The error is reported for the first branch that collides with an earlier one. It is
located at that branch as it is written in the declaration. A branch that came from a flattened
union is located at the branch that names that union.

The message names the two branches and the rule they break:

- a branch that came through an alias under another name is followed by `(via '<alias>')`. The
  alias is the flattened union, or a transparent alias (`viaNameFor`);
- two different declarations with one label are each named by their qualified name;
- a record written twice is reported with the clause that a union lists a type only once. Any other
  type written twice is reported with the clause of its shape.

Two refinements of one name and one base, in two packages, collide both by shape and by name.
They are reported with the clause of the shape, which `checkBranchDistinctness` tests first
(`collisionClause`).
The scenarios of `unions-branch-collision.yaml`, under
`libs/eval/src/jvmTest/resources/eval-scenarios/`, give each message.

### 3.1 A branch of type `default`

No branch of a union may be the quotation type `default`, or a type that holds it, such as
`[default]` (`checkNoDefaultRuleBranch` in `RegistryBuilder.kt`). A branch is selected by a value.
`default` is a quotation type (`docs/specs/defaults-as-typed-data.md` §3.2), with no value that
could select a branch. The error is located at the branch.

The rule is a check of its own, at the union, since no other check covers such a branch. The check
of where `default` may stand runs at the type of a property (`docs/specs/defaults-as-typed-data.md`
§3.3). The checks of §2 would not find such a branch either. `default` has neither a shape nor a
name, and `[default]` would collide only with another list branch. Without the union's check, an
alias that no property names could hold such a branch, still build, and reach a reader of every
union alias (`docs/specs/schema-registry.md` §1.2).

Since the aliases resolve first, a property whose type is such an alias reports the error of the
branch, and not its own. A nested union reports its `default` branch at its own declaration, which
resolves before the union that composes it. A transparent alias of a quotation slot, such as
`type Rules = [default]`, is not a union, and is checked where a property uses it.

## 4. The label of a resolved branch

The evaluator gives a value of a union type the type of the branch it selects
(`EffectiveValue.type`). That type is the resolved branch of the value. A reader that addresses the
branch of a value, or switches on it, reads its label (§2). A union alias is never a resolved
branch, since the build flattens it (§1.1). With `type A = Int | String` and `type B = A | Bool`,
the label of a value of `B` is `Int`, `String` or `Bool`, and never `A`. The labels of a union are
pairwise distinct (§2). So a reader that switches on a label has no tie, and no arm for a union
alias.

In `:xdl-eval`, `XdlsDocResolver.branchName` gives the label of a branch of each kind. It takes the two
shapes from `DocReferenceScanner` in `:xdl-text`. `renderTypeName` gives the label of a named branch
and of a primitive. For a container, it writes the type with its element types, such as
`[String]`, for a message or the dump to name the type. That text is not a label.

The label of a container has no element type. A union has at most one list branch and one map
branch, so an element type adds nothing to the address. A label is also written in several
modules. Some write it from the text of a schema, and some from a resolved type. With element
types in the label, each of them would have to spell those types alike.

Other modules write and read the labels on their side, and they must agree with this section. On the
Gradle side, the vocabulary is the contract of `ConfigurationNode.resolvedBranch()` in
`xdl-api`, and the two shapes are `UnionBranchLabels` in `:xdl-conventions`
(`docs/specs/conventions-charter.md` §3.3).

## 5. The names of the primitive kinds

Two enums name the primitive kinds: `xdl.schema.ast.PrimitiveKind`, of the schema AST, and
`xdl.eval.PrimitiveKind`, of the resolved types. The label of a primitive branch is the name of a
constant (§2). A module that writes the label takes it from the enum that its input carries. So
the two enums have the same names, or one branch would have two labels.

The law, with the order of the names, is stated at `xdl.schema.ast.PrimitiveKind`, and
`xdl.eval.PrimitiveKind` points at it. The bridge between the two, `resolved` in
`PrimitiveKinds.kt`, maps each case. The compiler checks that it maps every case, and not that the
names agree. `PrimitiveKindNamesSpec` checks the law. The law is not a member of `:xdl-conventions`
(`docs/specs/conventions-charter.md` §4).

The checks have a gap today. The second test of `PrimitiveKindNamesSpec` reads the names and the
ordinals of the two enums, and does not call the bridge. A bridge that maps `Int` to `Float` would
pass it. The `TODO` of that test states the work.

## 6. The typed head of a record branch

A typed record at the position of a union, `Head { … }`, selects the record branch that its head
names (`ResolvedUnion.recordBranchNamed`). A bare head names a record by its simple name, and a
qualified head by its qualified name (`docs/specs/defaults-as-typed-data.md` §3.1). A bare head
that names no record branch may name a preset instead (`docs/specs/presets-spec.md` §6.1 and
§6.2).

Today, a head names the record and never a transparent alias of it. With `type AR = R` and
`type U = AR | Int`, `R { … }` is written in a configuration, and `AR { … }` is an error,
`'AR' is not a valid branch of union [R, Int]`. The head and the label of the branch are the same
name (§2.2). A refinement branch is never selected by a head, and its label is the name of the
alias it is written as.

Whether this is the design is an open question. The question is how a record branch written
through a transparent alias is addressed. Today it is addressed by the name of the record. The
other reading would address it by the name of the alias, as a refinement branch is. No spec
decides it. The name a head takes is the label of §4. An answer that changes it changes the label
for every reader, in each module that writes one.
