# Configuration time: Kotlin DSL, Groovy DSL and XDL

The median of the total time of `classes --dry-run`, with the median of the configuration phase where Gradle Profiler measured it, and the number of measured builds. An IDE sync is a fetch of the model `IdeaProject` over the Tooling API, and not `classes --dry-run`. A build-file sync is the step that gives an editor what it needs to assist in the build files: a run of `xdl-gradle-sync` for XDL, and a fetch of the model `KotlinDslScriptsModel` for the Kotlin DSL. The report has no build-file sync of the Groovy DSL.

| Scenario | Kotlin DSL | Groovy DSL | XDL | Kotlin DSL / XDL | Groovy DSL / XDL |
|---|---|---|---|---|---|
| First use | 6m42s (n=3) | 5m04s (n=3) | 30.6s (n=3) | 13.1× | 9.9× |
| Build-logic change | 3m32s (configuration 3m13s, n=3) | 3m28s (configuration 3m11s, n=5) | 25.6s (configuration 8.1s, n=5) | 8.3× | 8.1× |
| Build-logic change, isolated projects | 3m30s (configuration 3m01s, n=3) | 1m00s (configuration 35.7s, n=5) | 30.0s (configuration 5.0s, n=5) | 7.0× | 2.0× |
| Cold daemon, cached scripts | 42.0s (configuration 25.6s, n=5) | 45.4s (configuration 28.5s, n=5) | 24.6s (configuration 7.8s, n=10) | 1.7× | 1.9× |
| Warm daemon, CC miss, isolated projects | 20.0s (configuration 3.0s, n=10) | 20.6s (configuration 2.9s, n=10) | 21.1s (configuration 2.9s, n=10) | 0.9× | 1.0× |
| IDE first sync, isolated projects | 3m28s (configuration 2m29s, n=3) | 5m49s (configuration 5m16s, n=3) | 32.8s (configuration 4.7s, n=3) | 6.3× | 10.7× |
| IDE sync, isolated projects, build-logic change | 3m30s (configuration 3m05s, n=3) | 59.0s (configuration 34.2s, n=5) | 20.0s (configuration 2.6s, n=5) | 10.5× | 3.0× |
| IDE sync, isolated projects, edit of the settings file | 19.5s (n=10) | 18.4s (n=10) | 18.6s (n=10) | 1.1× | 1.0× |
| IDE sync, isolated projects, cache miss | 20.6s (configuration 3.2s, n=5) | 20.1s (configuration 2.6s, n=5) | 19.7s (configuration 2.7s, n=5) | 1.1× | 1.0× |
| IDE sync, isolated projects, edit of one project | 19.5s (n=10) | 17.5s (n=10) | 18.8s (n=10) | 1.0× | 0.9× |
| IDE sync, isolated projects, no change | 5.7s (n=5) | 5.4s (n=5) | 5.8s (n=5) | 1.0× | 0.9× |
| IDE sync, no isolated projects, no change | 2m35s (configuration 9.3s, n=5) | 2m15s (configuration 6.2s, n=5) | 2m17s (configuration 6.0s, n=10) | 1.1× | 1.0× |
| Build-file sync, first use | 7m30s (n=3) | – | 18.4s (n=3) | 24.5× | – |
| Build-file sync, isolated projects, first use | 3m03s (n=3) | – | 15.8s (n=3) | 11.6× | – |
| Build-file sync, isolated projects, edit of the settings file | 4.5s (n=10) | – | 3.6s (n=10) | 1.3× | – |
| Build-file sync, isolated projects, cache miss | 4.7s (n=10) | – | 4.0s (n=10) | 1.1× | – |
| Build-file sync, isolated projects, edit of one project | 4.7s (n=10) | – | 3.5s (n=10) | 1.4× | – |
| Build-file sync, isolated projects, no change | 0.4s (n=10) | – | 4.6s (n=10) | 0.1× | – |
| Build-file sync, no isolated projects, no change | 29.9s (n=5) | – | 6.1s (n=10) | 4.9× | – |
| Cold daemon, cached scripts, 3 GiB heap | 1m57s (configuration 26.1s, n=5) | – | 25.4s (configuration 7.8s, n=5) | 4.6× | – |

The Gradle user home after a first use: Kotlin DSL 984 MiB, Groovy DSL 558 MiB, XDL 191 MiB.

The cold series of XDL, before and after the other two DSLs: 23.6s, 24.7s.

The IDE sync series of XDL, before and after the other two DSLs: 2m58s, 2m15s.

The CPU samples of an XDL build of `Build-logic change`, by the code that a stack holds: the median of 3 captures of about 7149 samples each.

| Stacks | Share of the CPU samples | Each capture |
|---|---|---|
| XDL code | 2.6% | 2.6%, 4.4%, 2.5% |
| of which the lexers, the parsers and the AST | 0.1% | 0.1%, 0.2%, 0.1% |
| The code of plugins that XDL code calls, not counted as XDL code | 5.6% | 5.6%, 5.7%, 5.3% |
| Dependency resolution | 15.4% | 15.4%, 14.6%, 15.6% |
| Execution plan | 18.7% | 19.3%, 18.3%, 18.7% |
| of which dependency resolution | 11.9% | 11.9%, 11.6%, 12.2% |

- Gradle 9.10.0-20261207130424+0000, built from gradle/gradle `cf10aeb0bc20` and XDL unknown.
- Testbed: `1b0b699aafd9`.
- JDK: openjdk version "17.0.21.0.3" 2026-10-24. Gradle Profiler version 0.26.0.
- Machine: Darwin 25.6.0, Apple M2 Max, 12 CPUs, 64 GiB.
- JVM arguments and workers: `-Xmx6g -XX:-MaxFDLimit -Dfile.encoding=UTF-8`, but for the heap that a scenario names; 8 workers. Started 2026-12-07T13:10:58Z.

![The chart of the comparison](report.svg)
