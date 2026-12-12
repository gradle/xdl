# Root block names and the top-level namespace (spec)

Status: normative, implemented, with the deviations that §4.4, §5.1, §6.1 and §6.2 state.

This document specifies how the top-level body of a configuration names its root, and what happens
when several roots declare one block name. It covers the reads of the registry for a block name, and
the diagnostics of a shared block name. It also covers the suggestions at a top-level head, and the
label of a trait intersection in a message. The syntax of a root and of a package is in the root
`README.md`, "Root" and "Packages". A rule head names a declaration by its declared name. It is
specified in `docs/specs/defaults-as-typed-data.md` §3.1, which this document does not restate.

The document gives each rule with its reason, and the alternative it was chosen over where the
repository records one. Where a declaration of `:xdl-eval` holds the details of a rule, the document
names it. Where the code does not meet a rule today, the section says so and names the `TODO` that
marks the work.

## 1. Terms

### 1.1 The two names of a root

A root has a declared name, the last segment of its qname, such as `JavaLibrary`. It also has a
block name, the name written at the head of a top-level body, such as `javaLib`
(`ResolvedRoot.blockName`). An extension has the same two names. A record and a trait have only a
declared name.

A block name is not qualified by a package. Two roots of two packages can declare one block name,
and so can two roots of one package or two roots in no package. The registry build rejects a
duplicate qname, not a duplicate block name.

### 1.2 A shared block name

A shared block name is a block name that several roots declare. This document uses no other term for
it.

A shared block name is not called poisoned, since poison is a term of the composition of defaults
(`docs/specs/composable-defaults-spec.md` §2). There, a cell is poisoned when its contributors
disagree on a value. The cell is an error only where an evaluation reaches it, and a value written
in a configuration dissolves a scalar poison. A shared block name is a fact of the schemas and
not a conflict of values. No value of a configuration resolves it, and only another spelling of the
head avoids its error (§4.2). A term keeps the meaning of the spec that defines it
(`contributing/code-comments.md`, rule 16.1), so the word stays with the composition of defaults.

### 1.3 A qualified block name

The qualified block name of a root is its package and its block name, joined by a dot. For example,
the root `a.App` with the block name `app` has the qualified block name `a.app`. A root has one when
its package is not empty and declares the block name once (`BlockNames.spellingOf`). A root in no
package has none. Neither has a root that shares its block name with another root of its package.

A qualified block name writes the package in full. The head `a.b.deep` names the root `a.b.Deep`
with the block name `deep`, and the head `b.deep` does not.

## 2. The top-level namespace

### 2.1 A top-level body names a root by its block name

The head of a top-level body names a root by its block name, bare or qualified
(`SchemaRegistry.rootsAtTopLevel`). A bare head `app` names every root that declares the block name
`app`. A qualified head `a.app` names those of them that the package `a` declares. A head that names
one root selects it. The definition then carries the bare block name, whatever is written in the
head, and so does the header of its dump, such as `app (root App)`.

A top-level head never names a declared qname. The head `a.JavaLibrary` is an error at the top
level. Its message suggests the qualified block name of that root, when the root has one (§5.2). A
rule head reads the other namespace. There, `a.JavaLibrary` names the root and `a.javaLib` names
nothing (`docs/specs/defaults-as-typed-data.md` §3.1). A compound head, such as `A & B`, names no
root at the top level.

The qualified form is accepted whether the block name is shared or not. It is the spelling that
reaches a root whose block name another root also declares. The alternative refused every qualified
head at the top level. It lost because a shared block name then had no spelling there.

`EvaluatorImpl.evaluate` reads the head, by `bareTopLevelRoot` for a bare head and by
`qualifiedTopLevelRoot` for a qualified one.

The range of a qualified top-level head is its last segment, which spells the block name, as for a
rule head (`docs/specs/defaults-as-typed-data.md` §3.1). Find-references reports that segment, and a
rename of the block name rewrites it and keeps the package qualifier. The record of the definition
carries the range (`EffectiveRecord.nameLoc` in `:xdl-eval`), and so does the head that the language
server reads on the text (`NamedElement.BodyName` in `:xdl-lsp`).

