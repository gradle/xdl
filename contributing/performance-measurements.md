# Performance measurements

In this file we collect the procedure that measures the configuration time, and the time of an IDE sync, of one large
Gradle build written three times, in the Kotlin DSL, in the Groovy DSL and in XDL. A maintainer follows it to reproduce
the comparison for a commit of gradle/gradle and a commit of this repository. The script of the procedure is
`perf/gradle-configuration/measure.py`, and its scenarios are `perf/gradle-configuration/java-extra-large.scenarios`.

## What is measured

The testbed is the repository gradle/bt-performance-templates. Three of its builds describe one workload: 8,190 projects,
6,237 `include` entries, 81,496 project dependencies and a graph of 24,570 tasks.

| Build | DSL | Its build logic, in the included build `build-logic` |
|---|---|---|
| `java-extra-large-kts` | Kotlin DSL | A precompiled script plugin, which calls a Java class |
| `java-extra-large` | Groovy DSL | A precompiled script plugin, which calls a Java class |
| `java-extra-large-xdl` | XDL | A declarative plugin: a schema, a plugin descriptor and a reaction in Java |

One Gradle distribution runs the three builds: the one that gradle/gradle builds with XDL support. So the DSL is the
only variable of a comparison.

Every measured build but an IDE sync and a run of `xdl-gradle-sync` runs `classes --dry-run`, which configures every
project and computes the task graph, and executes no task. Its daemon has a 6 GiB heap and 8 workers. The testbed asks
for a 32 GiB heap, which the script overrides. The result of a series is the median of the total time of its measured
builds. Where Gradle Profiler runs the series, the report also gives the median of the configuration phase, the build
operation `ConfigureBuild`.

| Scenario | The state before a measured build | Warm-ups and measured builds |
|---|---|---|
| `firstUse` | No Gradle user home, no cache of the build, no output of `build-logic`; a new daemon | 0 and 3 |
| `buildLogicChange` | A change of the ABI of a Java class of `build-logic`; a new daemon; no configuration cache | 2 and 5; Kotlin DSL 1 and 3 |
| `buildLogicChangeIP` | The same, with isolated projects | 2 and 5; Groovy DSL 3 and 5; Kotlin DSL 1 and 3 |
| `cachedScripts` | The compiled scripts in the Gradle user home; a new daemon; no configuration cache | 2 and 5; XDL twice |
| `warmDaemonIP` | A warm daemon; isolated projects; the configuration cache entry deleted | 5 and 10 |
| `ideSync` | A warm daemon; no configuration cache; no isolated projects | 2 and 5; XDL twice |
| `xdlGradleSyncFirstUse` | As `firstUse`; XDL only | 0 and 3 |
| `cachedScripts3g` | As `cachedScripts`, with a 3 GiB heap; Kotlin DSL and XDL only | 2 and 5 |

`cachedScripts3g` is not in a default run.

A measured build of `ideSync` is a fetch of the model `org.gradle.tooling.model.idea.IdeaProject` over the Tooling
API, which configures every project and builds the model of each. It stands for the part of an IDE sync that Gradle
does: no IDE runs, and the model builders that an IDE adds to a build do not run.

For XDL, an IDE also runs `xdl-gradle-sync sync` on the build, the program in `tools/bin` of the distribution that
writes the schemas of the build for the language server. After the series of `ideSync`, the script times it on the XDL
build, 3 warm-ups and 10 runs with a warm daemon. The report has two rows for the IDE sync. "IDE sync, project model" is
the fetch of the model alone. "IDE sync, project model and xdl-gradle-sync" adds, for XDL, the median of
`xdl-gradle-sync` to the median of the fetch, as for the two run one after the other; the Kotlin DSL and the Groovy DSL
have the times of the first row.

A measured run of `xdlGradleSyncFirstUse` is `xdl-gradle-sync sync` alone on the XDL build, in the state of a new
checkout, with no fetch of the model. Its Gradle user home holds only a `gradle.properties` with the JVM arguments. What
the program writes is all that the language server reads to assist in the files of the build: its diagnostics, its
effective view and its catalog of the schemas need no IDE sync.

The daemon of `xdl-gradle-sync` has the 6 GiB heap of the measured builds, and
the number of workers that Gradle chooses.

A run can also take CPU captures of the XDL build, which a default run does not. A capture is one build of
`buildLogicChange` under async-profiler, which Gradle Profiler downloads at its first use. The report gives the share
of the CPU samples of the build whose stack holds a frame of a kind of code.

The script tells the code of XDL from other code by the jar that ships a class, and not by the name of a package, so
that a renamed package needs no change. It reads the packages of the jars in `lib/` of the distribution, into
`cpu-shares/code-origins.json` of the work directory. A frame is of XDL code when its package is of a jar named
`xdl-*` or `gradle-xdl-*`: the toolkit of this repository and the Gradle integration. It is of a plugin when its
package is of no jar of the distribution and not of the JDK: the build logic of the build, and its dependencies. The
command fails when the distribution has no such jar of XDL code.

