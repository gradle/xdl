# Performance measurements

In this file we collect the procedure that measures the configuration time, the time of an IDE sync and the time of a
build-file sync, of one large Gradle build written three times, in the Kotlin DSL, in the Groovy DSL and in XDL. A
maintainer follows it to reproduce the comparison for a commit of gradle/gradle and a commit of this repository. The
script of the procedure is `perf/gradle-configuration/measure.py`, and its scenarios are
`perf/gradle-configuration/java-extra-large.scenarios`.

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

Every measured build but an IDE sync and a build-file sync runs `classes --dry-run`, which configures every
project and computes the task graph, and executes no task. Its daemon has a 6 GiB heap and 8 workers. The testbed asks
for a 32 GiB heap, which the script overrides. The result of a series is the median of the total time of its measured
builds. Where Gradle Profiler runs the series, the report also gives the median of the configuration phase, the build
operation `ConfigureBuild`. The report gives no configuration phase for `ideSyncIP`: a sync that reuses the
configuration cache entry runs none, and Gradle Profiler then gives the phase of an earlier build.

| Scenario | The state before a measured build | Warm-ups and measured builds |
|---|---|---|
| `firstUse` | No Gradle user home, no cache of the build, no output of `build-logic`; a new daemon | 0 and 3 |
| `buildLogicChange` | A change of the ABI of a Java class of `build-logic`; a new daemon; no configuration cache | 2 and 5; Kotlin DSL 1 and 3 |
| `buildLogicChangeIP` | The same, with isolated projects | 2 and 5; Groovy DSL 3 and 5; Kotlin DSL 1 and 3 |
| `cachedScripts` | The compiled scripts in the Gradle user home; a new daemon; no configuration cache | 2 and 5; XDL twice |
| `warmDaemonIP` | A warm daemon; isolated projects; the configuration cache entry deleted | 5 and 10 |
| `ideSyncIPFirstUse` | As `firstUse`, with isolated projects | 1 and 3 |
| `ideSyncIPBuildLogicChange` | A warm daemon; isolated projects; a change of the ABI of a Java class of `build-logic` | 2 and 5; Groovy DSL 3 and 5; Kotlin DSL 1 and 3 |
| `ideSyncIPSettingsEdit` | A warm daemon; isolated projects; an edit of the settings file | 3 and 10 |
| `ideSyncIPMiss` | A warm daemon; isolated projects; the configuration cache entry deleted | 2 and 5 |
| `ideSyncIPProjectEdit` | A warm daemon; isolated projects; an edit of the build file of one project | 3 and 10 |
| `ideSyncIP` | A warm daemon; isolated projects; no change, so that the configuration cache entry is reused | 2 and 5 |
| `ideSync` | A warm daemon; no configuration cache; no isolated projects | 2 and 5; XDL twice |
| `buildFileSyncFirstUse` | As `firstUse`; Kotlin DSL and XDL only | 0 and 3 |
| `buildFileSyncIPFirstUse` | As `firstUse`, with isolated projects; Kotlin DSL and XDL only | 0 and 3 |
| `buildFileSyncIPSettingsEdit` | As `ideSyncIPSettingsEdit`; Kotlin DSL and XDL only | 3 and 10 |
| `buildFileSyncIPMiss` | As `ideSyncIPMiss`; Kotlin DSL and XDL only | 3 and 10 |
| `buildFileSyncIPProjectEdit` | As `ideSyncIPProjectEdit`; Kotlin DSL and XDL only | 3 and 10 |
| `buildFileSyncIP` | As `ideSyncIP`; Kotlin DSL and XDL only | 3 and 10 |
| `buildFileSync` | As `ideSync`; Kotlin DSL and XDL only | 3 and 10; Kotlin DSL 2 and 5 |
| `cachedScripts3g` | As `cachedScripts`, with a 3 GiB heap; Kotlin DSL and XDL only | 2 and 5 |

`cachedScripts3g` is not in a default run.

A measured build of a scenario whose name starts with `ideSync` is a fetch of the model
`org.gradle.tooling.model.idea.IdeaProject` over the Tooling API, which configures every project and builds the model of
each. It stands for the part of an IDE sync that Gradle does: no IDE runs, and the model builders that an IDE adds to a
build do not run. Gradle Profiler runs these series, but for the two with an edit, which it has no mutator for. For
those, the script makes each edit and asks `ModelFetchClient.java`, beside the script, for the model, over one
connection of the Tooling API.

A measured run of a scenario whose name starts with `buildFileSync` is a build-file sync: the step that gives an editor
what it needs to assist in the build files. The report gives its time in rows of its own, and adds it to no fetch of
`IdeaProject`. What the step is differs by DSL:

- For XDL, it is `xdl-gradle-sync sync` on the XDL build, the program in `tools/bin` of the distribution that writes
  the schemas of the build for the language server. An IDE runs it for an XDL build beside the fetch of `IdeaProject`:
  the two are separate clients of the Tooling API, which an IDE can run at the same time. What the program writes is
  all that the language server reads to assist in the files of the build: its diagnostics, its effective view and its
  catalog of the schemas need no fetch of a model. The script times the program. Its daemon has the 6 GiB heap of the
  measured builds, and the number of workers that Gradle chooses.
