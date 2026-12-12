# defaults

The composition of user defaults. The module extracts the quoted rules of a configuration document
by their declared types. These are the rules of a `[default]` list, and the named rules, or
presets, of a `[String: default]` map. It composes the rules of several documents, at several
layers and from several contributors, into a frozen defaults environment and a table of presets.
It also gives the evaluator of `:xdl-eval` a resolver of the entry of a rule and a resolver of the
invocations of the presets. The modules that depend on this one build the defaults of a build or of
a document with it, and evaluate configurations with the result. This README is for a maintainer
of the module. The design is in the specs that the table below names.

The public surface is in the package `xdl.defaults`: the entry point `DefaultsComposer`, with the
presets that it extracts (`PresetInput`), its result `DefaultsResolution` and `presetResolver`, the
vocabulary of a composition (`LayerId`, `ContributorId`, `Layers`, `AuthorityOrder` and its
`Authority`, `Contribution`, `NamedRule`), the table of presets (`PresetTable` and its entries), the
check of the preset references of a plugin's rules (with `PresetReferenceSite`), and
`DefaultsResolutionDumper`. The resolver of a rule, the engine of the fold, the composer of a
container cell and the composer of the presets are internal.

Production dependencies: `:xdl-eval`, `:xdl-data` and `:xdl-schema`, all `implementation` dependencies. What
the module takes from each is in the comments in `build.gradle.kts`. The dependency on `:xdl-eval` is
one way. This module evaluates the body of each rule with the evaluator of `:xdl-eval`, and builds the
environment that `:xdl-eval` declares and its evaluator projects. `:xdl-eval` depends on no part of this
module. Its evaluator takes two interfaces that `:xdl-eval` declares, `DefaultsRuleResolver` for the
entry of a quoted rule and `PresetResolver` for an invocation of a preset. The default of each
resolves nothing. This module implements both, with the rule resolver of a `DefaultsResolution`
and with `presetResolver`.

