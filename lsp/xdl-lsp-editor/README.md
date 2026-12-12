# xdl-lsp-editor

The server extension of the visual editor. It sends the notification `xdl/editorModelChanged`.
The model of a `.xdl` document and the plans of its edits, and the commands that answer them, are
`:xdl-lsp-planner`'s ([`lsp/xdl-lsp-planner/README.md`](../xdl-lsp-planner/README.md)). This
README is for a maintainer of the module. The module's part of the model is specified in
[`docs/specs/visual-editor-model.md`](../../docs/specs/visual-editor-model.md) §2 and §12.

The module is a `ServerExtension` of the language server, `EditorServerExtension`, registered in
`src/main/resources/META-INF/services/xdl.lsp.extension.ServerExtension` and found with
`ServiceLoader` when the module's jars are on the server's classpath. The regular `xdl-lsp` package
does not carry the module, and a host adds its jars beside those of the server. Without them, the
server sends no notification. The class fields of the model are those of gradle/gradle's
`xdl-lsp-extension` (`platforms/dsl/xdl-lsp-extension`).

Production dependencies: `:xdl-lsp`, `:xdl-editor-model`, `:xdl-lsp-planner`, `:xdl-editor-core`,
`:xdl-data`, `:xdl-defaults`, `:xdl-schema`, `:xdl-text` and `:xdl-json`, all `implementation`. What the module takes from each,
and which of them also reach the compile classpath through an `api` edge of another, with no reason
recorded for declaring them, are the comments in `build.gradle.kts`. The module is plain JVM
(`xdl.kotlin-module`), published as `org.gradle.xdl:xdl-lsp-editor` by the `xdl.published-library`
convention.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/main/kotlin/xdl/lsp/editor/`. A rule that a spec states is cited there by its section.

| Fact | Home |
|---|---|
| What a server extension can do, and when the server calls it | `ServerExtension` and the views it is passed, in `xdl.lsp.extension` of `:xdl-lsp` |
| The role of the extension | `EditorServerExtension`; `docs/specs/visual-editor-model.md` §2 |
| The commands of the model and of the plans, and the inputs that the server passes to the builder | `lsp/xdl-lsp-planner/README.md` |
| What the model holds | `EditorModelBuilder` in `:xdl-editor-core`; `docs/specs/visual-editor-model.md` §3 to §13 |
| The notification `xdl/editorModelChanged`, when it is sent, and the option that asks for it | `EditorCommands.EDITOR_MODEL_CHANGED` and `EditorCommands.EDITOR_MODEL_CHANGED_OPTION`; `docs/specs/visual-editor-model.md` §12 |
| The feature that the extension announces, `editorModelChanged` | `EditorFeatures` in `:xdl-editor-model`; `docs/specs/language-server.md` §7 |
| Why the module has each dependency | `build.gradle.kts` |
| What the variant of the extension's jars holds | `ToolingDistribution.SERVER_EXTENSION_USAGE` in `buildSrc` |

## Build and test

`./gradlew :xdl-lsp-editor:serverExtensionImage` gathers the extension's jars in
`build/server-extension/`: the module's jar and the jars of its runtime classpath that the install
image of `:xdl-lsp` does not hold. The consumable configuration `serverExtensionElements` exposes
that directory as a variant, which a host resolves to add the jars to the server's classpath.

`./gradlew :xdl-lsp-editor:test` runs the tests, in `src/test/kotlin/xdl/lsp/editor/`:
`EditorModelChangedSpec`. What it checks is in its doc comment. It runs the extension, with the
planner, in the server's coordinator, in process, through the test fixture `ExtensionFixture` of
`:xdl-lsp`, and one of its tests runs it in the server over LSP through `ServerFixture`. The
fixtures of the tests are in `EditorFixtures.kt`. The tests check the notification. The class
references of the model are tested in `xdl-lsp-extension`, the commands in `:xdl-lsp-planner`, and
the rest of the content of the models and of the plans in `:xdl-editor-core`.
