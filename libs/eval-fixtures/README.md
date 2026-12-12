# eval-fixtures

The golden harness of the evaluator, and the generators of its property tests. The harness is the
model of a golden scenario, its loader and its runner. The modules that depend on this one run
their golden scenarios with the runner, and draw the inputs of their property tests from the
generators. This README is for a maintainer of the module.

The public surface is `EvalScenario`, `EvalScenarioLoader`, `EvalScenarioRunner`, and the
generators of `CompositionArbs.kt` with the alphabets, types and values they draw from, in
`src/main/kotlin/xdl/eval/`. The module holds no scenario.

Dependencies: `:xdl-eval`, snakeyaml, kotest-assertions-core and kotest-property as `api`, and `:xdl-data`
as `implementation`. The module is a plain-JVM Kotlin module (`xdl.kotlin-module`), not test
fixtures of the multiplatform module `:xdl-eval`, for the reason that the `Deliberate:` in
`build.gradle.kts` gives. Nothing is published.

## Where the facts are

| Fact | Home |
|---|---|
| A golden scenario, the texts it holds, and the document name under which the diagnostics of each source are located | `EvalScenario` and its properties, in `EvalScenario.kt` |
| The expectation of a scenario, on which its path through the runner depends | `EvalScenario.Expectation` and its cases |
| The form of an expected dump, and of an expected text of diagnostics | `EffectiveDefinitionDumper` and `EvalErrorFormatter`, in `:xdl-eval` |
| The format of a scenario file, and the exceptions of a malformed one | `EvalScenarioLoader.loadFile` |
| Which files are read, from which classpath directory, and in which order | `EvalScenarioLoader.loadAll` |
| How the files are listed from a directory and from a jar | the comment in `listResourceFiles` |
| Why the runner is public, and why it takes the extraction and the composition of defaults as hooks | `EvalScenarioRunner` |
| The role of each hook | `CollectDefaults`, `BuildDefaults`, `ResolveContributors`, `RenderResolution` and `PresetResolverHook`, in `EvalScenarioRunner` |
| Why the preset resolver is a hook and not a value | the `Deliberate:` of `PresetResolverHook` |
| The path of a scenario, the texts that each path compares, the defaults of the hooks, and when each hook is called | `EvalScenarioRunner.run` |
| What the generators draw, why they are public, and why their alphabets are small | the file comment of `CompositionArbs.kt` |
| What the module takes from `:xdl-eval`, `:xdl-data` and kotest, and what the edge on `:xdl-data` leaves off the compile classpath of a dependent module | the comments at those dependencies in `build.gradle.kts` |

## Scenario vocabulary

`EvalScenarioLoader.loadFile` states the format of a scenario file: each key, the property of
`EvalScenario` that it is read into, and the rules among the keys. `EvalScenarioRunner.run` states
the path of a scenario, which its expectation chooses, and the texts that each path compares.

By design, the path of a scenario is explicit, in two rules:

- the runner fails a scenario whose run takes another path than its expectation names;
- the runner fails a scenario that holds an expectation its path does not compare, or a key that
  the loader does not read.

The code does not meet the second rule today; see the first `TODO` at `EvalScenarioRunner.run`.

## Adding a scenario

A scenario is an entry in a YAML file of the directory that `EvalScenarioLoader.loadAll` reads, in
the test resources of the module that runs it. A new file in that directory is read with no change
of code. The texts of a scenario are written by hand; the runner compares them and has no flag that
writes them. For the document names whose diagnostics the runner does not locate correctly today,
see the second `TODO` at `EvalScenarioRunner.run`.

## Build and test

The module has no tests of its own, so `./gradlew :eval-fixtures:check` only builds it. The tests
of the modules that depend on it run its loader, its runner and its generators. To test a change of
the module, run the tests of those modules, which a search of the build scripts for
`project(":eval-fixtures")` finds.
