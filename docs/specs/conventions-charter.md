# The conventions charter (spec)

Status: normative, implemented. This document describes `:xdl-conventions` (`libs/conventions`): why the
module exists, what it admits, and what each member binds together. The code is the rule and this
document is its prose statement. Where the two disagree, the module wins and this document is the
bug.

## 1. What a convention is

A convention is a rule that two pieces of code must compute identically, with no call between them.
The two pieces are built at different times. They ship in different artifacts. They load in
different processes. The only thing binding them is that they must produce the same answer. Written
twice, the rule can change on one side only, and nothing reports the difference. Written once in a
module both depend on, there is no second text to differ, and a change reaches both at their next
build.

That is the admission test of `:xdl-conventions`. A member is a pure function or constant that layers
built apart must compute identically, with a law test. Pure means no I/O, no AST or registry type,
and no state. A law test states the property the consumers depend on, and checks it over generated
inputs where the member is a function. The tests of the module are `JavaNamesSpec`,
`JavaClassNamesSpec` (a second class in `JavaNamesSpec.kt`) and `UnionBranchLabelsSpec`.

Three layers compute conventions today. The plugin build is the `xdlCodegen` task of
gradle/gradle's `xdl-plugins`, which runs in the plugin author's build. The Gradle daemon is a consuming
build's daemon, which runs `xdl-runtime` from the distribution. The language server is `:xdl-lsp`,
a process of its own, started by an editor or by `xdl-lsp-client`. A convention is a rule two or
more of these must agree on.

## 2. Why the module has no dependencies

The module has no production dependency, not even `:xdl-text`, but the compile-only `:xdl-annotations`
that `xdl.published-library` adds to every published module, a module with no dependency itself.
Every layer that computes a convention must be able to depend on the module. A module that depended
on `:xdl-schema`, `:xdl-eval` or an integration type could not be reached by every such layer. `:xdl-lsp`
depends on no project of gradle/gradle, so a rule the language server and the plugin build share
cannot live in a Gradle integration module. The zero-dependency rule also keeps the
admission test honest. A rule that needs an AST, a registry or a file system is not a convention
(§5).

The module is multiplatform, with a `jvm` and a `js` target, so the portable core under `lsp/` can
reach it. Every consumer today is plain JVM.

A module that computes a convention declares `:xdl-conventions` as its own dependency. The build script
of `xdl-plugins` does so, though `xdl-runtime` brings the module to its runtime classpath
too. `xdl-runtime` declares the module as `implementation`, which a consumer's compile classpath
does not carry, so the direct declaration is what lets the generator compile against `JavaNames`.

## 3. The members

### 3.1 `JavaNames.javaName`: the xdl to Java identifier escape

The rule: the Java identifier for an xdl name is the name itself, or the name with `_` appended. The
suffix is appended when the name is in `JavaNames.RESERVED` or already ends with `_`. Escaping a
name that already ends with `_` makes the function injective, so no layer checks for a collision.
The reserved set and the reasons for each of its families are in the doc comments of `JavaNames`.
Where the generated code applies the escape, and where it keeps the schema name, is
`docs/specs/generated-java-names.md` §2.

Three layers compute it. `JavaGenerator` in `xdl-plugins` spells a facade's type name, its
file name and its accessors at the plugin build, and the rest of the generator spells type
references, javadoc links and enum constants with it. `ReflectiveFacadeBinder` in `xdl-runtime`
resolves an evaluated node's `QName` to its facade class in the Gradle daemon. Its `facadeFqn` is
the package verbatim and the escaped simple name, which it hands to `Class.forName`.
`AddReactionAction` in `:xdl-lsp` writes the facade's name into the `Reaction<Facade, Context>`
boilerplate of a new Java class, in the language server. No manifest maps a `QName` to a class,
because the three compute one function.

A difference between the layers would be a facade class the binder does not find. The binder would
return no facade for the node, and no reaction bound to that facade would fire; for a root or an
extension the dispatcher would report the point as an unhandled activation. The Java class the
language server writes would name a type the generator did not emit, and would not compile.

`JavaNames.isLegalPackageSegment` is beside the escape because a package is validated and never
escaped. A segment is legal when it is an ASCII Java identifier that is not a keyword, a literal or
`_`. The generator applies it to every source-set schema's `package` and to the package of every
type a facade references, and `classRefProblem` (§3.2) applies it to every segment of a class
reference.

### 3.2 `JavaNames.classRefProblem`: the `ClassRef` grammar and its sentence

The rule: a `ClassRef` payload is the text of the `Symbol` after its `:`. It is legal when it is a
non-empty, `.`-separated sequence of ASCII Java identifiers and no segment is a keyword, a literal
or `_`. The last segment must also not be a restricted type identifier (`var`, `yield`, `record`,
`sealed`, `permits`). A `-` is refused, being in no Java identifier. A `$` is refused because it
spells a binary name (`Outer$Inner`, JLS 13.1) and not a canonical one. The
function returns null for a legal name and the whole sentence of the diagnostic otherwise. The
fragment that names the first offending segment is `internal`, so no caller can word a sentence of
its own around it. The reasons for applying javac's rule here, and not the one-set rule of §3.1,
are in the doc comment of `classRefProblem`.

