# The schema registry and its build (spec)

Status: normative, implemented, with the deviations that §2, step 6, and §6.4 state, and the open
question of §6.5.

This document specifies the build of a schema registry. `SchemaRegistry.build`, in the module
`:xdl-eval` (`libs/eval`), reads a set of schemas and returns their registry. The registry is the
symbol table that an evaluation of a configuration reads. The document states what the build checks
and in which order, and how it reports a mistake. It states how a name resolves, and what the build
suggests when a name does not. It states what the registry guarantees to the evaluations that read
it. The schema language is specified in the root `README.md`.

The document gives each rule with its reason, and the alternative that lost where the repository
records one. Where a declaration holds the details of a rule, the document names it and does not
restate them. Four topics of the build have specs of their own:

- the roots that share a block name, in `docs/specs/root-block-names.md`;
- the branches of a union, in `docs/specs/union-branches.md`;
- the targets of an extension and the closed declarations, in `docs/specs/extension-targets.md`;
- the key types of a map, in `docs/specs/map-key-types.md`.

The classes of diagnostics are those of `docs/specs/defaults-as-typed-data.md` §0. An R-class error
is an error of the registry build. A C-class error is an error of an evaluation, or of the build of
a defaults environment. A W-class diagnostic is a warning. A diagnostic is located by the document,
the offset and the end of the text at fault (`EvalError`, `RegistryWarning`).

## 1. The build

### 1.1 Its input and its result

`SchemaRegistry.build` takes the sources of a set of schemas, each with its document name.
`SchemaRegistry.buildFromParsed` takes their ASTs, parsed already by `ParsedNamedSchema.parse`. For
one set of schemas, the two return equal registries. A parse shares no state, so a caller can parse
the schemas on several threads and then build from their ASTs.

The result is a `RegistryBuildResult`. `Built` holds the registry, whose `warnings()` are the
W-class warnings of the build. `Errors` holds one R-class error (§3). Both hold the source map of
each schema read, by document name. A source map turns the offset of a diagnostic into a line and a
column (`EvalErrorFormatter`).

### 1.2 Every declaration, used or not

The build resolves every declaration of the set, whether or not a property names it. A mistake in a
declaration that no property uses is an error of the build too. A set of schemas then builds only
when all of it is valid, and not only the part that one configuration reaches. The exception is a
transparent alias whose type holds `default` outside a quotation slot, such as
`type X = [[default]]`. It builds when no property uses it (§2, step 5).

An alias that no property names is read only through `SchemaRegistry.typeAliases`. A reader of
every union alias reads it there, such as a generator of one type for each. A mistake in such an
alias would reach that reader if the build did not check it, as `docs/specs/union-branches.md` §3.1
says of a union branch of type `default`.

### 1.3 What the build does not do

The build reads no configuration, and reports no C-class error. It does not resolve the references
of a `///` comment, whose mistakes are warnings and never fail a build
(`docs/specs/xdls-doc-references.md` §4). It does not read a defaults rule, since the rules are
values of a configuration (`docs/specs/defaults-as-typed-data.md` §4.2).

## 2. The steps of the build

`RegistryBuilder.build` runs the steps below in this order, under these numbers. A step reads what
the steps before it built. Within a step, the build reads the schemas in input order, and the
declarations of a schema in their order in the text. Steps 5, 6, 9 and 10 say where they read
in another order. Each check of a step is an R-class error unless the step says otherwise.

1. Parsing. Each source is parsed by the parser of `:xdl-schema`. A source that does not parse is an
   error, the syntax error of its parse. A build from ASTs has nothing to parse.
2. Imports. A second import of a package in one file is a warning (§4.2). Then each import must
   name a package that a schema of the set declares.
3. Declarations. No two declarations of the set have one qualified name, whatever their kinds. The
   error is at the second declaration, and names the first.
4. Stubs. The build constructs each record and each trait with no properties yet. A type of a
   later step can then name one, its own declaration included. This step checks nothing.
5. Type aliases. Each alias is resolved in declaration order. An alias that another alias names is
   resolved when it is first named. A cycle of aliases is an error. The type written in an alias is
   checked as the type of a property is in step 6, except the shape of a quotation slot.
