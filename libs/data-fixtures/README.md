# data-fixtures

The golden scenarios of the parser of the configuration language, their loader, and `Dumper`, the
text form of the AST that a valid scenario holds. A golden scenario is a configuration source with
the AST or the errors that its parse must give. The tests of `:xdl-data` compare each scenario with the
parse of its source. Other modules read the valid ones as sources that the parser accepts. This
README is for a maintainer of the module. The configuration language is specified in the root
[`README.md`](../../README.md), which the comments of the scenario files cite by heading. Its `///`
doc comments are specified in [`docs/specs/xdl-doc-comments.md`](../../docs/specs/xdl-doc-comments.md),
and a list of defaults rules and the compound and qualified block heads in
[`docs/specs/defaults-as-typed-data.md`](../../docs/specs/defaults-as-typed-data.md). The comments
cite these two specs by section.

The public surface is `Scenario`, `ScenarioLoader` and `Dumper`, in `src/main/kotlin/xdl/data/`.
The scenarios are in the YAML files of `src/main/resources/data-scenarios/`, one file per topic,
such as `map-values.yaml` or `errors-syntax.yaml`.

Dependencies: `:xdl-data` and snakeyaml, both `api`. The module is a plain-JVM Kotlin module
(`xdl.kotlin-module`), not test fixtures of `:xdl-data`, for the reason that the `Deliberate:` in
`build.gradle.kts` gives. Nothing is published.

## Where the facts are

| Fact | Home |
|---|---|
| A golden scenario, and the two texts that it may expect | `Scenario`, `Scenario.Ast` and `Scenario.Errors` in `Scenario.kt` |
| The AST text of a valid scenario, and why `Dumper` is in this module | `Dumper` |
| Why a node's `///` run is written in a `docs:` section | `dumpDocComment` in `Dumper.kt` |
| The error text of an invalid scenario | `ErrorFormatter` in `:xdl-data`'s tests |
| The format of a scenario file, and the exceptions of a malformed one | `ScenarioLoader.loadFile` |
| Which files are read, and in which order | `ScenarioLoader.loadAll` |
| Why the resource directory's name differs from that of `:schema-fixtures` | the comment on `resourceRoot` in `loadAll` |
| How the files are listed from a directory and from the module's jar | the comment in `listResourceFiles` |

## Adding a scenario

A scenario is a new entry in the YAML file of its topic. A new `.yaml` file in the directory is
read by `loadAll` with no change of code. The scenarios are written by hand; no flag writes them
again. For a valid scenario whose `ast:` differs from the dump of its source, `GoldenSpec`, in
`:xdl-data`'s tests, fails with that dump after `but was:`. The same holds for the `errors:` of an
invalid scenario. Checked by hand against the source, the text after `but was:` is the scenario's
expectation.

Comments in other modules cite some scenarios by file and name, so before a scenario is renamed or
moved, search the repository for its name. A test of another module asserts how many valid
scenarios `doc-comments.yaml` holds, and a search for that file name finds it.

Each valid scenario is also a corpus test of the tree-sitter grammar `tree-sitter/tree-sitter-xdl`.
`./gradlew :tree-sitter:run` writes the corpus again from the valid scenarios, into
`tree-sitter/tree-sitter-xdl/test/corpus/from-data-goldens/`, one corpus file for each scenario
file that holds a valid scenario. The corpus files it writes, a new one included, are committed
with the scenario. CI fails on a committed corpus file that is out of date.
`./gradlew :tree-sitter:test` runs `tree-sitter test` over the corpus when the `tree-sitter` CLI
is installed (`tree-sitter/README.md`, "Toolchain"). A failing entry means that the grammar, or
`XdlTranslator` in `:tree-sitter`, does not mirror the Kotlin parser on its source.

## Build and test

The module has no tests of its own, so `./gradlew :data-fixtures:check` only builds it. Its
scenarios, its loader and `Dumper` are tested by `./gradlew :xdl-data:test`, whose `GoldenSpec` loads
every scenario and compares it with the parse of its source. `:xdl-data` is a multiplatform module
whose tests run on the JVM only, in `jvmTest`, and its `test` task is an alias of `jvmTest`. A
`--tests` filter goes to `:xdl-data:jvmTest`, as in `./gradlew :xdl-data:jvmTest --tests '*GoldenSpec*'`.
A change of the loader also reaches other modules, in their tests and in
`./gradlew :tree-sitter:run`. A change of `Dumper` also reaches the tests that its `Deliberate:`
names.
