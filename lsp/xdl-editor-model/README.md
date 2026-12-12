# xdl-editor-model

The data of the visual editor: the model of one `.xdl` document that a client renders, the edit
operations that a client sends, and the plans that answer them, as plain data classes, with the JSON
wire forms that the language server and its clients exchange. The module builds no model and
plans no edit. Other modules build the model and plan the edits, and the visual editor's clients
render the model and send the operations. This README is for a maintainer of the module. The model
is specified in [`docs/specs/visual-editor-model.md`](../../docs/specs/visual-editor-model.md), and
the operations and their plans in
[`docs/specs/visual-editor-edits.md`](../../docs/specs/visual-editor-edits.md).

Production dependencies: `:xdl-json`, the JSON codec, as an `api` dependency, and nothing else but the
compile-only `:xdl-annotations` of the `xdl.published-library` convention. Why the module keeps the
evaluator out, and why `:xdl-json` is `api`, are the two comments in `build.gradle.kts`. The module has
a `jvm` and a `js` target compiled from the same `commonMain` sources. The module is published as
`org.gradle.xdl:xdl-editor-model`, by the `xdl.published-library` convention.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/editor/model/`. The meaning of each field of the model and of an
operation is in the spec section that its doc comment, or its type's, points at.

| Fact | Home |
|---|---|
| What the model holds: the nodes and their ids, the states, the controls, the sources and the container shapes, the rules and presets, the warnings, and the schema views | `docs/specs/visual-editor-model.md` §3 to §6, §8 to §11 and §13, which the doc comments in `EditorModel.kt` point at |
| The edit operations, their fields, and the plan that answers one | `docs/specs/visual-editor-edits.md` §1 to §3 and §6 to §9, which the doc comments in `EditOps.kt` point at |
| The id of the root node | `Node.ROOT_ID` |
| The wire form of the model: the names of its fields, what it leaves out, and the array of `activatedByPreset` | `EditorModelJson` |
| The wire forms of an operation and of a plan, and what makes an operation malformed | `EditOpJson`, with `EditOpJson.decode` |
| The two values of `at` | `EditOpJson.AT_START` and `EditOpJson.AT_END` |
| An integer that an operation gives as a floating-point number | `integerOrNull` in `EditOpJson.kt` |
| When a change of the model or of an operation keeps the export `format` | `docs/specs/visual-editor-edits.md` §7.6 |
| The names and the versions of the two features of the visual editor that a server announces, which the planner, the editor's extension and the IntelliJ plugin share | `EditorFeatures`; `docs/specs/language-server.md` §7 |
| Why the module depends on `:xdl-json` alone, and why as `api` | `build.gradle.kts` |
| The questions open for the team: the errors of the root node and of an extension, the wire form of `activatedByPreset`, the `added` of a branch switch in a rule body, and the ops of a container under an item of an op's payload | `docs/specs/visual-editor-model.md` §3 and §6, and `docs/specs/visual-editor-edits.md` §6.2 and §8.3 |
| The defects of the codecs: an integer outside the range of `Int`, and a bound of a number that is not finite | the `TODO`s at `EditOpJson.decode`, `EditOpJson.decodePlan`, `EditorModelJson.decode` and `EditorModelJson.encode` |

## Build and test

`./gradlew :xdl-editor-model:test` runs the tests; `test` is the alias that the multiplatform
convention registers for `jvmTest`. The tests are JVM-only, as in every multiplatform module of the
build. What each test class checks is in its doc comment, in `src/jvmTest/kotlin/xdl/editor/model/`.
`./gradlew :xdl-editor-model:compileKotlinJs` compiles the JS target, which has no test of its own.
The build's JVM-to-JS parity harness compares the wire forms that the two targets write.