The module has a `jvm` and a `js` target compiled from the same `commonMain` sources. The one
exception is `PlatformMaps.kt`, whose two `expect` functions have their actuals in `src/jvmMain`
and `src/jsMain`. They are functions and not `expect` classes, which the Kotlin compiler warns of
at each declaration unless a module sets `-Xexpect-actual-classes`. The build makes every warning
an error, and this module does not set the flag. The module is published as
`org.gradle.xdl:xdl-defaults`, by the `xdl.published-library` convention.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/defaults/`. Each spec lists in its opening the sections where the code
does not meet it today, and those that hold a question open for the team.

| Fact | Home |
|---|---|
| The entry points: the extraction of a document, the fold of contributions, the rule resolver, and the result of a resolution | `DefaultsComposer`, `DefaultsResolution` and `PresetInput` |
| The extraction of the rules and the presets of a document by their declared types, what it gives nothing for, the host it reads a body against, and the second slot of one shape that it does not read | `DefaultsComposer.extract`, `DefaultsComposer.extractPresets` and `DefaultsComposer.contributionsFor`; `docs/specs/defaults-as-typed-data.md` §4.2, `docs/specs/presets-spec.md` §9 and `docs/specs/root-block-names.md` §6.1 |
| The layers, the contributors, the authority order and a cycle of it, and a contribution of rules | `LayerId`, `ContributorId`, `Layers`, `AuthorityOrder` and `Contribution`, in `Composition.kt`; `docs/specs/composable-defaults-spec.md` §2 |
| The resolution of a rule: its head, bare, qualified or compound, with the diagnostics of each; the walk of its body; the entry and the contributions that one walk gives | `DefaultsEntryResolver`; `docs/specs/defaults-as-typed-data.md` §3.1, §3.3, §4.4 and §5, and `docs/specs/root-block-names.md` §6.1 |
| The specificity rank of a rule head, and the demotion for the distance of a rule path | `DefaultsEntryResolver.RANK_ROOT` and the ranks beside it, and `DefaultsEngine.PATH_DEMOTION`; `docs/specs/composable-defaults-spec.md` §2 and §7.2 |
| The fold of the ambient rules: the cells at rule paths, the order of the contributions to a cell, a scalar cell with its poison and its warning, and a repeated contribution | `DefaultsEngine`, with its `run`, `resolveCell`, `antichainSurvivors`, `resolveScalarCell` and `reportRedundant`; `docs/specs/composable-defaults-spec.md` §2, §7.2 and §12.6 |
| The deep-merge of records and extensions: the presence of a record, a cell of a union property, and the activation of an extension | the regions "Record presence cells" and "Union cells" of `DefaultsEngine`, and `run`; `docs/specs/composable-defaults-spec.md` §7 and §7.2 |
| A container cell: comparability, the dedup of agreeing points, the seal window, the conflicts and their poisons, the escapes that a message names, the conflicts at the leaves of a map value, and the order conflicts of the maps in a value | `ContainerCellComposer`, with `resolveList` and `resolveMap`; `docs/specs/composable-defaults-spec.md` §5, §6 and §12.7 to §12.13, and `docs/specs/map-ordering-spec.md` §3 |
| A written and an inherited contribution, the third axis of the fold order | `Plane`; `docs/specs/presets-spec.md` §17.2 |
| The cache that resolves each rule once, for the fold and for the evaluation | `DefaultsComposer.resolve`, `EnvironmentResult.effectiveByRule` and `PresetResult.effectiveByRule`; `docs/specs/defaults-as-typed-data.md` §4.4 |
| The table of presets and its entries: the layer of a preset, a poisoned preset, and a shadowed name | `PresetTable`, `PresetEntry`, `PresetLayer` and `PoisonedPreset`; `docs/specs/presets-spec.md` §5.1 and §17.4 |
| The composition of the presets: the checks of a key and of a head, the agreement of the heads of a name, and the fold of a name | `PresetComposer` and its `compose`, and `DefaultsEntryResolver.resolvePresetHead`; `docs/specs/presets-spec.md` §4 and §5.1 |
| The references between presets: the reference sites, the graph and its order, a cycle and the propagation of a poison, and the interposition warning | `PresetComposer.referenceSites`, `PresetReferenceSite` and `ReferenceGraph`, in `PresetComposer.kt`; `docs/specs/presets-spec.md` §14 and §15.3 |
| The layer of a referenced preset in the fold of the referencing rule, at an activation position, at a value position and at the head | `DefaultsEntryResolver.inheritLayer` and the three functions its doc comment names, and `DefaultsEntryResolver.headFromTable`; `docs/specs/presets-spec.md` §17.1, §17.2, §17.3 and §17.5 |
| The activation of a preset: the merge of its cells over the environment of the invocation, the re-fold of a container cell, and the name of the innermost preset | `presetResolver` and `PresetActivation`, in `PresetActivation.kt`; `docs/specs/presets-spec.md` §6.3, §6.4, §7 and §14 |
| The check of the references of a plugin's named rules to the presets it may reference | `presetReferenceSites`, `presetNamesOf` and `presetVisibilityViolations`, in `PresetReferences.kt`; `docs/specs/presets-spec.md` §15.1 |
| The text of the resolution of one cell | `DefaultsResolutionDumper` |
| The identity map and the map that parallel evaluations share, on each target | `identityMapOf` and `threadSafeMapOf`, in `PlatformMaps.kt`, and their actuals |
| What the module and its tests take from each of their dependencies | the comments at the dependencies in `build.gradle.kts` |

## Build and test

`./gradlew :xdl-defaults:test` runs the tests; `test` is the alias that the multiplatform convention
registers for `jvmTest`, and a `--tests` filter goes to `:xdl-defaults:jvmTest`. The tests are
JVM-only, as in every multiplatform module of the build. What each test class checks is in its doc
comment, in `src/jvmTest/kotlin/xdl/defaults/`. `./gradlew :xdl-defaults:compileKotlinJs` compiles the
JS target, which has no test of its own. The build's JVM-to-JS parity harness checks it.

The golden scenarios are the YAML files of `src/jvmTest/resources/eval-scenarios/`. Their format is
that of the scenarios of `:xdl-eval`, which `libs/eval-fixtures/README.md`, "Scenario vocabulary",
describes. They run through the harness of `:eval-fixtures`, with the extraction and the
composition of this module as its hooks. Why the harness takes them as hooks is in the doc comment
of `EvalScenarioRunner`. The scenarios are edited by hand; no flag writes them again.
