# playground

The facade of the XDL toolchain for a browser page, compiled to one self-contained JS bundle, with a
JVM twin of the same facade and a harness that compares the outputs of the two platforms byte for
byte. The facade validates a schema and a configuration, completes both languages, gives their
surface and semantic tokens and their canonical form, and builds the visual editor's model and
plans its edits. It calls the portable modules that the language server and the formatter run, and
copies none of their code. This README is for a maintainer of the module.

Production dependencies: `:xdl-text`, `:xdl-json`, `:xdl-schema`, `:xdl-data`, `:xdl-defaults`, `:xdl-format` and
`:xdl-editor-core` as `implementation`, and `:xdl-eval`, `:xdl-lsp-core` and `:xdl-editor-model` as
`api`. What the module takes from each, and why three are `api`, are the comments in
`build.gradle.kts`. The module has a `jvm` and a `js` target, compiled from the same `commonMain`
sources: `jsMain` holds the functions that the bundle exports, and `jvmMain` the JVM runner of the
harness. Nothing is published.

## Where the facts are

Each declaration's role and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/playground/`, and the role of each file in its file comment.

| Fact | Home |
|---|---|
| The functions that the bundle exports, and their names in JS | `src/jsMain/kotlin/xdl/playground/Exports.kt` |
| How the bundle loads, in a browser and in Node, and the name of its browser global | `umdJsBundle` in `buildSrc/src/main/kotlin/UmdJsBundle.kt` |
| The validation of a schema and a configuration, its diagnostics and their order, and its JSON | `validate`, `Diagnostic`, `ValidateResult` and `validateToJson` in `Playground.kt` |
| The defaults and the presets that a configuration declares, composed with no other document, and the layer that labels their provenance | `documentResolution` and `PLAYGROUND_LAYER` in `Playground.kt` |
| The completion of both languages, and what it reads while a text does not parse | `Completion.kt`, with `lastValidIndex` and `lastGoodResolution` in `Session.kt` |
| The surface tokens, the semantic tokens and the canonical form of a text | `Tokenize.kt`, `Semantic.kt` and `Format.kt`; `docs/specs/canonical-format.md` |
| The visual editor's model and plans, and how they differ from the language server's answers | The file comment of `VisualEditor.kt`, and `editorModel` and `planEdit` in it; `docs/specs/visual-editor-model.md` §8.5 |
| The JSON of a model and of a plan | `EditorModelJson` and `EditOpJson` in `:xdl-editor-model` |
| The session: the parse, the registry and the index of the last schema text, the last valid index, the last good resolution of a configuration, the counts of the cache, and the reset | `Session.kt`, with `SchemaArtifacts`, `schemaArtifacts`, `lastValidIndex`, `lastGoodResolution`, `CacheStats` and `resetSession` |
| The command line of the two runners of the harness, the needles that place a cursor, and the manifest of a batch | `main`, `cursorAfter` and `runBatch` in `src/jvmMain/kotlin/xdl/playground/Main.kt` |
| The cases of the harness, and the check of the copy of the gallery schema | the arrays of `golden/diff-all.sh` and their comments |
| Why the module has each dependency | `build.gradle.kts` |
| The places where the code does not do what it should | the `TODO`s in `Completion.kt`, `Main.kt` and `golden/run-js.mjs` |
| The question open for the team | `docs/specs/visual-editor-model.md` §8.5 |

## Build and run the harness

`./gradlew :playground:compileKotlinJvm` and `./gradlew :playground:compileKotlinJs` compile the
two targets. `./gradlew :playground:compileProductionExecutableKotlinJs` builds the bundle,
`build/compileSync/js/main/productionExecutable/kotlin/xdl-playground.js`, with its source map. The
build needs no Node.

The module has no test source set. Its gate is the harness, which needs Node and the built bundle:

```bash
./gradlew :playground:compileProductionExecutableKotlinJs
(cd js/playground && ./golden/diff-all.sh)
```

The harness runs every case once on the JVM, through the task `jvmGolden`, and once in JS, through
`golden/run-js.mjs`, and compares the two outputs of each case. It prints a line for each case and
each check, and exits with 1 when a case or a check fails. Each run writes
`golden/manifest.tsv` and the outputs `golden/out-*` again, which Git ignores. A case that fails on
the JVM leaves its stack trace in `golden/jvm-err-<name>.txt`. CI runs the harness in the job
`js-parity` of `.github/workflows/test.yml`.

A case is an entry of one of the arrays of `golden/diff-all.sh`, over the files of
`golden/cases/`, named without their extensions. The comments above the arrays give the form of
their entries, and an entry of `pairs`, which has none, is `<schema> <config>`. One case runs on its
own, from `js/playground/`, as `../../gradlew jvmGolden --args "<arguments>"` and
`node golden/run-js.mjs <arguments>`, with the command line of `main` in `Main.kt`.

## Accepted divergences of the two platforms

The pattern of a `matches` refinement is compiled with the regular expressions of the platform
(`docs/specs/schema-registry.md` §6.1). The description in the error of a pattern that does not
compile differs between the two platforms, and the two dialects can read a pattern differently at
their margins. The golden cases hold one pattern, which the two read alike, and none that fails to
compile.

A float in a dump, a message or a completion item is written by `renderDouble` of `:xdl-text`, which
gives the same text on the two platforms under the condition that its doc comment states. The
`float` cases compare floats on both sides of the thresholds at which the JVM writes an exponent.
