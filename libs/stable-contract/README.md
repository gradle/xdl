# stable-contract

The tool of the two checks of `@StableContract` (`docs/specs/stable-contract.md` §3): the reader of
class files, the renderer of the dump of a module's annotated declarations, the index that folds a
provider's classes into Kotlin declarations, the scanner of a consumer's references, and the rules of
the coverage check with its failure message and its report. The dump tasks of this build run it, and
it is the tool of the coverage check, which is gradle/gradle's (`stable-contract.md` §8).

Production dependencies: ASM and `kotlin-metadata-jvm`, `implementation`, with the reason at the
dependency in `build.gradle.kts`, and no Gradle API. Of this repository, the module takes only the
compile-only `:xdl-annotations` of the `xdl.published-library` convention. It is published as
`org.gradle.xdl:xdl-stable-contract`, by that convention.

The public surface is `xdl.stablecontract.StableContractFiles`, its two entry points and their
result; every other declaration is `internal` or `private`. A caller loads the module in a class
loader of its own and calls the entry points reflectively, so their parameters are JDK types, and so is
what they return or, for `analyzeCoverage`, what the two getters of its result return
(`stable-contract.md` §3). The parent of that class loader is the platform class loader:
under a class loader that already holds `kotlin.*`, such as that of a Gradle worker with classloader
isolation, the tool reads with that loader's `kotlin-metadata-jvm` and not with its own
(`stable-contract.md` §3.1 and §8).

## Where the facts are

Each declaration's role and the reasons for its shape are in its doc comment, in
`src/main/kotlin/xdl/stablecontract/`.

| Fact | Home |
|---|---|
| The entry points, what they take and what they return, and why they carry no `@StableContract` | `StableContractFiles`; `stable-contract.md` §3, §3.1 and §3.2 |
| The format of the dump | `stable-contract.md` §3.1, at `StableContractDump` |
| The reading of a class file, and the failure on metadata that cannot be read | `ClassFiles` and `JvmClass` in `StableContractClasses.kt` |
| How the tool names the annotation | `STABLE_CONTRACT_DESCRIPTOR` in `StableContractClasses.kt` |
| The fold of the JVM members of a provider into Kotlin declarations | `ProviderIndex` and `Declaration` in `StableContractIndex.kt` |
| The references of a consumer, from its bytecode and from its sources | `ReferenceScanner` in `StableContractReferences.kt`; `stable-contract.md` §3.2 |
| The rules, the failure message and the report | `StableContractCoverage` and `CoverageResult` in `StableContractCoverage.kt`; `stable-contract.md` §3.2 |
| What the checks miss | `stable-contract.md` §7 |
| How the dump tasks of this build load and run the tool | `StableContractTasks.kt` in `buildSrc`; `stable-contract.md` §3.1 |
| What a caller in another build loads the tool with | `stable-contract.md` §8 |

## Build and test

`./gradlew :xdl-stable-contract:test` runs the tests, which `./gradlew test` runs too
(`stable-contract.md` §3.3). `StableContractDumpSpec` and `StableContractCoverageSpec` run the tool
on the fixtures, the source sets `contract*` of the module, each compiled on its own: a provider, a
changed copy of one of its files, a module that is not published, and a consumer with a test source
set. `build.gradle.kts` wires them, and the test task passes their paths to the tests as system
properties, which `Fixtures` reads. `StableContractFilesSpec` pins the reflective shape of the entry
points, so that a rename fails here and not in a caller that runs them.

The module applies `xdl.published-library`, and so has a `checkStableContract` of its own, which the
module renders with itself. It has no annotated declaration and no dump.
