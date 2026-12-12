# schema-fixtures

The golden scenarios of the schema parser, and the loader that reads them. A golden scenario is a
schema source with the AST or the errors that its parse must give. The tests of `:xdl-schema` compare
each scenario with the parse of its source. Other modules read the valid ones as sources that the
parser accepts. This README is for a maintainer of the module. The schema language is specified in
the root [`README.md`](../../README.md), which the comments of the scenario files cite by heading.

The public surface is `Scenario` and `ScenarioLoader`, in `src/main/kotlin/xdl/schema/`. The
scenarios are in the YAML files of `src/main/resources/schema-scenarios/`, one file per topic, such
as `unions.yaml` or `errors-syntax.yaml`.

Dependencies: `:xdl-schema` and snakeyaml, both `api`. The module is a plain-JVM Kotlin module
(`xdl.kotlin-module`), not test fixtures of the multiplatform module `:xdl-schema`, for the reason
that the `Deliberate:` in `build.gradle.kts` gives. Nothing is published.

## Where the facts are

| Fact | Home |
|---|---|
| A golden scenario, and the two texts that it may expect | `Scenario`, `Scenario.Ast` and `Scenario.Errors` in `Scenario.kt`; `Dumper` and `ErrorFormatter` in `:xdl-schema`'s tests |
| The format of a scenario file, and the exceptions of a malformed one | `ScenarioLoader.loadFile` |
| Which files are read, and in which order | `ScenarioLoader.loadAll` |
| Why the resource directory's name differs from that of `:data-fixtures` | the comment on `resourceRoot` in `loadAll` |
| How the files are listed from a directory and from the module's jar | the comment in `listResourceFiles` |

## Adding a scenario

A scenario is a new entry in the YAML file of its topic. A new `.yaml` file in the directory is
read by `loadAll` with no change of code. The scenarios are written by hand; no flag writes them
again. For a new scenario of `refinements.yaml`, `SnapshotRefinements` in `:xdl-schema`'s tests prints
the AST text of the sources it lists (`libs/schema/README.md`, "Build and test"). Comments in other
modules cite some scenarios by file and name, so before a scenario is renamed or moved, search the
repository for its name.

Each valid scenario is also a corpus test of the tree-sitter grammar `tree-sitter/tree-sitter-xdls`.
`./gradlew :tree-sitter:run` writes the corpus again from the valid scenarios, into
`tree-sitter/tree-sitter-xdls/test/corpus/from-schema-goldens/`, one corpus file for each scenario
file that holds a valid scenario. The corpus it writes is committed with the scenario, and CI fails
on a committed corpus file that is out of date. `./gradlew :tree-sitter:test` runs
`tree-sitter test` over the corpus when the `tree-sitter` CLI is installed (`tree-sitter/README.md`,
"Toolchain"). A failing entry means that the grammar, or `XdlsTranslator` in
`:tree-sitter`, does not mirror the Kotlin parser on its source.

## Build and test

The module has no tests of its own, so `./gradlew :schema-fixtures:check` only builds it. Its
scenarios and its loader are tested by `./gradlew :xdl-schema:test`, whose `GoldenSpec` loads every
scenario and compares it with the parse of its source. A `--tests` filter goes to
`:xdl-schema:jvmTest`, as in `./gradlew :xdl-schema:jvmTest --tests '*GoldenSpec*'`. A change of the
loader also reaches the other modules that read the scenarios, in their tests and in
`./gradlew :tree-sitter:run`.