6. The properties of the traits, then of the records. Two properties of one body may not share a
   name. Each property has a type, and each type is checked:
   - each name in it resolves (§4.1), to a declaration of a kind its position accepts;
   - the branches of a union are distinct, and none holds `default`
     (`docs/specs/union-branches.md` §2 and §3.1);
   - a refinement grounds to a primitive, and its predicate fits that primitive (root `README.md`,
     "Refinement Types"). A range is not empty, and a pattern compiles and passes the lint of §6.
     The code checks only an `Int` range today, and the `TODO` in `resolveRangeMembershipPredicate`
     marks the work for a `Float` range;
   - the key of a map is a primitive or a refinement of one (`docs/specs/map-key-types.md` §1);
   - the type holds `default` only as a quotation slot, `[default]` or `[String: default]`.

   A default literal has the kind of its type, and satisfies its refinement. The `with` clause of a
   record names only traits. The record's own properties and those of its traits have distinct
   names. A record carries no quotation slot (root `README.md`, "The `[default]` Property And
   Defaults Rules").
7. Roots. Each root is checked as a record is, except that it may carry a quotation slot.
8. Extensions. The `for` clause of each extension is resolved (`docs/specs/extension-targets.md`
   §2). Then the extension is checked as a record is.
9. Applicability. Each extension is bound to the scopes it applies to
   (`docs/specs/extension-targets.md` §3.1 and §3.2). Its block name is then checked against the
   properties of each of those scopes (§3.4). The scopes are read in registry order, the roots,
   then the records, then the extensions.
10. Collisions of extension block names. Two extensions that apply to one scope and declare one
    block name are a warning (`docs/specs/extension-targets.md` §3.4). The scopes are read in the
    order of step 9.
11. Extensions by block name. The build indexes the extensions by block name. This step checks
    nothing.
12. Shared root block names. Each root of a block name that several roots declare gets a warning
    (`docs/specs/root-block-names.md` §4.1).

`resolveRefinedType` and the predicate resolution after it give the predicates that a refinement
admits on each primitive. A refinement of a refinement is an error. `checkNoDefaultRuleCarrier`
holds the placement of a quotation slot. The reason a union branch has a check of its own is in
`docs/specs/union-branches.md` §3.1.

## 3. One error per build

### 3.1 The first error stops the build

The build stops at its first error, and `Errors` holds only that error (`RegistryBuilder.setError`).
A mistake in a schema tends to cascade. For example, a record that does not resolve would make an
error of each property that names it. The first error is then the most useful one to read. The
build follows the parser of `:xdl-schema` in this, which reports one error too.

The alternative is to collect every error of the set, as an evaluation collects every C-class error
of a configuration. It was not taken, because of the cascade.

### 3.2 Which error is reported

When a set of schemas has several mistakes, the order of §2 decides which one is reported. It is
the first mistake of the first step that meets one, and in that step, of the first declaration
that the step reads. For example, an error in an alias is reported before an error in a property of
a record declared above the alias. An error in a record is reported before an error in a root.

Within a declaration, the build reads its parts in a fixed order. In a record or a root, it first
compares the names of its properties. Then it checks the type and the default of each property in
order. Then it resolves its `with` clause, and compares the names of the properties its traits
bring. An extension reads its `for` clause and its `with` clause before its properties. A union
resolves every branch before it compares two of them. So a branch that does not resolve is reported
before a collision between two other branches.

### 3.3 A failed build reports no warning

`Errors` carries no warning. A warning that an earlier step collected is dropped with the registry.
A set of schemas whose build fails then reports one diagnostic, its error.

## 4. Names

### 4.1 The resolution of a reference

A name in a schema resolves by the rule of the root `README.md`, "Packages", which
`lookupQNameWithContext` in `RegistryBuilder` implements.

Declarations of every kind share one namespace in a package (root `README.md`, "Packages"), as
step 3 requires (`existsAsAnyKind`). The lookup reads that namespace, whatever the position of the
reference. The position then accepts the kind it finds, or reports an error that names the kind,
as `resolveTypeRef` does at a property type. A kind that a position does not accept
still hides an imported declaration of the same name, and still makes a name ambiguous. The cases
of an extension's declared name are in `docs/specs/extension-targets.md` §2.2. A module that
resolves a schema reference without the registry applies the same rule to the same names. It then
names the declaration that the registry resolved.

At a type position, a bare `default` is the builtin quotation type, and is not looked up
(`resolveTypeRef`). A qualified `p.default` there names a declaration of that name in the package
`p`. A `with` clause and a `for` clause look up a bare `default` as any other name, so it names a
declaration called `default` when one is in scope.

The index of `xdl-plugins` looks up a bare `default` at a type position too
(`TypeRendering.Context.resolve`). The generator tests a property for a quotation slot before it
resolves the slot's type (`isDefaultsSlot` in `JavaGenerator.kt`). Only a slot typed through a
transparent alias reaches the difference, and that slot is a defect of its own (the `TODO` at
`isDefaultsSlot`). Whether the index should read a bare `default` as the registry does is open.

### 4.2 Imports

An import must name a package that a schema of the set declares, and no import can name the empty
package (root `README.md`, "Packages"). The error is at the first import that names no such
package.

A second import of a package in one file is a W-class warning, which names the first import. The
imports of a file are a set, so the second import changes nothing that resolves. The build reads
each imported package once, and a package imported twice does not make its names ambiguous.

It is a warning and not an error, since the build stops at its first error (§3.1). An error would
leave no configuration of the set evaluable, because of one redundant line
(`collectDuplicateImportWarnings`).

## 5. Suggestions

### 5.1 The closeness of a name

A diagnostic of an unknown name may end in a suggestion, a "did you mean" suffix, such as
`; did you mean 'Component'?`. `DidYouMean.suggestNames` gives the names to suggest, for the
registry build, for an evaluation, for the resolution of a defaults rule and for a `///` reference.
Its caller gives the candidates, the names that could stand at the position of the unknown name.

A candidate is close when its distance from the unknown name is 1 or 2. The distance is the
restricted Damerau-Levenshtein distance, also called the optimal string alignment distance. A
candidate is close too when one of the two names is a prefix of the other, and both have 4
characters at least. So `javaLib` is close to `javaLibrary`, whose distance from it is 4.

The close candidates are sorted by distance, a prefix match first, and then by name. When more than
three are close, the diagnostic suggests none of them, and not the first three. A candidate equal to
the unknown name is not suggested. `DidYouMean.formatSuffix` writes the suffix, for one name and for
several.

A diagnostic that suggests carries the names in its payload too, so that a quick fix reads them
there and not in the message (`DiagnosticData`).

### 5.2 The candidates of an unresolved reference

A reference that resolves to nothing is an R-class error, `unresolved reference`. Its candidates are
the declarations of the kinds that its position accepts. The build then suggests no declaration of
a kind that the position rejects. `RefPosition` and `suggestionsFor` in `RegistryBuilder` hold
them:

| Position | Kinds of the candidates |
|---|---|
| a `with` clause | traits, a closed trait included |
| the `for` clause of an extension | traits, roots, records and extensions, none of them closed |
| a type, such as a property type or a union branch | records and type aliases |
| the base of a refinement | type aliases |
| the key of a map | type aliases |

A `with` clause offers a closed trait, since `record R with ClosedTrait` is legal. A `for` clause
offers no type alias and no closed declaration, since it refuses both
(`docs/specs/extension-targets.md` §2.1 and §4.2). The base of a refinement and the key of a map
ground to a primitive. A primitive type is a keyword and not a name, so a name grounds to one only
through an alias. The two positions are declared apart, although they offer the same kinds, so that
a change to one does not change the other.

A simple name draws the candidates of its own package and of the packages its file imports. It
draws only those whose simple name resolves, so a name that two imports declare and its own package
does not is not suggested. The name may resolve to another declaration than the candidate, one of
its own package that hides it (§4.1). For example, a trait `Foo` of the file's package hides an
imported record `Foo`. A misspelling at a property type then suggests `Foo`, which names the trait
and is an error. The code does not meet the rule of this section there today; the `TODO` of
`suggestionsFor` in `RegistryBuilder.kt` marks it. A qualified name draws the candidates of the package it names, and each suggestion
is written qualified with that package.

The candidates are compared by their simple names. A qualified name would add the same package
prefix to every candidate. A name too short for a prefix match would then reach the minimum length
of one.

The candidates of a qualified name come only from the package it names, so a wrong package gets no
suggestion. A name of another package would be the suggestion of an import, which a fix reads from
the unresolved name and not from the suggestions.

The error carries the code `R-UNRESOLVED-REFERENCE` and the payload
`DiagnosticData.UnresolvedReference`, which holds the name as written and the suggestions. It is
not a `Suggestions` payload, since one diagnostic serves two fixes. One adds an import, from the
name, and the other replaces the name with a suggestion.

The build computes the candidates only after an error. It scans every declaration then, and an
evaluation never does.

### 5.3 A default that violates its refinement

A default of the schema that violates its refinement is an R-class error, which may suggest a value
(`RefinementChecker.suggestionNames`):

- a range on the value suggests its nearest bound. A range on the length suggests nothing, since
  the fix replaces the string and not its length;
- a set suggests its closest members, by the closeness of §5.1.

An error that suggests a value carries the code `C-DID-YOU-MEAN` and a `Suggestions` payload, as
the same violation in a configuration does. One code serves every class of error whose fix replaces
the text at fault (`DiagnosticCodes.C_DID_YOU_MEAN`).

## 6. The pattern of a `matches` refinement

### 6.1 Compiled at the build

The build compiles the pattern of each `matches` predicate with the regular expressions of the
platform, `java.util.regex` on the JVM and `RegExp` on JS. A pattern that does not compile is an
error at its string literal. The error holds the description of the platform, which differs between
the two. The predicate keeps the compiled pattern (`ResolvedMatches.compiled`), and an evaluation
compiles none. A `matches` predicate holds when the pattern matches the whole string.

### 6.2 The lint against catastrophic backtracking

The evaluator matches a pattern of the schema against a string of the configuration, with no
timeout, on the thread of its caller. A pattern whose backtracking grows exponentially with the
input can then block that thread on a crafted string. So the build rejects a pattern of a shape
that can backtrack so, with an error at its string literal (`SafeRegexLint`). The lint rejects
three shapes:

- an unbounded quantifier inside the operand of another, as in `(a+)+`;
- an unbounded quantifier over a group with two branches that can start with the same character,
  as in `(a|ab)+`;
- an unbounded quantifier over a group that can match the empty string, as in `(a?)*`.

The lint reads the structure of the pattern, and errs toward rejection where it models the pattern.
It rejects some safe patterns, such as `(\.\w+)*`. It rejects a pattern nested deeper than it reads,
since it has not checked it. The doc of `SafeRegexLint` holds the details.

The lint runs at the build and never at an evaluation, so a schema is checked once. It gives the
same result on the JVM and on JS. So it rejects a shape that one platform matches fast. For example,
the JDK, from 17, matches `(a+)+` in polynomial time. V8, an engine of JS, takes a time exponential
in the length of the input.

### 6.3 The cap on the input of a match

A string longer than 8,192 characters violates a `matches` refinement, and is not matched
(`MAX_MATCH_INPUT_LENGTH`). The cap is a second defense, for a pattern that the lint accepts and
whose match still grows fast with the input. It costs one test of the length. A typical refined
string, such as an identifier, a version or a URL, is far shorter.

The cap applies to a value of a configuration and to a default of a schema alike. Its violation has
the message of any other violation of the refinement.

### 6.4 Where the code does not meet the rule today

The lint is to reject a pattern whose match can take a time exponential in the input. Two
constructs that the lint does not model let such a pattern pass today:

- An escape that it does not model, such as `\p{L}`, `\x61` or `\n`, reads as its letter. So
  `(\p{L}|a)+` and `(\x61|a)+` pass, and the first is exponential on V8. The `TODO`s of
  `parseEscape` and `parseClass` in `SafeRegexLint` state the work.
- An inline flag, such as `(?i)`, is skipped. So `(?i)(a|A)+` passes. The `TODO` of `parseGroup` in
  `SafeRegexLint` states the work.

The match of an accepted pattern is to end normally on any input up to the cap. Today `(a|b|c)*`
passes, and on JDK 17 its match against a string of 4,000 `a` overflows the stack of a thread of
the default size. The evaluator does not catch the `StackOverflowError`, which reaches its caller.
The `TODO` in the doc of `SafeRegexLint` states the work.

### 6.5 An open question: a polynomial pattern

The lint accepts a pattern whose match takes a time polynomial in the input, such as `a*a*a*b`,
which is cubic. Under the cap, the match of such a pattern against one string can still take
minutes. The doc of `MAX_MATCH_INPUT_LENGTH` gives the measurement. Whether the build rejects such
a pattern, and how, is an open question.

## 7. The registry after the build

### 7.1 Immutable after the build

Several configurations are validated and evaluated at once against one registry, such as the project
files of a Gradle build against the schemas of its settings plugins. After `build` returns `Built`, no
member of the registry changes its state, so several evaluations read one registry at once, with no
coordination. A shared registry needs no lock and no copy only when nothing changes it after the
build.

Declarations name each other and themselves, so the build constructs a record, a trait and an
extension before it can complete them. It fills `ResolvedRecord.properties` and
`ResolvedRecord.traits`, `ResolvedTrait.properties` and `ResolvedExtension.targetScopes` in later
steps. Their setters are internal to `:xdl-eval`, and the build sets each before it returns the
registry.

An evaluation adds no cache and no memo to the registry. The registry computes at its construction
the state that every evaluation would compute again (`SchemaRegistry`). Examples are the keys that
each scope accepts and the set of the self-referential records.

The four maps of the region "Defaults-rule namespace" of `SchemaRegistry` are built at their first
read. An evaluation reads them only to resolve a defaults rule or to report an unknown top-level
head. An evaluation that does neither does not build them. Each is built once, under a lock on
the JVM, and is a pure function of the registry. So every thread reads the same map, and the
contract holds.

A compiled pattern is shared by the evaluations too. On the JVM, a `Regex` is immutable, and creates
the state of a match at each call (`ResolvedMatches.compiled`).

`ConcurrentEvaluationSpec` checks the contract. It compares the results of parallel evaluations
with each other, and with those of a registry built apart. The second comparison fails on a change
that every thread makes alike, which the first does not see.