| Share | The stacks it counts |
|---|---|
| XDL code | A frame of XDL code, but for the stacks of the plugin code that XDL calls |
| The lexers, the parsers and the AST | Of those, a frame of a package of the jars `xdl-text`, `xdl-schema` or `xdl-data` |
| The code of plugins that XDL code calls | After the last frame of XDL code, a frame of a plugin, such as the reaction of a declarative plugin, or a frame of `DefaultPluginManager`, by which Gradle applies a plugin |
| Dependency resolution | A frame of `org.gradle.api.internal.artifacts`, `org.gradle.internal.component` or `org.gradle.internal.resolve` |
| Execution plan | A frame of `org.gradle.execution.plan` |
| Dependency resolution in the execution plan | A stack of both of the two kinds above |

A reaction of a plugin, and a plugin that XDL code applies, do the work that they do when a script of another DSL calls
them, so their stacks are not the cost of XDL. The XDL code that a reaction calls back is counted as XDL code. Apart
from that, a share counts a sample for every kind of code on its stack, so the shares do not add up, and the share of
XDL code holds the work of the platform code that XDL calls, such as the reading of a file. The reasons for the shape of
a scenario are in the comments of the scenario file, those of the first use at `Run.first_use` in the script, and those
of the runs of `xdl-gradle-sync` at `Run.xdl_gradle_sync` and `Run.xdl_gradle_sync_first_use`.

## What a run needs

- A checkout of gradle/gradle at the branch of the integration, `bamboo/xdl-integration/i`.
- A checkout of this repository at the commit to measure.
- A checkout of gradle/bt-performance-templates at `main`. The script changes files of this checkout while it runs:
  Gradle Profiler edits the Java class of a build-logic change and restores it, and the builds write their `.gradle`
  and `build` directories.
