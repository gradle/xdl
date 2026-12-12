# xdl-lsp-core

The portable core of the language server: the completion of both XDL languages, the semantic
tokens, the toggle and the continuation of line comments, the index of a set of parsed schemas,
and the hover text of a schema declaration and of a `///` doc reference. It is common code with a
`jvm` and a `js` target, so that the language server and the browser playground run one
implementation and give the same items and tokens. This README is for a maintainer of the language
server or of the playground. The design is in the doc comments of the module's declarations and in
the specs that the table below names.

Most of the public surface is in the package `xdl.lsp`, which the language server's module
`:xdl-lsp` declares too. The protocol types are in `xdl.lsp.protocol`, and the probes' scans of
raw text in `xdl.lsp.internal`.

Production dependencies: `:xdl-text`, `:xdl-schema`, `:xdl-data`, `:xdl-eval` and `:xdl-defaults` in the common code,
and LSP4J on the JVM, all `api` dependencies, and nothing else but the compile-only
`:xdl-annotations` of the `xdl.published-library` convention. LSP4J is the only third-party one.
What the module takes from each, and why each is `api`, are in the comments in `build.gradle.kts`.
The module is published as `org.gradle.xdl:xdl-lsp-core`, by the `xdl.published-library` convention.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/lsp/`. A private declaration of `Completions.kt` is named below with its
file.

| Fact | Home |
|---|---|
| The protocol types: expect classes whose JVM actuals are the LSP4J types of their names and whose JS actuals are Kotlin classes, why they declare accessor functions, and the property syntax over them | the file comment and the regions of `protocol/Protocol.kt`, and its actuals in `src/jvmMain/kotlin/xdl/lsp/protocol/` and `src/jsMain/kotlin/xdl/lsp/protocol/` |
| Why the module sets `-Xexpect-actual-classes` | the comment at the flag in `build.gradle.kts` |
| The completion position of a cursor in a `.xdl` document, read from the text, and the names that a body supplies | `CompletionContext` and `CompletionContext.probe` |
| The completion position read from the effective tree, where the probe classifies none | `EffectiveCompletionContext.from` |
| The completion position of a cursor in a `.xdls` document, and the order of the positions | `SchemaCompletionContext` and `SchemaCompletionContext.probe` |
| The items of each position, and why each item carries its documentation in the first response | `Completions.computeFor` and `Completions.computeForSchema`, and the doc comment of `Completions` |
| The slot that a value position completes | `Completions.ValueSlot` and `Completions.valueSlotAt` |
| The items at a value position, by the type of the value, with the typed head of a record branch | `ValuePositionCompletions` and its `needsTypedHead` |
| The op records of a list or a map | `OpRecordCompletions`; `docs/specs/composable-defaults-spec.md` §4 |
| The placeholder of a value in a snippet, by type | `ValueSnippets` |
| The item of a union-typed property, which defers its value to a second popup, and the clients that run the command | `deferValue` in `Completions.kt`, and `ClientCommands` |
| The snippets of the declarations of a schema | `SchemaSnippets` |
| The type names of a schema, and the import that the item of a type of another package adds | `typePositionItems` and `typeNameItem` in `Completions.kt`, and `SchemaEditContext` |
| An anonymous block that several record branches of a union accept: the merged items, and the properties that the branches agree on at a value | `mergedScopeItems`, `candidateRecords` and `agreedProperties` in `Completions.kt` |
| A dotted name typed at a head: what each position offers, the items of the package segments, and the span that an item replaces | `CompletionContext.QualifiedPartial`, `QualifiedContinuation`, and `qualifiedTopLevelCandidates` and `qualifiedValueCandidates` in `Completions.kt`; `docs/specs/defaults-as-typed-data.md` §3.1 and `docs/specs/root-block-names.md` §1.3 |
| A symbol literal typed at a value position, and the edit of every item there | `CompletionContext.ValuePosition.symbolPartial` and the comment at the `:` of a symbol in `CompletionContext.probe`, and `replacingSymbol` in `Completions.kt` |
| The head of a defaults rule, and the lookups that resolve it as `:xdl-defaults` does | `RuleHeads`; `docs/specs/defaults-as-typed-data.md` §3.1 |
| The items at the head of an ambient rule, of a named rule and of a compound head | `ruleHeadItems`, `presetRuleHeadItems` and `ruleHeadCompoundItems` in `Completions.kt`, and `RuleHeads.ruleHeadCompoundCandidates`; `docs/specs/presets-spec.md` §4 and §17.3, and `docs/specs/root-block-names.md` §6.1 |
| The body of a rule: the properties that its head targets, and the presets that it may reference | `ruleEntryBodyItems`, `ruleTargetPropertiesOf` and `RuleContext` in `Completions.kt`; `docs/specs/presets-spec.md` §14 |
| The order in which a head resolves, the schema names before the preset table | `bodyProperties` in `Completions.kt` and the functions that its doc comment names; `docs/specs/presets-spec.md` §6.1 |
| The presets that completion offers at each position, the live entries of a table, and the target of a preset that the other features read | `PresetItems` and `PresetItems.liveTarget`; `docs/specs/presets-spec.md` §6.1, §6.2 and §17.3 |
| The extensions that a body no longer offers, those that an invoked preset activates included | `activatedExtensionNames` in `Completions.kt` |
| The documentation of a property's item, and why the element type of a container gives none | `SchemaDecls.docsForPropertyItem` |
| The Markdown of the `///` docs in a hover or an item, and the policy that neutralizes their links, images and HTML | `formatHover`, `joinDocs`, `applyDocs` and `applyDoc` in `Docs.kt`, and `sanitizeDocMarkdown`; `docs/specs/xdls-doc-references.md` §5 |
| The readings of a schema declaration that the features share: where a property is declared, the trait that supplies it, its owner and its location | `SchemaDecls`, its regions "Where a property is declared" and "Locations" |
| The hovers of a declaration, a property and a union branch, and the `for` and `applies to` lines of an extension's hover | `SchemaDecls`, its region "Hovers", with `formatExtensionHover`; `docs/specs/extension-targets.md` §6 |
| The section of a hover that lists the defaults that reach a scope, and how a hover names the origin of a contribution | the region "Defaults in effect" of `Docs.kt`, with `withDefaultsSection` and `renderOrigin`; `docs/specs/presets-spec.md` §7 and §14 |
| A doc reference: where it navigates, its hover, the branch that `[Union.Branch]` addresses by its label, and the links in a rendered `///` doc | `DocReferences`, with `targetLocation`, `hoverMarkdown` and `branchOf`, and `DocLinks`; `docs/specs/xdls-doc-references.md` §5 |
| The completion of a doc reference being typed | `SchemaCompletionContext.DocReferencePosition`, and `docReferenceItems` in `Completions.kt`; `docs/specs/xdls-doc-references.md` §3 and §5 |
| The index of a set of parsed schemas: its lookups, the resolution of a name in a document, and why this module builds it and the registry does not | `SchemaIndex`, with `SchemaIndex.resolveFromFile`, `IndexedDecl` and `ParsedSchema`; `docs/specs/schema-registry.md` §4.1 |
| The named element of a schema at a cursor, the positions that have only a hover, and the kinds of a declaration | `SchemaNamedElement`, with `SchemaNamedElement.hoverOnly`, and `DeclKind` |
| The semantic tokens: the legend, the base pass and the refinement passes, a token split across lines or around a doc reference, and the tokens of a qualified name | `SemanticTokensLegend`, `SemanticTokens`, `SemanticTokensXdl` and `SemanticTokensXdls`, and `putQualified` in `SemanticTokens.kt`; `docs/specs/xdls-doc-references.md` §5 |
| The toggle and the Enter continuation of line comments, and the copy of the toggle in the IntelliJ plugin | `LineComments`; `docs/specs/editor-line-comments.md` |
| The translation between the offsets of the parsers and LSP positions, and why it clamps | `Positions` |
| The text of a type expression of a schema in a hover or an item | `TypeRendering.kt` |
| The probes' scans of raw text: the end of a `//` comment, and a cursor in a string | `internal/TextScan.kt` |
| The places where the code does not do today what it should, such as where it does not meet the evaluator, the parsers or a spec, each with what it does instead | the `TODO`s in `CompletionContext.kt`, `SchemaCompletionContext.kt`, `SchemaEditContext.kt`, `EffectiveCompletionContext.kt`, `Completions.kt`, `PresetItems.kt`, `OpRecordCompletions.kt`, `ValueSnippets.kt`, `SchemaIndex.kt`, `DocMarkdownSanitizer.kt`, `Docs.kt` and `LineComments.kt` |
| What the module takes from each of its production dependencies, and why each is `api` | the comments at the dependencies in `build.gradle.kts` |

## Build and test

`./gradlew :xdl-lsp-core:test` runs the tests of the module; `test` is the alias that the
multiplatform convention registers for `jvmTest`. The only test class of the module is
`LineCommentsSpec`, in `src/jvmTest/kotlin/xdl/lsp/`. The rest of the module is tested through the
modules that depend on it:

- `./gradlew :xdl-lsp:test` runs the tests of the language server, which call the engine of this
  module directly and through the server. Its golden scenarios, those of completion, hover, goto
  and semantic tokens among them, are the YAML files of
  `lsp/xdl-lsp/src/test/resources/lsp-scenarios/`.
- The JS target has no test of its own. `./gradlew :xdl-lsp-core:compileKotlinJs` compiles it, and
  the playground's parity harness runs it, after
  `./gradlew :playground:compileProductionExecutableKotlinJs`, as
  `(cd js/playground && ./golden/diff-all.sh)`. The harness compares, byte for byte, what the
  playground's JVM twin and its JS bundle give for its golden cases, completions and semantic
  tokens among them. The tests are JVM-only, as in every multiplatform module of the build, so a
  change to the common code that breaks only the JS backend fails only there. CI's `js-parity` job
  runs the harness.