### 2.2 The preset table

A bare head that names no root is looked up in the table of presets. A shared block name names
roots, so the error of §4.2 is reported and the table is not consulted. What this means for a preset
of the same name, and for a qualified head, is in `docs/specs/presets-spec.md` §6.1.

### 2.3 Every declarer is kept

The registry build accepts several roots of one block name, and keeps all of them in declaration
order (`RegistryBuilder.build`, step 12). Each declarer stays a scope like any other root. It
carries its traits, it is extensible unless it is closed, and a `for` clause can name it. Its
declared qname names it (`SchemaRegistry.resolveRootByQName`), and the catalog lists it
(`SchemaRegistry.allRoots`).

Packages let separate libraries declare roots that do not conflict (`README.md`, "Packages"). A
block name is not qualified, so two packages can each declare a root with the same one. Both roots
stay usable, and only the bare block name no longer selects one of them (§6.1).

The alternative was a table with one root for each block name. It kept the last declarer and dropped
the others from every read by block name. Each dropped root was still a scope, but no top-level head
reached it.

## 3. The reads of the registry

`SchemaRegistry` has four reads of a block name, each the answer to one question:

- `rootsWithBlockName(r)`: every root that declares `r`, in declaration order. It is the test of
  whether `r` is a root block name. A shared block name is one, so it shadows a preset of the same
  name (§2.2).
- `resolveRoot(r)`: the only root that declares `r`, or null when none does or several do. So a null
  does not say that `r` is not a block name.
- `rootsAtTopLevel(parts)`: the roots that a top-level head written as `parts` names (§2.1).
  `rootAtTopLevel(text)` reads a head held as text, and returns its only root or null.
- `qualifiedBlockNameOf(t)`: the qualified block name of the root `t`, or null when it has none
  (§1.3). It is computed at each call.

For a block name that only one root declares, the first three reads give that root. A caller that
read a null of `resolveRoot` as an unknown block name would invoke a preset that a shared block name
shadows.

## 4. The diagnostics of a shared block name

### 4.1 The warning of the registry build

The registry build reports a warning at each declarer of a shared block name, located at its block
name (`BlockNames.sharedBlockNameWarnings`). Each of these warnings holds the same sentence. It
names every declarer with its site, ordered by document and then by offset. It then says how a
top-level body reaches each of them. An example:

```
roots 'a.App' (at a.xdls:3:3) and 'b.App' (at b.xdls:3:3) both declare block name 'app'; a top-level body must write it qualified, as 'a.app' or 'b.app'
```

It is a warning and not an error, since the schemas are valid (§2.3). Its code is
`W-ROOT-BLOCK-NAME-SHARED`, the only code of a warning of the registry build
(`DiagnosticCodes.W_ROOT_BLOCK_NAME_SHARED`). With the code, a caller picks out the warnings of the
roots that it declares. The advice of the warning names a top-level body, the only position that
names a root only by its block name (§6.1). A program that reports no warning of a registry build
still reports the error of §4.2 where the block name is written in a configuration.

### 4.2 The error at a top-level head

A top-level head that names several roots is a C-class error, an error of the evaluation
(`docs/specs/defaults-as-typed-data.md` §0). It is located at the whole head
(`BlockNames.ambiguousHead`). The evaluation then returns no definition. A bare head names every
declarer of its block name. A qualified head names several roots only when its package declares the
block name more than once. The error then names only the roots of that package.

The error names each candidate with its site, in the order of the sites, and ends with the ways to
reach them (§4.3). An example:

```
ambiguous block name 'app': 'a.App' (at a.xdls:3:3) and 'b.App' (at b.xdls:3:3) both declare this block name; qualify it as 'a.app' or 'b.app'
```