Two layers compute it. `Codegen.classRefErrors` in `xdl-plugins` checks the
`implementationClass` slot and every `reactions` element of a plugin descriptor at the plugin build.
`PluginAuthoring.classRefProblems` in `:xdl-lsp` checks the same two slots while the descriptor is
typed, in the language server. Both hold the same `SymbolValue` and add only its range to the
sentence. `ReactionBindingSpec` in `:xdl-lsp` also checks that the reference `AddReactionAction`
writes passes the grammar.

A difference between the layers would be a reference the editor accepts and the build refuses, or
the reverse. A difference in the sentence alone would be two wordings of one diagnostic, with
nothing in the repository to report it. The sentence is a member for that reason, not only the
grammar.

### 3.3 `UnionBranchLabels`: the labels of a union's container branches

The rule: a union's list branch has the label `[]` and its map branch the label `[:]`, xdl's
empty-list and empty-map literals, with no element type. Why the label is the shape alone is
`docs/specs/union-branches.md` §4. The label vocabulary of every branch kind is the contract of
`ConfigurationNode.resolvedBranch()` in `xdl-api`.

Two layers compute it. `JavaGenerator` in `xdl-plugins` writes the label as the `case` label
of a generated union facade's `from` at the plugin build, from `Shape`, and reads it again in
`registryBranchLabel` to join the resolved branches onto the written ones.
`EffectiveValueNode.resolvedBranch()` in `xdl-runtime` returns it from the resolved type of an
evaluated value in the Gradle daemon. The other arms of both functions are a record's simple name, a
primitive kind's name and a refinement's alias name. Those arms read the same `:xdl-eval` type on both
sides and are a copy, not a shared function, since `:xdl-eval`'s types cannot enter this module. The law
for the primitive names is in §4.

A difference between the layers would be an arm of the generated `switch` that is never taken. The
`default` arm of that `switch` throws an `IllegalStateException`, so every list or map value of the
union would fail at dispatch. `UnionBranchLabelsSpec` checks that the two labels differ and that
neither is shaped like a Java identifier. The label of every named or primitive branch is one, so a
container label never equals a named one.

`DocReferenceScanner.LIST_SHAPE` and `MAP_SHAPE` in `:xdl-text` spell the same two strings, for the doc
reference syntax `[U.[]]` and `[U.[:]]` of `xdls-doc-references.md` §7.11. They stay separate. The
two are different facts with one spelling, and `:xdl-text` has no dependencies by charter, so it cannot
reach this module. `DocJavaReferenceSpec` in `xdl-plugins`, a module that depends on both,
checks that the two pairs are equal.

## 4. Non-members, for calibration

- The preset visibility check of `presets-spec.md` §15.1. `Codegen` in `xdl-plugins` and
  `PluginAuthoring` in `:xdl-lsp` both compute it, at the plugin build and in the language server.
  The check takes a `SchemaRegistry`, so it fails the zero-dependency rule. Its home is
  `presetVisibilityViolations` in `:xdl-defaults`, a module both layers already depend on, and both
  call it.
- The name set of the two `PrimitiveKind` enums, `xdl.schema.ast.PrimitiveKind` and
  `xdl.eval.PrimitiveKind`. Three layers, the plugin build, the Gradle daemon and the language
  server, spell a primitive branch's label off one or the other. The law is an agreement between
  two type declarations, and a dependency-free module can import neither. It is stated at
  `xdl.schema.ast.PrimitiveKind`, and `PrimitiveKindNamesSpec` in `:xdl-eval` checks it
  (`docs/specs/union-branches.md` §5).
- `EnumConstantNames` and `MintedNames` in `xdl-plugins`. The enum constant mapping of a
  `Symbol` set refinement and the `$`-suffixed names a generated body declares are spelled by the
  generator alone. The binder resolves a facade by its class and never names a constant or a
  variable. A rule with one computing layer belongs to that layer.
- A helper shared by two modules where one depends on the other. That is an ordinary dependency
  edge, and the helper lives in the module below.
- The doc reference shapes of `DocReferenceScanner` (§3.3). They spell a syntax, not a dispatch
  label, and the module that holds them cannot depend on this one.

## 5. How the module grows

The module grows only when a second convention meets the test of §1. It is not a home for shared
utilities. A helper with one caller belongs with its caller. A rule that needs an AST, a registry or
a file system is not a convention, whatever the number of its callers. A new member brings a law
test with it. Its doc comment names the layers that compute it, as the doc comments of `JavaNames`
and `UnionBranchLabels` name theirs.
