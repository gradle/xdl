# agent-skills-tests

The tests that hold the agent skills under `agents/skills/` to the code of this repository: the XDL
files of the `xdl-lang` plugin and its two manifests, the copies of the language gallery under the
tree-sitter examples, and the archive of the plugin that `:xdl-lang` publishes. The skills are files
that no project dependency reaches, and this module is what fails the build when they drift from it.
The module also holds the manual tasks of the skill's evals. This README is for a maintainer of the
module.

The module is the Gradle project `:agent-skills-tests`, in the directory `agents/skills-tests`. It
has tests and no main sources, and it is not published. Its dependencies are all test dependencies:
`:xdl-schema`, `:xdl-data`, `:xdl-eval`, `:xdl-json`, `:xdl-lsp` with its test fixtures, LSP4J and kotest, and the
archive of `:xdl-lang`, taken as its `xdl-skill-plugin` variant
(`ToolingDistribution.skillPluginArchive` in `buildSrc`). It depends on no module of the Gradle
integration, and needs no Gradle distribution. What the tests take from each project and from LSP4J
is in the comments of `build.gradle.kts`.

The Gradle skills are gradle/gradle's, in `platforms/dsl/xdl-skills`, with tests of their own,
which also hold the tasks of their evals and of the routing eval.

## Where the facts are

The tests are in `src/test/kotlin/xdl/skills/`. What each spec checks is its class doc.

| Fact | Home |
|---|---|
| The galleries the specs read, how their roots are derived from the tree, and the label of a file in a test | `Galleries`, in `GalleryPaths.kt` |
| The two manifests of each plugin that the marketplace lists, against the Agent Plugins 1.0.0 standard and against each other | `AgentPluginManifestSpec` |
| The validity of the skills' XDL files, and the copies of the language gallery under the tree-sitter examples | `GalleryValiditySpec` |
| The push diagnostics of the language server, run in process | `LspDiagnosticsSpec` |
| The archive of the plugin that `:xdl-lang` publishes: its entries, its `LICENSE` and the executable bits | `PluginArchiveSpec` |
| How the archive reaches the test task | `tasks.test` in `build.gradle.kts`; the archive itself in `agents/skills/build.gradle.kts` |
| Why the skills and the tree-sitter examples are inputs of the test task | the comments at the inputs of `tasks.test` in `build.gradle.kts` |
| The skill evals, why `check` does not run them, and when they fail | the region "Skill evals" of `build.gradle.kts`; `agents/skills/EVALS.md` |

## Build and test

```sh
./gradlew :agent-skills-tests:test
```

The skill evals are manual tasks, which `check` does not run: `skillEvals`, and its part
`behaviorEvals`, which runs the harness of `agents/skills/evals-harness/` for `xdl-authoring`.
`skillEvals` also runs the edit planner eval, `:edit-planner-eval:agentEvals`, when the
`evalApiKeyFile` Gradle property or `ANTHROPIC_API_KEY` is set. They run `claude` and `python3`
from the `PATH` of the Gradle daemon, and cost model usage and time. `agents/skills/EVALS.md`
describes the evals and their harnesses.