When at least one candidate has a qualified block name, the error carries the code
`C-AMBIGUOUS-TARGET`. Its `DiagnosticData.Suggestions` then holds those qualified block names,
sorted. A fix writes one of them in place of the head, and the head then resolves. When no candidate
has one, the error has no code and no payload.

A rule head that names several declarations carries the same code, with declared qnames as its
suggestions (`docs/specs/defaults-as-typed-data.md` §3.1). The code is not `C-DID-YOU-MEAN`, since
every candidate is a name that the head matches. The author chooses among them, and is not corrected
(`DiagnosticCodes.C_AMBIGUOUS_TARGET`).

### 4.3 The ways out

Only a package separates two declarers, and a rename in one package changes nothing in another. The
end of the error and of the warning is built from two kinds of candidates (`BlockNames`):

- the candidates that have a qualified block name. The message offers these names after "qualify it
  as";
- the candidates that only a rename reaches. They are grouped by package, and the roots in no
  package form one group. The message gives a clause for each group.

The error ends in one of four ways:

- When every candidate has a qualified block name, it ends with "qualify it as 'a.app' or 'b.app'".
- When none has one and the candidates form one group, it ends with "they cannot be qualified apart,
  so one of them must be renamed".
- When none has one and the candidates form several groups, it ends with a clause for each group.
- Otherwise, it ends with the qualify clause, then a clause for each group.

The clause of a group in one package reads "'d.One' and 'd.Two' cannot be qualified apart, so
reaching them requires renaming one". The clause of the roots in no package asks for a rename of
each of them. Renaming one of them leaves the others sharing the block name with a root of a
package, and none of them can be qualified.

The warning ends in the same four ways, worded for a top-level body. Its qualify clause reads "a
top-level body must write it qualified, as …". Its advice for one group adds "before a top-level
body can use it". With several groups and no qualified block name, "a top-level body can reach none
of them" comes before the clauses. The scenarios of
`libs/eval/src/jvmTest/resources/eval-scenarios/root-block-names.yaml` assert every case.

### 4.4 The rename advice for a group of three or more

A group that no qualification separates needs a rename of each of its members but one. Such a group
is the members of one package, or the roots in no package when no root of a package declares the
block name. After one rename, the other members of a group of three still share the block name, and
they still cannot be qualified apart. The roots in no package beside a root of a package each need a
rename of their own (§4.3).

The code does not meet this today for a group of three or more. Its message asks for one rename, as
for a pair: "one of them must be renamed" and "reaching them requires renaming one". The `TODO`s of
`BlockNames.ambiguousHead`, `BlockNames.sharedBlockNameWarnings` and `BlockNames.renameClauses`
state the work.

## 5. Suggestions at a top-level head

### 5.1 A bare head

A bare head that names no root and no preset is the error `'<head>' is not a valid root`. It ends
with a "did you mean" when a candidate is close to the head (`DidYouMean`). The candidates are the
block names that only one root declares, and the names of the presets that a top-level body may
invoke (`docs/specs/presets-spec.md` §6.1). A shared block name is not a candidate, since writing it
gives the error of §4.2.

The code does not meet this today when a preset has the name of a shared block name. The shared
block name shadows the preset, which is never invoked (§2.2). But the names of the presets that
`bareTopLevelRoot` in `EvaluatorImpl.kt` adds to the candidates include it, so the message can
suggest the shared block name. The `TODO` in `bareTopLevelRoot` marks the work.

### 5.2 A qualified head

A qualified head that names no root gets its suggestions in one of two ways. The error is located at
the whole head, so that a fix replaces all of it (`qualifiedTopLevelRoot` in `EvaluatorImpl.kt`):

- When the head is the declared qname of a root, such as `a.JavaLibrary`, the author named the right
  root in the wrong namespace. The message gives the reason. It suggests the qualified block name of
  that root when it has one:

  ```
  'a.JavaLibrary' is not a valid root; a top-level body names a root by its block name; did you mean 'a.javaLib'?
  ```

  A rule head has the mirror of this message (`docs/specs/defaults-as-typed-data.md` §3.1).
