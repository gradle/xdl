# eval

The schema registry and the evaluator of the XDL languages. The module builds a set of `.xdls`
schemas into one frozen symbol table, the registry, and evaluates a `.xdl` configuration against it
into an effective definition, which records each value with its provenance. It also declares what
the modules that depend on this one read or build: the effective tree, its dump and its `.xdl` view,
the fold of a composed list or map, the defaults environment, and the resolver of `///` doc
references. This README is for a maintainer of the module. The languages are specified in the root
[`README.md`](../../README.md), which the comments cite by heading, and the topics of this module in
the specs that the table below names.

The public surface is in the package `xdl.eval`: the registry and its build (`SchemaRegistry`), the
evaluator (`Evaluator`), the resolved types, the effective tree and its readers, the fold of a
container, the defaults environment and the two interfaces through which other modules resolve rules
and presets (`DefaultsRuleResolver`, `PresetResolver`), the diagnostics, and `XdlsDocResolver`. The
registry builder, the evaluator itself and their helpers are internal, in `xdl.eval.internal`.

Production dependencies: `:xdl-schema` and `:xdl-data`, for the parser and the AST of each language, and
`:xdl-text`, whose types the module also reads itself (the comment in `build.gradle.kts`). All three are
`implementation` dependencies, though the public surface names types of them, such as `SchemaFile`
in `ParsedNamedSchema`, and `ConfigFile` and `SourceMap` in `Evaluator.evaluate`. They do not reach
the compile classpath of a module that depends on this one, so such a module declares each of them
that it uses. The module has a `jvm` and a `js` target compiled from the same `commonMain` sources.
The module is published as `org.gradle.xdl:xdl-eval`, by the `xdl.published-library` convention.
The gradle/gradle build takes it from a Maven repository, like every
`org.gradle.xdl` module.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/eval/`. A diagnostic is R-class, an error of the registry build, C-class,
an error of an evaluation, or W-class, a warning (`docs/specs/defaults-as-typed-data.md` §0).

| Fact | Home |
|---|---|
| The two entry points, and the first-pass and rule-body forms of the evaluator | `SchemaRegistry.build` and `SchemaRegistry.buildFromParsed`; `Evaluator.evaluate`, `Evaluator.evaluateSelectingNested` and `Evaluator.bodyEvaluator` |
| The result of a build, and why a failed one holds one error | `RegistryBuildResult`; `docs/specs/schema-registry.md` §3 |
| The steps of the build, which error it reports, the resolution of a name, the imports and the suggestions of an unresolved reference | `RegistryBuilder` and its `build`; `docs/specs/schema-registry.md` §2 to §5 |
| The registry after the build: immutable, read by parallel evaluations, with no cache and no memo | `SchemaRegistry`; `docs/specs/schema-registry.md` §7.1 |
| The pattern of a `matches` refinement: compiled at the build, the lint against catastrophic backtracking, the cap on the input | `ResolvedMatches.compiled`, `SafeRegexLint` and `MAX_MATCH_INPUT_LENGTH`; `docs/specs/schema-registry.md` §6 |
| The resolved types, the identity of a record, a trait, a root and an extension, and a qname | `ResolvedType.kt` |
| The extensible scopes, the targets of an extension, applicability, block name collisions, closed declarations, and the order of the activated extensions | `ExtensibleScope`, `ResolvedExtension.targetScopes` and `SchemaRegistry.extensionsFor`; `docs/specs/extension-targets.md` |
| The branches of a union: the flattened set, the labels, the distinctness checks, and the typed head of a record branch | `ResolvedUnion` and `ResolvedUnion.recordBranchNamed`, `mergesInto` and `checkBranchDistinctness` in `RegistryBuilder.kt`; `docs/specs/union-branches.md` |
| The names of the two `PrimitiveKind` enums, which agree | `xdl.schema.ast.PrimitiveKind` in `:xdl-schema`; `docs/specs/union-branches.md` §5 |
| The key type of a map, and where a key is read as a primitive | `checkMapKeyType` in `RegistryBuilder.kt`; `docs/specs/map-key-types.md` |
| A block name that several roots declare: the top-level head, the reads of the registry, the diagnostics, and the label of a trait intersection | `BlockNames`, the region "Root block names" of `SchemaRegistry`, and `renderScopeLabel`; `docs/specs/root-block-names.md` |
| The evaluation of a configuration, and the single use of an evaluator instance | `EvaluatorImpl` and `BodyEvaluator` |
| The result of an evaluation, and when it holds no definition | `EvaluationResult` |
| The diagnostics: their classes, codes and payloads, and their text form | `EvalError`, `RegistryWarning`, `DiagnosticCodes`, `DiagnosticData` and `EvalErrorFormatter`; the data of a conflict, `docs/specs/composable-defaults-spec.md` §14 |
| The did-you-mean of an unknown name | `DidYouMean`; `docs/specs/schema-registry.md` §5.1 |
| The effective tree, the range of each node, and the rule of a walker that maps a node to a range | `EffectiveNode` and the other declarations of `EffectiveDefinition.kt`, and `children` in `EffectiveValueChildren.kt`; `docs/specs/effective-view.md` §8 |
| The provenance of a value, and the label of a default | `Provenance` and `CompositionRendering.provenanceLabel`; `docs/specs/composable-defaults-spec.md` §8 |
| The dump of an effective definition, the text that the golden scenarios hold | `EffectiveDefinitionDumper` |
| The effective view, a definition written as a `.xdl` document, and its spans | `EffectiveViewRenderer` and `ProvenanceSpan`; `docs/specs/effective-view.md` §3 and §4 |
| A quotation slot and a defaults rule, and the resolver of a rule | `ResolvedDefaultRule` and `DefaultsRuleResolver`; `docs/specs/defaults-as-typed-data.md` |
| The rule heads that the registry resolves | the region "Defaults-rule namespace" of `SchemaRegistry`; `docs/specs/defaults-as-typed-data.md` §3.1 |
| A preset, and the resolver of the presets | `PresetResolver` and `NoPresets`; `docs/specs/presets-spec.md` |
| The defaults environment, its rule paths and its cells | `DefaultsEnvironment`, `ActivationPath` and `ScopeKey`; `docs/specs/composable-defaults-spec.md` §2 and §7.2 |
| The fold of a composed list or map, and the equality of two values | `foldList` and `foldMap` in `ContainerFold.kt`, `DescriptorEquality.kt` and `ValueEquality.kt`; `docs/specs/composable-defaults-spec.md` §5, §6 and §12.15 |
| The entry order of a composed map: its order edges, their merge and the fallback order, the `sort` op and its no-op warning, and the order edges of one op record that contradict each other | `foldMap` and the region "Map entry order" of `ContainerFold.kt`, `NoopSort` and `DiagnosticCodes.W_COMPOSE_NOOP_SORT`, and `parseMapOpRecord` and `mapOpSelfContradiction` in `EvaluatorImpl.kt`; `docs/specs/map-ordering-spec.md` §1 and §2, and `docs/specs/composable-defaults-spec.md` §4 and §6.1 |
| An order conflict: the cycle that the fold finds, the poison XM6 with its anchor, its message, its warning and its error, and the dedup that keeps two contradicting key sequences | `MapOrderConflict`, `MapOrderPoison`, `renderMapOrderConflict`, `DiagnosticCodes.W_COMPOSE_ORDER_CONFLICT` and `DiagnosticCodes.C_COMPOSE_ORDER_CONFLICT`, `projectMapProperty` in `EvaluatorImpl.kt`, and the map `sameFullDescriptor`; `docs/specs/map-ordering-spec.md` §1 to §3, and `docs/specs/composable-defaults-spec.md` §6.4 (XM6) and §12.11 |
| The projection of a composed container into the effective tree | `ContainerProjection.kt` |
| The declarations of each kind, and the type aliases, for a catalog of the schemas | the region "Catalog enumeration" of `SchemaRegistry` |
| The resolution of a `///` reference, off the registry build and the evaluation | `XdlsDocResolver`; `docs/specs/xdls-doc-references.md` §3 and §4 |
| The literal of a value in the configuration language | `configSourceLiteral` in `ConfigSourceLiteral.kt`, and `renderPrimitiveLiteral` in `EffectiveDefinition.kt` |

## Build and test

`./gradlew :xdl-eval:test` runs the tests; `test` is the alias the multiplatform convention registers
for `jvmTest`, and a `--tests` filter goes to `:xdl-eval:jvmTest`. The tests are JVM-only, as in every
multiplatform module of the build, and the JS target is checked by the parity harness of the build
(`xdl.kotlin-multiplatform-module` in `buildSrc`, and `js/playground/README.md`). What each test class checks is in its doc comment, in
`src/jvmTest/kotlin/xdl/eval/`.

The golden scenarios are the YAML files of `src/jvmTest/resources/eval-scenarios/`. Each file holds
schemas, valid configurations with the dump of their effective definition, and invalid ones with
their located errors. `EvalGoldenSpec` runs them through the harness of the module `:eval-fixtures`,
whose scenario format is in `libs/eval-fixtures/README.md`, "Scenario vocabulary". The scenarios are
edited by hand; no flag writes them again.
