# xdl-lsp-planner

The server extension of the edit planner. It answers the model of a `.xdl` document, as JSON or in
its dump form, and the plans of its edits, for one op or for a batch of ops. The regular `xdl-lsp`
image carries it. This README is for a maintainer of the module. The commands and the structured
edit of an agent are specified in
[`docs/specs/edit-planner-for-agents.md`](../../docs/specs/edit-planner-for-agents.md), the model in
[`docs/specs/visual-editor-model.md`](../../docs/specs/visual-editor-model.md), and the operations
and their plans in [`docs/specs/visual-editor-edits.md`](../../docs/specs/visual-editor-edits.md).

The module is a `ServerExtension` of the language server, `PlannerServerExtension`, registered in
`src/main/resources/META-INF/services/xdl.lsp.extension.ServerExtension` and found with
`ServiceLoader`. The image of `:xdl-lsp` carries its jars through a configuration that only the
image reads, so that the server's own tests run without it (`lsp/xdl-lsp/build.gradle.kts`). The
module also declares `ClassRefSlotsProvider`, the service by which a host adds the class fields of
the model; the regular package carries none.

Production dependencies: `:xdl-lsp` and `:xdl-editor-core`, and `:xdl-editor-model`,
`:xdl-lsp-core`, `:xdl-data`, `:xdl-eval`, `:xdl-defaults`, `:xdl-schema`, `:xdl-text`, `:xdl-json` and LSP4J, all
`implementation`. What the module takes from each, and which of them also reach the compile
classpath through an `api` edge of another, with no reason recorded for declaring them, are the
comments in `build.gradle.kts`. The module is plain JVM (`xdl.kotlin-module`), published as
`org.gradle.xdl:xdl-lsp-planner` by the `xdl.published-library` convention.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/main/kotlin/xdl/lsp/planner/PlannerServerExtension.kt`. A rule that a spec states is cited
there by its section.

| Fact | Home |
|---|---|
| What a server extension can do, and when the server calls it | `ServerExtension` and the views it is passed, in `xdl.lsp.extension` of `:xdl-lsp` |
| The commands, their names, and the client verb that sends each | `PlannerCommands`; `docs/specs/edit-planner-for-agents.md` §4.1 |
| Why the regular image carries the planner and no other part of the editor | `docs/specs/edit-planner-for-agents.md` §4.2; `EditorFreePackageSpec` in `:xdl-lsp` |
| The commands `xdl.editorModel` and `xdl.editorModelDump`, their results and their failures | `PlannerCommands.EDITOR_MODEL`, `PlannerCommands.EDITOR_MODEL_DUMP`, `editorModel`, `editorModelDump` and `shownModel`; `docs/specs/visual-editor-model.md` §3 |
| The inputs that the server passes to the builder | `shownModel`; `docs/specs/visual-editor-model.md` §8.5 |
| The command `xdl.planEdit`, its arguments, the check of `textSha` and its failures | `PlannerCommands.PLAN_EDIT`, `PlannerCommands.parsePlanEditArgs` and `planEdit`; `docs/specs/visual-editor-edits.md` §1 |
| The command `xdl.planEdits`, its arguments, the optional `textSha`, the dry run and the answer | `PlannerCommands.PLAN_EDITS`, `PlannerCommands.parsePlanEditsArgs` and `planEdits`; `docs/specs/edit-planner-for-agents.md` §4.3 |
| The rules of the batch | `EditBatch` in `:xdl-editor-core`; `docs/specs/edit-planner-for-agents.md` §4.3 |
| How the batch reads any text of the document | `ServerTarget` |
| The class fields of the model, and the provider that a host adds | `ClassRefSlotsProvider`; `docs/specs/visual-editor-model.md` §5.1 |
| The failures of a command, and the `data` of a refusal | `ExtensionFailure` in `xdl.lsp.extension` of `:xdl-lsp` |
| The count of analyses in the timing trace of a command | `LazyField`, and `Timing` in `:xdl-lsp` |
| The names that `xdl-lsp-client` mirrors | `PlannerCommands` |
| The feature that the extension announces, `editPlanner`, and what its version covers | `EditorFeatures` in `:xdl-editor-model`; `docs/specs/language-server.md` §7 |
| Why the module has each dependency | `build.gradle.kts` |
| The places where the structured edit does not meet its spec | `docs/specs/edit-planner-for-agents.md` §4.3, which names their `TODO`s |
| The questions open for the team | `docs/specs/edit-planner-for-agents.md` §4.3, and `docs/specs/visual-editor-edits.md` §1 and §2 |

## Build and test

`./gradlew :xdl-lsp-planner:test` runs the tests, in `src/test/kotlin/xdl/lsp/planner/`:
`EditorModelCommandSpec`, `PlanEditCommandSpec` and `PlanEditsCommandSpec`. What each checks is in
its doc comment. They run the extension in the server's coordinator, in process, through the test
fixture `ExtensionFixture` of `:xdl-lsp`. The fixtures that the tests share are in
`PlannerFixtures.kt`. The tests check the commands; the content of the models and of the plans is
tested in `:xdl-editor-core`, and the client verbs in `:xdl-lsp-client`.

`./gradlew :xdl-lsp:installDist` builds the server's install image, whose `lib/` holds the jar of
this module and the jars of the two modules that it runs.
