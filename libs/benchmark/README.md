# benchmark

The JMH benchmarks of the parsers, the registry build and the evaluator (`EvaluationBenchmark`), the
composition of defaults (`CompositionBenchmark`) and the invocation of presets (`PresetBenchmark`).
A maintainer of those paths runs them before and after a change, to compare the two. Each benchmark
reads its input from a generator of this module. This README is for a maintainer of the module.

The benchmarks are in `src/jmh/kotlin/`, the source set of the `me.champeau.jmh` plugin. The
generators, `BenchmarkCorpus`, `CompositionCorpus` and `PresetCorpus`, are in `src/main/kotlin/`,
with `BatchEvaluator`, the parallel evaluation that `EvaluationBenchmark` measures in its
`batchEvaluate`. Why they are not in `src/jmh/` is the first comment of `build.gradle.kts`.

Dependencies: `:xdl-schema`, `:xdl-data`, `:xdl-eval` and `:xdl-defaults`, all `implementation`, and Kotest for the
tests. What the module takes from each is in the comments in `build.gradle.kts`, with why the
version of JMH is the version catalog's. The module is a plain-JVM module (`xdl.kotlin-module`), so
it takes the `jvm` variant of each multiplatform module that it depends on. Nothing is published,
and no module depends on this one.

## Run the benchmarks

```bash
./gradlew :benchmark:jmh
```

The `jmh` task runs every benchmark, with each parameter at the value of its `@Param` annotation,
and writes the results to `libs/benchmark/build/results/jmh/results.txt`. To run some of them, or
with other parameters, build the jar of the benchmarks and run it with the options of JMH:

```bash
./gradlew :benchmark:jmhJar
java -jar libs/benchmark/build/libs/benchmark-jmh.jar -h        # every option of JMH
java -jar libs/benchmark/build/libs/benchmark-jmh.jar -l        # the benchmark methods
java -jar libs/benchmark/build/libs/benchmark-jmh.jar EvaluationBenchmark.evaluateConfigsOnly
java -jar libs/benchmark/build/libs/benchmark-jmh.jar PresetBenchmark -p chainDepth=0,1,2,4
java -jar libs/benchmark/build/libs/benchmark-jmh.jar CompositionBenchmark -prof gc
```

A change to the evaluation of one configuration is measured by `EvaluationBenchmark.evaluateConfigsOnly`, which
leaves out the build of the registry.

A name argument is a regular expression over the names of the benchmark methods. `-p` gives a
parameter a list of values, separated by commas, and JMH runs each of them. A benchmark that does
not declare the parameter ignores it. The parameters are:

- `EvaluationBenchmark`: `schemaCount` and `configCount`;
- `CompositionBenchmark`: `contributors` and `keys`;
- `PresetBenchmark`: `presetCount`, `usageCount`, `chainDepth` and `refineDepth`. The values that
  `PresetCorpus.generate` rejects are in its doc comment.

The annotations of each benchmark class set its forks, its warm-up and its measurement, which
`-f`, `-wi` and `-i` replace. `-prof gc` adds the allocation of each operation to the results.
`BatchEvaluator` takes another target size of a task from a system property (`TARGET_CHUNK`),
which reaches the forked JVM through `-jvmArgsAppend`:

```bash
java -jar libs/benchmark/build/libs/benchmark-jmh.jar EvaluationBenchmark.batchEvaluate \
  -jvmArgsAppend -Dxdl.bench.targetChunk=32
```

## Test the generators

`./gradlew :benchmark:test` runs the tests. They check that each generator writes inputs that
build and evaluate with no error, and that `BatchEvaluator` gives the results of a sequential
evaluation. What each test class checks is in its doc comment, in `src/test/kotlin/xdl/benchmark/`.

The tests do not compile `src/jmh/`, and neither does `check`. `./gradlew :benchmark:jmhClasses`
compiles it. The `jmhJar` and `jmh` tasks also run the bytecode generator of JMH over it. The
generator rejects a benchmark class that it cannot use, such as a final one (see
`EvaluationBenchmark`).

A new benchmark is an `open` class in `src/jmh/kotlin/xdl/benchmark/`. Its input comes from a
generator in `src/main/kotlin/`, which a test class in `src/test/kotlin/` checks.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment. A
comment or a spec that records a measurement made with one of these benchmarks names it as its
method where the benchmark was recorded (`contributing/code-comments.md`, rule 4.3). A search for
the name of a benchmark finds them.

| Fact | Home |
|---|---|
| The measured methods of the evaluator benchmark, and those that build the registry inside the measurement | `EvaluationBenchmark` |
| The corpus of the evaluator benchmark: what each schema declares, the shapes of a configuration, and the same texts for the same counts | `BenchmarkCorpus`, with its `generate`, `schemaSource` and `configSource` |
| The parallel evaluation of a batch: its pool, the size of a task, and the order in which it passes the results | `BatchEvaluator`, with its `TARGET_CHUNK`, `taskCount` and `eval` |
| The measured methods of the composition benchmark, and the code that each one reaches | `CompositionBenchmark` |
| The corpus of the composition benchmark: its contributors, and why they compose with no poison | `CompositionCorpus`; `docs/specs/composable-defaults-spec.md` §6.4 and §7 |
| The choice of the fold that the composition benchmark measured, and what its corpus does not hold | `docs/specs/composable-defaults-spec.md` §12.15 |
| The measured methods of the preset benchmark, what the difference between the usages and their direct twins compares, and the two kinds of chain | `PresetBenchmark`; `docs/specs/presets-spec.md` §6, §14, §17.3 and §17.5 |
| The corpus of the preset benchmark: its host document, the chains of references and of refinements, why the two depths do not combine, the usages and their direct twins | `PresetCorpus`, with its `chainedSchemaSource`, `hostSource`, `appendReferenceChain`, `appendRefinementChain`, `usageSource` and `directSource`; `docs/specs/presets-spec.md` §0 |
| The recorded readings of the preset benchmark | `docs/specs/presets-spec.md` §14 |
| The layer at which the preset benchmark invokes the presets, which is not a layer of its resolution | the `TODO` in `PresetBenchmark.setUp`, against the contract of `presetResolver` in `:xdl-defaults` |
| Why each benchmark class is `open` | `EvaluationBenchmark` |
| Why the generators are in `src/main/`, what the module takes from each dependency, and the version of JMH | the comments in `build.gradle.kts` |
| What each test class checks | its doc comment, in `src/test/kotlin/xdl/benchmark/` |