- For the Kotlin DSL, it is a fetch of the model `org.gradle.tooling.model.kotlin.dsl.KotlinDslScriptsModel` over the
  Tooling API, which holds the class path, the source path and the implicit imports of every script of the build. The
  fetch runs the task `prepareKotlinBuildScriptModel`, and its daemon has the system property
  `org.gradle.kotlin.dsl.provider.mode=classpath`, with which Gradle goes on after a script that fails.
  `ModelFetchClient.java` makes the fetch, over a connection of the Tooling API that stays open in a series with a warm
  daemon, and the script times it. An IDE gets this model in its sync, with the models of the projects (request of an
  IDE not recorded), so a user of the IDE waits for more than this fetch.
- For the Groovy DSL, the report has no result. The model that Gradle has for its scripts,
  `org.gradle.tooling.model.dsl.GradleDslBaseScriptModel`, holds only the class path of the Gradle API and the implicit
  imports. It is the same for every build of one Gradle version, and Gradle builds it with no script evaluated. An IDE
  takes the rest from model builders of its own, which the procedure does not run: IntelliJ IDEA 2026.3.1 ships
  `GradleExtensions` and `GradleBuildScriptClasspathModel` (their use in a sync not recorded).

The two edits are these:

- The edit of one project appends a comment line to the build file of the project `:module01:module02`, with another
  text before each measured build.
- The edit of the settings file is, for XDL, an edit of its `plugins` list: it adds the plugin `declarative-plugins`,
  which the distribution ships, and removes it before the next measured build. The schemas of the build change with
  the list. For the Kotlin DSL and the Groovy DSL it appends a comment line, as the edit of one project does: their
  builds have no plugin to add that needs no change of the testbed.

The script restores the edited file after a series.

In `ideSyncIPFirstUse`, `buildFileSyncFirstUse` and `buildFileSyncIPFirstUse`, the Gradle user home holds only a
`gradle.properties` with the JVM arguments, and no build of Gradle runs before the measured one. With
`--gradle-properties`, the `gradle.properties` of a first use also holds the lines of that option, and `firstUse` then
has a Gradle user home with only that file.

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
of the runs of `xdl-gradle-sync` at `Run.xdl_gradle_sync` and `Run.xdl_gradle_sync_first_use`, those of the fetches of
the script models at `Run.script_models` and `Run.script_models_first_use`, and those of a series with an edit at
`Run.edit_series`.

## What a run needs

- A checkout of gradle/gradle at the branch of the integration, `bamboo/xdl-integration/i`.
- A checkout of this repository at the commit to measure.
- A checkout of gradle/bt-performance-templates at `main`. The script changes files of this checkout while it runs:
  Gradle Profiler edits the Java class of a build-logic change and restores it, the script edits a build file or the
  settings file in a series with an edit and restores it, and the builds write their `.gradle` and `build` directories.
