# xdl-editor-core

The builder of the visual editor's model and the planner of its edits. The builder joins the schema
scope, the written AST, the effective tree and the diagnostics of one `.xdl` document into the
model that a client renders. The planner turns an operation on a node of that model into text
edits, and checks each plan against the model of its result. The batch plans several operations in
order, for the structured edit of an agent. Other modules run them, in the language server and in a
browser page. This README is for a maintainer of the module. The model is specified in
[`docs/specs/visual-editor-model.md`](../../docs/specs/visual-editor-model.md), the operations and
their plans in [`docs/specs/visual-editor-edits.md`](../../docs/specs/visual-editor-edits.md), and
the batch in [`docs/specs/edit-planner-for-agents.md`](../../docs/specs/edit-planner-for-agents.md).

Production dependencies: `:xdl-editor-model`, the data of the model and of the operations, as an
`api` dependency, and `:xdl-conventions`, `:xdl-text`, `:xdl-schema`, `:xdl-data`, `:xdl-eval`, `:xdl-defaults` and
`:xdl-lsp-core` as `implementation`. What the module takes from each, why `:xdl-editor-model` is
`api`, and which `implementation` dependencies have types that the public functions take, with no
reason recorded, are the comments in `build.gradle.kts`. The module has a `jvm` and a `js` target
compiled from the same `commonMain` sources. The module is published as
`org.gradle.xdl:xdl-editor-core`, by the `xdl.published-library` convention.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/editor/`. A rule that a spec states is cited there by its section.

| Fact | Home |
|---|---|
| What the model holds: the nodes and their ids, the states, the controls, the sources, the container shapes, the rules and presets, the warnings, and the schema views | `docs/specs/visual-editor-model.md` §3 to §13; `EditorModelBuilder`, its regions |
| The inputs of the builder: the schema index, the preset table, the errors and warnings of the defaults composition, and the class reference slots | `EditorModelBuilder.build`; `docs/specs/visual-editor-model.md` §5.1, §8.5, §9 and §11 |
| The slots that name a JVM class | `ClassRefSlots`; `docs/specs/visual-editor-model.md` §5.1 |
| The display name, the docs and the summary of a declaration's `///` docs | `SplitDocs` in `EditorModelBuilder.kt`; `docs/specs/visual-editor-model.md` §3 |
| The head choices of a quotation slot, and the resolution of a rule head | `RuleHeadResolution`; `docs/specs/visual-editor-model.md` §8.1 and §8.2 |
| The ops of a container, and the seed-setting ops | `LIST_OPS`, `MAP_OPS` and `SEED_OPS` in `EditorModelBuilder.kt` |
| The ops of a preset's container contribution, and their text | `ContributionLiterals`; `docs/specs/visual-editor-edits.md` §8.3c |
| The dump of a model | `EditorModelDump`; `docs/specs/visual-editor-model.md` §7, §8.4 and §9 |
| How the planner plans an operation and checks the plan | `EditPlanner.plan`; `docs/specs/visual-editor-edits.md` §1 to §4 |
| The batch of a structured edit: its refusals, its back-references and guards, what it loses and leaves unset, and its answer | `EditBatch`, and `EditTarget`, the document that a caller plans it against; `docs/specs/edit-planner-for-agents.md` §4.3 |
| What one plan holds while it is planned, and the blocks that an edit writes through | `EditPlanner.Planning` and `EditPlanner.Step` |
| The structure edits, the branch and root switches, and the start of an empty document | `EditPlanner.Planning`, its regions, and `EditPlanner.start`; `docs/specs/visual-editor-edits.md` §2 and §6 |
| Where an edit places an item, the shape of a block, and what a deletion takes | `EditPlanner.Planning`, its region "Placement", and `EditPlanner.block`; `docs/specs/visual-editor-edits.md` §3 |
| The node that a plan selects after a removal | `EditPlanner.afterRemove` |
| The one-line literals that an edit writes, a typed head, and the spelling of a new key | `ValueLiterals.kt`; `docs/specs/visual-editor-edits.md` §6.2 and §7.3 |
| The container edits | `ContainerEdits`; `docs/specs/visual-editor-edits.md` §7 |
| The edits of rules and presets in a quotation slot | `RuleEdits`; `docs/specs/visual-editor-edits.md` §8 to §8.2 |
| The container ops of a rule body and their payloads | `PayloadEdits`; `docs/specs/visual-editor-edits.md` §8.3a and §8.3b |
| Applying and clearing a preset | `PresetEdits`; `docs/specs/visual-editor-edits.md` §8.3c and §9 |
| The format of the golden scenarios | the doc comments of `EditorModelGoldenSpec` and `EditPlanGoldenSpec`, in `src/jvmTest/kotlin/xdl/editor/` |
| Why the module has each dependency | `build.gradle.kts` |
| The places where the code does not meet the specs, and the work left | the `TODO`s at `EditorModelBuilder.build`, `SplitDocs`, `ContributionLiterals.ops`, the two `ContributionLiterals.contributionOf`, `EditPlanner.start`, `EditPlanner.Planning.switchBranch`, `EditPlanner.Planning.add`, `ContainerEdits.addElement`, `EditBatch.run` and `PresetEdits.writeInto` |
| The questions open for the team | `docs/specs/visual-editor-model.md` §3, §6 and §8.3, `docs/specs/visual-editor-edits.md` §1, §2, §3, §6.2, §7.5, §7.6, §8.3, §8.3b and §9.1, and `docs/specs/edit-planner-for-agents.md` §4.3 |

## Build and test

`./gradlew :xdl-editor-core:test` runs the tests; `test` is the alias that the multiplatform
convention registers for `jvmTest`. The tests are JVM-only, as in every multiplatform module of the
build. What each test class checks is in its doc comment, in `src/jvmTest/kotlin/xdl/editor/`. The
golden scenarios are in `src/jvmTest/resources/editor-scenarios/` for the model and
`src/jvmTest/resources/edit-scenarios/` for the plans.

`./gradlew :xdl-editor-core:jvmTest --tests '*EditorModelGoldenSpec*' -Dxdl.regen=true` writes
the dump of each model golden into its `model:` block in place of comparing them. A filter is given
to `jvmTest`, since the alias `test` takes none. Review the diff of the scenarios before committing
it. The plan goldens have no such mode.

`./gradlew :xdl-editor-core:compileKotlinJs` compiles the JS target, which has no test of its own.
The build's JVM-to-JS parity harness compares the models and the plans that the two targets give.