- A JDK 17, named by `JAVA_HOME` or by `--java-home`. The daemons of the measured builds run on it.
- [Gradle Profiler](https://github.com/gradle/gradle-profiler) 0.26.0 or later on the `PATH`, and Python 3.9 or later.
- A machine with 16 GiB of memory or more, with nothing else running, for about 5 hours. The first use of the Kotlin
  DSL and of the Groovy DSL resolves the dependencies of `build-logic` from the network.
- About 15 GiB of free disk space. On a file system with a fixed number of inodes, a build-logic series of the Kotlin
  DSL or of the Groovy DSL needs 1.5 million free inodes, and the script fails the series before it starts when fewer are free.

## The steps

Run the commands from the root of this repository.

### 1. Build the distribution

```shell
perf/gradle-configuration/measure.py dist --gradle <gradle checkout> --install <distribution dir>
```

The command runs `./gradlew --include-build <this checkout> install` in the gradle/gradle checkout, so the
distribution holds the toolkit of this checkout and not the version that gradle/gradle pins
(`platforms/dsl/docs/xdl/gradle-scripting-language.md` §8, "Building against an XDL checkout"). `--xdl` names another
XDL checkout. The command writes `xdl-perf-sources.json` into the installation, with the commit of each of the two
checkouts, and whether a checkout had uncommitted changes. A report takes the two commits from that file.

### 2. Measure

```shell
perf/gradle-configuration/measure.py run --distribution <distribution dir> --testbed <testbed checkout> \
  --work-dir <work dir>
```

Name a work directory outside the three checkouts. The command refuses one inside the testbed, but for a `profile-out*`
directory, which the testbed ignores. The work directory takes the results, the logs and the two Gradle user homes of
the run. The command runs the series one after another, in this order: the cold series, the build-logic series, the warm
series, the IDE sync series with the runs of `xdl-gradle-sync`, the first use of `xdl-gradle-sync`, then the first use
of each DSL. XDL takes the cold series and the IDE sync series twice, before and after the other two DSLs, so that the
report shows how far the machine drifted over the stage. Before a build-logic series of the Kotlin DSL or of the Groovy
DSL, the command removes the compiled scripts from the Gradle user home, since each such build writes the compiled
scripts of every project again.

A series that failed does not stop the run, nor does a run of `xdl-gradle-sync` that failed. The command names what
failed at its end and exits with 1.

A series that has measured builds in the work directory is not measured again, so the same command resumes a run that
stopped. Nor is a run of `xdl-gradle-sync` with a row in `xdl-gradle-sync.csv` or in `first-use.csv` beside it timed
again, but the warm-ups of the first run again. The command refuses a work directory that holds results of another
distribution, of another build of the distribution at the same path, or of another commit of the testbed. Options narrow
a run:

- `--scenarios firstUse,cachedScripts` measures only the scenarios it names.
- `--also cachedScripts3g` adds a scenario to the default ones.
- `--dsls xdl,groovy` measures only the DSLs it names.
- `--first-use-runs 5` sets the builds of a first use per DSL, and the first-use runs of `xdl-gradle-sync`.
- `--cpu-captures 3` takes the CPU captures of the XDL build, after the series.

### 3. Read the report, and commit it

`run` ends with the report, and `measure.py report --work-dir <work dir>` writes it again. `--out <dir>` of either
command names where the three files of the report go, the work directory by default:

| File | Content |
|---|---|
| `report.json` | For a tool: the commits, the JDK, the machine, and for each scenario and DSL the median, the range and the time of every measured build, and the CPU shares of each capture |
| `report.md` | The table of the comparison, with what was measured |
| `report.svg` | The chart of the medians, which `report.md` shows |

The report holds no path of the machine, so that it can be committed. A measurement that a document cites is
committed under `perf/gradle-configuration/results/<date>/`:

```shell
perf/gradle-configuration/measure.py report --work-dir <work dir> --out perf/gradle-configuration/results/<date>
```

The raw results stay in the work directory, which is not committed:

| File | Content |
|---|---|
| `run.json` | The distribution, the commits, the JDK, the version of Gradle Profiler and the machine, with their paths |
| `series/<series>/` | The output of Gradle Profiler for a series: `benchmark.json`, `benchmark.html`, `profile.log` |
| `first-use/` | `first-use.csv`, with the size of the Gradle user home after each build, and the log of each build |
| `xdl-gradle-sync/` | `xdl-gradle-sync.csv` and `first-use.csv`, with the time of each run of `xdl-gradle-sync` with a warm daemon and at a first use, and the log of each run |
| `cpu-shares/code-origins.json` | The packages of the jars of the distribution, by which a report tells the code of XDL |
| `cpu-shares/capture-<n>/` | The output of Gradle Profiler for a CPU capture: the flame graphs, the stacks and the JFR file |

A ratio of two medians compares two DSLs on one machine in one run. The times of two machines, or of two runs on
days apart, do not compare: compare the ratios, and measure both sides again for a claim about a change.

## What the procedure leaves out

- The benchmarks of the language: the JMH benchmarks of `:benchmark` (`libs/benchmark/README.md`), and those of
  `xdl-benchmark` in gradle/gradle.

## Reference measurement

The measurement of 2026-12-07, on an Apple M2 Max with 12 CPUs and 64 GiB, macOS 26, OpenJDK 17.0.21 and Gradle
Profiler 0.26.0. Gradle 9.10.0 from gradle/gradle `cf10aeb0bc20` of `bamboo/xdl-integration/i`, with XDL at the code of
the first commit of this repository, and the testbed at `1b0b699aa`.

| Scenario | Kotlin DSL | Groovy DSL | XDL | Kotlin DSL / XDL | Groovy DSL / XDL |
|---|---|---|---|---|---|
| First use | 6m42s | 5m04s | 30.6s | 13.1× | 9.9× |
| Build-logic change | 3m32s | 3m28s | 25.6s | 8.3× | 8.1× |
| Build-logic change, isolated projects | 3m30s | 1m00s | 30.0s | 7.0× | 2.0× |
| Cold daemon, cached scripts | 42.0s | 45.4s | 24.6s | 1.7× | 1.9× |
| Warm daemon, CC miss, isolated projects | 20.0s | 20.6s | 21.1s | 0.9× | 1.0× |
| IDE sync, project model | 2m35s | 2m15s | 2m17s | 1.1× | 1.0× |
| IDE sync, project model and xdl-gradle-sync | 2m35s | 2m15s | 2m23s | 1.1× | 0.9× |
| xdl-gradle-sync alone, first use | – | – | 18.4s | – | – |
| Cold daemon, cached scripts, 3 GiB heap | 1m57s | – | 25.4s | 4.6× | – |

![The chart of the reference measurement](../perf/gradle-configuration/results/2026-12-07/report.svg)

The two cold series of XDL, before and after the other two DSLs, gave 23.6s and 24.7s. A first use left a Gradle user
home of 984 MiB for the Kotlin DSL, 558 MiB for the Groovy DSL and 191 MiB for XDL. The configuration phase of each
series and the time of every measured build are in `perf/gradle-configuration/results/2026-12-07/`.

The rows of the IDE sync and of `xdl-gradle-sync` were measured on 2026-12-10, with the same distribution, testbed and
machine. The median of `xdl-gradle-sync` was 6.1s, over 10 runs of 5.8s to 6.5s. The two IDE sync series of XDL gave
2m58s and 2m15s: the first three fetches of the first series took about 3m10s and its last two about 2m10s, and the
fetches of the second took 2m09s to 2m19s (cause of the slow fetches not recorded). The configuration phase of a fetch
was 6s to 9s in the three DSLs, so the model building, which is the same work in the three, takes most of its time.

The CPU samples of an XDL build of `buildLogicChange`, the median of 3 captures of about 7,100 samples each:

| Stacks | Share of the CPU samples |
|---|---|
| XDL code | 2.6% |
| of which the lexers, the parsers and the AST | 0.1% |
| The code of plugins that XDL code calls, not counted as XDL code | 5.6% |
| Dependency resolution | 15.4% |
| Execution plan | 18.7% |
| of which dependency resolution | 11.9% |