- A JDK 17, named by `JAVA_HOME` or by `--java-home`. The daemons of the measured builds run on it.
- [Gradle Profiler](https://github.com/gradle/gradle-profiler) 0.26.0 or later on the `PATH`, and Python 3.9 or later.
- A machine with 16 GiB of memory or more, with nothing else running, for about 8 hours. The first use of the Kotlin
  DSL and of the Groovy DSL resolves the dependencies of `build-logic` from the network. Where the JDK takes a proxy
  from the system that asks for credentials, `--gradle-properties` passes the proxy settings to the builds.
- About 15 GiB of free disk space. On a file system with a fixed number of inodes, a build-logic series of the Kotlin
  DSL or of the Groovy DSL needs 1.5 million free inodes, and the script fails the series before it starts when fewer
  are free.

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
series, the IDE sync series, the runs of `xdl-gradle-sync`, the fetches of the script models, the series with an edit,
the first use of a build-file sync, then the first use of each DSL. XDL takes the cold series and the series of
`ideSync` twice, before and after the other two DSLs, so that the report shows how far the machine drifted over the
stage. Before a build-logic series of the Kotlin DSL or of the Groovy DSL, the command removes the compiled scripts from
the Gradle user home, since each such build writes the compiled scripts of every project again.

A series that failed does not stop the run, nor does a run of `xdl-gradle-sync` that failed. The command names what
failed at its end and exits with 1.

A series that has measured builds in the work directory is not measured again, so the same command resumes a run that
stopped. Nor is a run of `xdl-gradle-sync` with a row in a table of `xdl-gradle-sync/` timed again, but the warm-ups run
again. Nor is a first-use fetch of the script models with a row in a table of `script-models/`. A series with an edit
that stopped runs again from its start, as does a series of fetches of the script models in a warm daemon. The command
refuses a work directory that holds results of another distribution, of another build of the distribution at the same
path, or of another commit of the testbed. Options narrow a run:

- `--scenarios firstUse,cachedScripts` measures only the scenarios it names.
- `--also cachedScripts3g` adds a scenario to the default ones.
- `--dsls xdl,groovy` measures only the DSLs it names.
- `--first-use-runs 5` sets the builds of a first use per DSL, and the first-use runs of a build-file sync.
- `--cpu-captures 3` takes the CPU captures of the XDL build, after the series.
- `--gradle-properties <file>` adds the lines of a file to `gradle.properties` of each Gradle user home of the run, such
  as `systemProp.https.proxyHost`.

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
| `xdl-gradle-sync/` | A table for each scenario of a build-file sync of XDL with no edit, such as `xdl-gradle-sync-ip.csv` and `first-use.csv`, with the time of each run, and the log of each run |
| `script-models/` | A table for each scenario of a build-file sync of the Kotlin DSL with no edit, such as `script-models-ip.csv` and `first-use.csv`, with the time of each fetch, and the log of each series or first-use fetch |
| `sync-after-edit/` | For each series with an edit, `<scenario>-<dsl>.csv` with the time of each measured build or run, and the log of the series |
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
| IDE first sync, isolated projects | 3m28s | 5m49s | 32.8s | 6.3× | 10.7× |
| IDE sync, isolated projects, build-logic change | 3m30s | 59.0s | 20.0s | 10.5× | 3.0× |
| IDE sync, isolated projects, edit of the settings file | 19.5s | 18.4s | 18.6s | 1.1× | 1.0× |
| IDE sync, isolated projects, cache miss | 20.6s | 20.1s | 19.7s | 1.1× | 1.0× |
| IDE sync, isolated projects, edit of one project | 19.5s | 17.5s | 18.8s | 1.0× | 0.9× |
| IDE sync, isolated projects, no change | 5.7s | 5.4s | 5.8s | 1.0× | 0.9× |
| IDE sync, no isolated projects, no change | 2m35s | 2m15s | 2m17s | 1.1× | 1.0× |
| Build-file sync, first use | 6m47s | – | 18.4s | 22.2× | – |
| Build-file sync, isolated projects, first use | 3m20s | – | 16.6s | 12.1× | – |
| Build-file sync, isolated projects, edit of the settings file | 4.8s | – | 3.6s | 1.4× | – |
| Build-file sync, isolated projects, cache miss | 4.9s | – | 4.0s | 1.2× | – |
| Build-file sync, isolated projects, edit of one project | 4.9s | – | 3.5s | 1.4× | – |
| Build-file sync, isolated projects, no change | 0.4s | – | 4.6s | 0.1× | – |
| Build-file sync, no isolated projects, no change | 26.5s | – | 6.1s | 4.3× | – |
| Cold daemon, cached scripts, 3 GiB heap | 1m57s | – | 25.4s | 4.6× | – |

![The chart of the reference measurement](../perf/gradle-configuration/results/2026-12-07/report.svg)

The two cold series of XDL, before and after the other two DSLs, gave 23.6s and 24.7s. A first use left a Gradle user
home of 984 MiB for the Kotlin DSL, 558 MiB for the Groovy DSL and 191 MiB for XDL. The configuration phase of each
series and the time of every measured build are in `perf/gradle-configuration/results/2026-12-07/`.

The rows of the IDE sync, and the results of XDL in the rows of the build-file sync, were measured on 2026-12-10, with
the same distribution, testbed and machine. The results of the Kotlin DSL in the rows of the build-file sync, and the
row "Build-file sync, isolated projects, first use", were measured on 2026-12-14, with the same three. Every measurement
ran on mains power, where the machine is in its high power mode. A measurement of the series of 2026-12-14 on battery
power, on 2026-12-11, gave medians from 9% lower to 13% higher (not in the report). The two series of XDL of "IDE sync,
no isolated projects, no change" gave 2m58s and 2m15s: the first three fetches of the first series took about 3m10s and
its last two about 2m10s, and the fetches of the second took 2m09s to 2m19s (cause of the slow fetches not recorded).

With isolated projects, a fetch of the model after an edit of one project took the time of a fetch after a configuration
cache miss, in the three DSLs: Gradle reported that the configuration cache entry cannot be reused because the file has
changed, and built the model of every project again. No run of `xdl-gradle-sync` reused a configuration cache entry,
with no change either: Gradle reported that no cached configuration is available for the requested model (cause not
recorded). So the results of XDL in the rows of the build-file sync with isolated projects measure the same work. A
fetch of the script models of the Kotlin DSL with no change reused the entry, in each of its 13 fetches.

The CPU samples of an XDL build of `buildLogicChange`, the median of 3 captures of about 7,100 samples each:

| Stacks | Share of the CPU samples |
|---|---|
| XDL code | 2.6% |
| of which the lexers, the parsers and the AST | 0.1% |
| The code of plugins that XDL code calls, not counted as XDL code | 5.6% |
| Dependency resolution | 15.4% |
| Execution plan | 18.7% |
| of which dependency resolution | 11.9% |
