# TeamCity settings

This directory holds the versioned settings of the TeamCity project of XDL, in the Kotlin DSL of TeamCity, version
`2025.11`. They follow the settings of the Configuration Cache Report, the `.teamcity/` directory of
[gradle/configuration-cache-report](https://github.com/gradle/configuration-cache-report), which
`docs/specs/xdl-distribution.md`, "Configuration Cache Report", names as the precedent of the publication. The
settings keep its parameter names, so that the project can reuse its secrets, but for the token of the commit status
publishers, `github.bot-gradle.token`, which is the token that gradle/gradle publishes its statuses with. The check
builds and the build that triggers them, and the operating system, the architecture and the JDK of every build, follow
the TeamCity settings of [gradle/gradle-profiler](https://github.com/gradle/gradle-profiler). This README is for the
TeamCity administrator who creates the project.

## What the settings define

- `settings.kts`: the version of the DSL and the project of `Project.kt`.
- `Project.kt`: the project, with the parameter `JdkProviderEnabled`, and the build `Publish`.
- `XdlCheck.kt`: the class of a check build, `XdlCheck`, which takes an operating system, a version of Java and an
  architecture, and its two builds, `LinuxJava17` and `WindowsJava17`.
- `XdlCheckTrigger.kt`: the class of the composite build `CheckTrigger`, which triggers the check builds.
- `extensions.kt`: what the builds share: the VCS settings, the agent requirements, the toolchain options of a version
  of Java, and the pull-request feature.
- `Os.kt`: the two operating systems of the builds, Linux and Windows, each with the text that the requirement of a
  build looks for in the agent parameter `teamcity.agent.jvm.os.name`, and the one architecture of the builds, `amd64`,
  with the text that the requirement looks for in `teamcity.agent.jvm.os.arch`.
- `jdks.yaml`: the JDKs that the JDK provider plugin provisions for the builds, one for Linux and one for Windows.
- `pom.xml`: the Maven build that compiles the settings, for an IDE or for the goal `teamcity-configs:generate`, whose
  plugin needs Java 21 or later. Its output, `target/`, is in `.gitignore`.

The project has four builds. The three that run on an agent, `LinuxJava17`, `WindowsJava17` and `Publish`, run with a
clean checkout on the agent from the VCS root `Gradle_Xdl`, run Gradle through the wrapper, and require an agent whose
architecture is `amd64`.

- `LinuxJava17`, named `Linux - Java 17`, on a Linux agent, and `WindowsJava17`, named `Windows - Java 17`, on a Windows
  agent, each run `./gradlew check :buildSrc:test`, with `--continue` and the toolchain options below, the command of
  the job `test` of `.github/workflows/test.yml`. `check` runs the tests of every module and the `checkStableContract`
  of every published module with code, and any other verification task that a module adds to it. With `--continue`, a
  failed task keeps only the tasks that depend on it from running, so a run reports the failures of every test task that
  runs.
  Each publishes its status to GitHub, and its pull-request feature builds the pull requests of `gradle/xdl` whose
  author is a member of the organization. Neither has a trigger.
- `CheckTrigger`, named `Checks (Trigger)`, is a composite build, which runs no step and has a snapshot dependency on
  each check build. A VCS trigger runs it on the default branch and on the pull requests of members of the
  organization, and not on a `dependabot/*` branch. It has the pull-request feature of the check builds, and no status
  publisher. It takes a suitable build of a check build on the same revision instead of a new one, and only a
  successful one; a failed check build adds a problem to it, and a check build that is canceled or fails to start
  cancels it.
- `Publish` runs `./gradlew publishAllPublicationsToRemoteRepository --no-isolated-projects
  --no-configuration-cache --no-build-cache`, followed by the value of the parameter `extraGradleArguments`, on a Linux
  agent. It has no trigger.

Every module compiles with a Java 17 toolchain (`JVM_TOOLCHAIN_VERSION` in `buildSrc/src/main/kotlin/JvmToolchain.kt`),
and the build has no resolver that downloads a toolchain. The project sets the parameter `JdkProviderEnabled` to
`true`, which turns on the JDK provider plugin of the TeamCity server of Gradle for every build. The plugin reads
`.teamcity/jdks.yaml`, and sets the parameters that the file lists for the operating system and the architecture of the
agent. The file lists two JDKs, a Temurin 17 for Linux and one for Windows, both for `amd64`, each pinned by its
version, `jdk-17.0.21.1+2`, and its SHA-256, and two parameters for each, `env.JAVA_HOME` and `env.JDK17`. They are the
entries of the JDK 17 for Linux and for Windows on `amd64` of the `jdks.yaml` of gradle-profiler. Since both JDKs are
for `amd64`, each of the three builds on an agent requires one of that architecture.

Gradle runs on the JDK of `env.JAVA_HOME`. The step of each check build passes the toolchain options of its version of
Java, after `toolchainConfiguration` of gradle-profiler:
`-Dorg.gradle.java.installations.auto-detect=false -Dorg.gradle.java.installations.auto-download=false
-Dorg.gradle.java.installations.fromEnv=JDK17`. With them, Gradle does not detect the installations of the agent, does
not download one, and takes the installation that the environment variable `JDK17` names, so that the toolchain of the
build is the JDK that the plugin provisions. `Publish` passes none of the three options.

Neither the project nor a build sets `env.JAVA_HOME` or `env.JDK17`: the plugin sets both in each build. The settings
reference no agent parameter that holds a JDK.

## The repository `remote`

`buildSrc/src/main/kotlin/xdl.published-library.gradle.kts` declares the Maven repository `remote` when the environment
variable `GRADLE_INTERNAL_REPO_URL` is set and not empty. Its URL is `$GRADLE_INTERNAL_REPO_URL/libs-releases-local`, or
`$GRADLE_INTERNAL_REPO_URL/libs-snapshots-local` when the version ends with `-SNAPSHOT`. Each request carries the header
`Authorization: Bearer <token>`, where the token is the Gradle property `artifactoryToken`.
`https://repo.gradle.org/gradle/public`, which gradle/gradle reads, serves what `libs-releases-local` holds, with no
rule for the group.

A task that publishes to `remote` fails before it uploads a file when the environment variable `PGP_SIGNING_KEY` is not
set or is empty, and when the Gradle property `artifactoryToken` is not set or is empty. Its message names the missing
value. With a key and no `PGP_SIGNING_KEY_PASSPHRASE` in the environment, the first signing task fails with `No
configured signatory`, before an upload, so a key with no passphrase needs the variable set to the empty value. The
repository `staging` needs neither a key nor a token.

`publishAllPublicationsToRemoteRepository` at the root runs the task of that name in each of the 21 published modules,
which publishes each of its publications to `remote`. `publish` would also write the repository `staging`. Without
`GRADLE_INTERNAL_REPO_URL`, no module has the task.

## What the administrator creates or confirms

1. The project, with versioned settings in the Kotlin format, from the directory `.teamcity` of the VCS root
   `Gradle_Xdl`. The ids of the builds are relative to the project: under a project of id `Gradle_Xdl`, they are
   `Gradle_Xdl_LinuxJava17`, `Gradle_Xdl_WindowsJava17`, `Gradle_Xdl_CheckTrigger` and `Gradle_Xdl_Publish`, the uuids
   that the settings give them. The five ids follow the precedent's `Gradle_ConfigurationCacheReport`, and the
   administrator confirms them or changes them in `XdlCheck.kt`, `XdlCheckTrigger.kt` and `Project.kt`.
2. The VCS root of external id `Gradle_Xdl`, which the settings name and do not define: the repository
   `https://github.com/gradle/xdl`, with the default branch `refs/heads/main`. While the repository is internal, the
   root needs credentials that can read it. The commit status publishers and the pull-request features name the root by
   that id. A branch that `Publish` runs on needs to be in its branch specification.
3. The parameters that the settings reference and do not define, which the project inherits from a parent project:

| Parameter | Kind | Read by | Value |
|---|---|---|---|
| `github.bot-gradle.token` | password | The commit status publishers of `LinuxJava17` and `WindowsJava17` | A GitHub token that can set the status of a commit of `gradle/xdl` |
| `pgpSigningKeyId` | plain or password | `env.PGP_SIGNING_KEY_ID` of `Publish` | The id of the signing key, required when the key is a subkey |
| `pgpSigningKey` | password | `env.PGP_SIGNING_KEY` of `Publish` | The ASCII-armored secret key, one of the keys of Gradle that gradle/gradle trusts for `org.gradle` |
| `pgpSigningPassphrase` | password | `env.PGP_SIGNING_KEY_PASSPHRASE` of `Publish` | The passphrase of the key |
| `gradle.internal.repository.url` | plain | `env.GRADLE_INTERNAL_REPO_URL` of `Publish` | The base URL of the repository, with no `/` at the end |
| `gradle.internal.repository.build-tool.publish.token` | password | `env.ORG_GRADLE_PROJECT_artifactoryToken` of `Publish` | A token that can deploy to `libs-releases-local` and `libs-snapshots-local` |

The settings define the other parameters. The project sets `JdkProviderEnabled`, a text parameter, to `true`, and no
build sets it. In `Publish`, `env.ORG_GRADLE_PROJECT_artifactoryToken` is a password parameter, which Gradle reads as
the property `artifactoryToken`. `extraGradleArguments` is a text parameter, empty by default, whose value the person
who runs the build sets in the dialog of a custom run.

The settings reference neither `env.DEVELOCITY_ACCESS_KEY` nor `env.DEVELOCITY_SERVER_URL`, which the project inherits
from its parent project `Gradle`. With them, a build on an agent publishes a Build Scan, and a check build writes to
the remote build cache (`CONTRIBUTING.md`). The server URL is that of an edge of `develocity.gradle.org`, which an
agent parameter gives.

4. The agents of the builds, each of the architecture `amd64`: a Linux agent for `LinuxJava17` and `Publish`, and a
   Windows agent for `WindowsJava17`, in an agent pool that the project can use. The composite `CheckTrigger` runs no
   step.

## Trying the job without a release

A release is immutable, and `gradle.properties` never holds a `-SNAPSHOT` version (the comment at `xdlVersion`). A run
of `Publish` with an empty `extraGradleArguments` therefore publishes a release. Artifactory refuses a second upload of
a release version, so a second run of `Publish` at one version fails. A trial runs `Publish` with `extraGradleArguments`
set to `-PxdlVersion=0.1.0-SNAPSHOT`, the value of `xdlVersion` followed by `-SNAPSHOT`. That run publishes every module
at that version to `libs-snapshots-local`, and nothing to `libs-releases-local`.

## What a run uploads

A run uploads the 33 artifact ids under `org/gradle/xdl/` that the repository `staging` holds, from the modules whose
build script applies `xdl.published-library`: the root module and the `jvm` target of each multiplatform module, and the
module of each other one. No artifact id ends with `-js`, since the JS target is not published (the `Deliberate:` in
`xdl.published-library`).

At version `0.1.0`, the run uploads 143 files of the publications, 63 jars, 33 POMs, 33 `.module` files, 12
`kotlin-tooling-metadata.json` files and two zips, byte for byte those of the repository `staging`. Each has an `.asc`
signature beside it, and a `.md5`, `.sha1`, `.sha256` and `.sha512` file. Each artifact id also has a
`maven-metadata.xml`, with the same four checksum files. The run makes 1,000 `PUT` requests and 32 `GET` requests, one
for each `maven-metadata.xml` before it writes it. A signature has no checksum file. A snapshot also writes the
`maven-metadata.xml` of each version directory, with its checksum files: 1,160 `PUT` requests and 64 `GET` requests.

`Publish` runs with `--no-isolated-projects --no-configuration-cache`. Gradle cannot use the configuration cache for a
build whose tasks publish to a repository with explicit credentials: it disables the cache for that build and stores
no entry, so no entry on the agent holds the token. Without the two options, the build starts with the cache that
`gradle.properties` requests, and the checks of the cache stay on after Gradle disables it. The task
`buildKotlinToolingMetadata` of each of the 12 published multiplatform modules then reads `Task.project` while it runs, and the
report of the configuration cache counts 12 problems, which do not fail the build. Gradle refuses
`--no-configuration-cache` alone, since isolated projects, which `gradle.properties` also turns on, needs the cache.

`Publish` also runs with `--no-build-cache`, so that the files it publishes come from the compilations of the run, and
not from entries of the build cache that other builds wrote.

## Not verified

- A run of `Publish` with the JDK of `jdks.yaml`.
- Whether Artifactory takes the `.sha256` and `.sha512` files.
- The download of a JDK of `jdks.yaml` by the JDK provider plugin, with the check of its SHA-256.