- Otherwise, the last segment of the head is scored against block names. They are the block names of
  the roots of the written package that have a qualified block name. Each candidate gets the package
  back. A qualified reference of a schema is scored the same way (`docs/specs/schema-registry.md`
  §5.2).

A compound head is not a misspelling of a root, and gets no suggestion.

When the message has a candidate, the error carries the code `C-DID-YOU-MEAN` and the candidates as
its `DiagnosticData.Suggestions`. Otherwise it has no code.

## 6. Where a shared block name is read

### 6.1 The positions

A top-level head is the only position that names a root only by its block name (§2.1). There, a
shared block name written bare selects none of its declarers (§4.2). The other reads of a block name
are these:

- A rule head of one bare segment that is a shared block name matches every declarer. It is then
  the ordinary ambiguity of a rule head, and a rule head names each declarer by its declared qname.
  A qualified rule head names a declared qname and never a block name
  (`docs/specs/defaults-as-typed-data.md` §3.1).
- A shared block name is a schema name. So it shadows a preset of the same name, at the top level
  and at a rule head (`docs/specs/presets-spec.md` §6.1).
- The quotation slots of a host document are found under its head, read as the top level reads a
  block name (`SchemaRegistry.defaultRuleProperty` and `SchemaRegistry.presetRuleProperty`). So a
  host headed by a shared bare block name contributes no rule, and a host headed by its qualified
  block name keeps its rules. A caller that knows the host of a document from its role passes the
  host, and the head is then not read.
- A doc reference such as `[root:app]` that names a shared block name is ambiguous, and its message
  names each declarer (`docs/specs/xdls-doc-references.md` §3).
- The candidates of a rule head leave out a shared block name
  (`SchemaRegistry.knownRuleHeadNames` and `SchemaRegistry.knownConcreteRuleHeadNames`). So do the
  block names among the candidates of §5.1. A tool that offers names at a head follows the same
  rule, and never offers a shared block name bare.

The code does not meet the last item today at the head of a named rule. The did-you-mean of a head
that names nothing there adds the names of the presets that the composition of the table has
composed before the rule's name, and a preset that a shared block name shadows is among them. The
message can then suggest the shared block name, which gives the ambiguity of a rule head.
`widenWithTableNames` in `DefaultsEntryResolver` marks it with a `TODO`. The top level has the same
deviation (§5.1).

A declarer of a shared block name is read by its declared qname, and as a scope, as any other root
is (§2.3).

### 6.2 The scope key of a rule

A defaults rule carries the key of its scope, and its label names that scope (`ScopeKey`,
`renderScopeLabel`). Each declarer of a shared block name is a scope of its own (§2.3). So a rule
headed by one of them has a key of its own.

The code does not meet this today. A root is keyed by its block name, and labeled
`root <block name>`, so the keys of two roots that share a block name are equal. A tool that finds
the references of the rule head of one root then also returns the head and the instances of the
other root. The `TODO` of `ScopeKey` states the work.

## 7. The label of a trait intersection

A message or a dump labels the scope of a rule (`renderScopeLabel`). A trait intersection is labeled
`trait A & B`, with its members in the order in which they are written in the head (`TraitMembers`).
Each member is written by its simple name. A member is qualified only where another member of the
same label has its simple name. So the head `a.Dup & b.Dup` is labeled `trait a.Dup & b.Dup`, and
the head `a.Dup & Named` is labeled `trait Dup & Named`.

A reader knows a trait by its simple name, so a label with no such collision keeps the simple names.
With two members of one simple name, `trait Dup & Dup` would name neither of them.

The key of a trait-headed rule is built from the resolved qnames of the components of its head, not
from the written text. So `a.Dup & Named` and `Dup & Named`, when both resolve to the same traits,
have one key and one label. Two keys are equal when they name the same set of traits, since `&` is
commutative (`ScopeKey.Trait`). The heads `A & B` and `B & A` are then one key, and each of them is
labeled in its written order.
