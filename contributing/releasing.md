# Releasing

In this file we collect the procedure of a release of the modules that this repository publishes. A maintainer follows
its steps in order, from the plan of a change to the publication of the modules.

## What a release is

A release publishes every published module at one version, `xdlVersion` in `gradle.properties`. The comment at that
property states how the version changes. A module is published when its build script applies `xdl.published-library`,
and every published module is put in the group `org.gradle.xdl` by `applyXdlCoordinates`. The tag of a release,
`v<version>`, marks the commit that `Publish` built (step 7).

gradle/gradle takes the modules at the one version that it pins strictly, `xdl` in its
`gradle/dependency-management/distribution.versions.toml`. A change here reaches its distribution only through a
release and a new pin. The TeamCity build `Publish` of `.teamcity/` publishes the modules, signed, to the internal
repository of Gradle, through the repository `remote` of `xdl.published-library` (`.teamcity/README.md`).
`https://repo.gradle.org/gradle/public` serves them, and gradle/gradle takes the group from that repository only.

## The steps

### 1. Plan the Gradle side first

Six kinds of change break what gradle/gradle builds, tests or ships. Before such a change merges, write down the
change that gradle/gradle needs at the new version. Its maintainers adapt their side from that plan (step 8).

| The change | Its rule | What the plan names on the Gradle side |
|---|---|---|
| A declaration with `@StableContract`, or a member of a type with it | `docs/specs/stable-contract.md` §5 | Each place that references the declaration, from the report of the coverage check, `build/xdl-stable-contract/references.tsv` of `xdl-integ-tests` |
| The version of a feature of a server extension, such as `editPlanner` | `docs/specs/language-server.md` §7.4 | The tests that hold the features that the server of `tools/` announces |
| The export format, `ExplainCommands.EXPORT_FORMAT` | `docs/specs/language-server.md` §6.2 | The skills of `xdl-skills` that restate a payload |
| The format of the universe files, `FORMAT_VERSION` of `:xdl-lsp-manifest` | `docs/specs/multiverse-manifest.md` §6 | The sync of `xdl-sync` and `xdl-tooling-builders`, with the goldens of `SyncGoldenSpec` |
| The resolution of a name in a schema | `docs/specs/schema-registry.md` §4.1 | `TypeRendering.Context.resolve` of `xdl-plugins`, where the same rule is applied, with the one difference stated in §4.1 |
| The flattened set of the branches of a union, and their merge | `docs/specs/union-branches.md` §1 | `JavaGenerator.leavesOf` of `xdl-plugins`, where the branches of the registry are read with no second merge |

`classRef` is a feature of gradle/gradle (`docs/specs/language-server.md` §7.3). Its version rises there, and its
mirror here, `CLASS_REF_VERSION` of the IntelliJ plugin, follows it.

A change can also break gradle/gradle in a way that the table does not name. The scheduled workflow
`.github/workflows/gradle-canary.yml` builds the gradle/gradle branch that its `GRADLE_BRANCH` names against the head
of this repository each day, with the XDL checks of that build. Its failure tells a maintainer that the two heads no
longer build together. A change here that broke them needs a plan before the next release.

### 2. Raise the version

The first change after a release raises the second part of the version, `xdlVersion` in `gradle.properties`, by the
rule of the comment at that property.

No other file of the repository carries the version. `git grep -F <old version>` finds it, among test inputs that name
a version only as an example, such as the jar names of `ServerExecutableSpec`, and the versions of the editor packages,
which are their own (`contributing/releasing-editors.md`). The server reads the version from a resource that its build
writes, and the tests read it from the build.

The plugin `xdl-lang` has a version of its own, apart from the version of its archive `org.gradle.xdl:xdl-lang`, and
every change of its content raises it, between releases too, since a user who installed it from the marketplace of
this repository gets the change only when that version changes. Three places carry it: `version` in
`agents/skills/xdl-lang/plugin.json` and in `agents/skills/xdl-lang/.claude-plugin/plugin.json`, and
`EXPECTED_VERSION` of `AgentPluginManifestSpec` in `:agent-skills-tests`.

### 3. Make the change

The commit of the change also holds what the change requires:

- for an annotated declaration, the dump `api/stable-contract.api` of its module, written again in step 4;
- for the version of a feature, its constant, its mirrors (`docs/specs/language-server.md` §7.5), and each statement of
  the version in the specs and the READMEs, such as the table of §7.3, which `git grep -n <feature name>` lists;
- for the export format, the mirror `Json.EXPORT_FORMAT` of `:xdl-lsp-client`, and the examples of the payloads in the
  specs and the skills, which `git grep -n '"format":'` lists;
- the update of the skills under `agents/skills/` (`CONTRIBUTING.md`, "The agent skills").

### 4. Run the checks

Run the checks in this order.

1. `./gradlew checkStableContract`. It fails while a dump differs from the compiled classes, and names the lines that
   differ. It does not say that the Gradle side needs a plan, which is step 1. For a change that is meant, run
   `./gradlew updateStableContract` and review the diff of each `api/stable-contract.api`.
2. `./gradlew check :buildSrc:test --continue`, as the job `test` of `.github/workflows/test.yml` runs it. `check` runs
   the tests and `checkStableContract`. A test that holds the old version or the old version of a feature fails here,
   and is fixed in the same commit.
3. `./gradlew -p editors/intellij/plugin test buildPlugin verifyPluginStructure`, as the job `intellij-plugin` runs
   it. The IntelliJ plugin is a build of its own, which `./gradlew test` does not run
   (`editors/intellij/plugin/README.md`). It compiles the plugin against the modules of this build that the plugin
   bundles. With `--offline`, it fails in a checkout where it never ran online, since the IntelliJ Platform Gradle
   Plugin keeps its `.intellijPlatform/` directory in each checkout.
4. When the change touches a `commonMain` source, `./gradlew :playground:compileProductionExecutableKotlinJs`, then
   `(cd js/playground && ./golden/diff-all.sh)`, as the job `js-parity` runs it. The tests run on the JVM only, and
   the harness is the gate of the JS backend.
5. In a checkout of gradle/gradle beside this one, steps 4 to 6 of "Taking a new XDL version" in its
   `platforms/dsl/docs/xdl/gradle-scripting-language.md` §8, each with `--include-build ../xdl`, such as
   `./gradlew --include-build ../xdl :xdl-integ-tests:checkXdlStableContractCoverage`. The build takes the project of
   each published module of the work tree in place of the module, so it needs no publication (§8, "Building against an
   XDL checkout"). A failure outside the places that the plan of step 1 names is a break that the plan misses.
6. The review of the comments of the change against `contributing/code-comments.md`.

### 5. Commit

Commit the change and push it. `Publish` builds a pushed commit, of a branch in its branch specification
(`.teamcity/README.md`).

### 6. Publish from the commit

From a work tree that `git status` shows clean, run `./gradlew publishAllPublicationsToStagingRepository`, and review
what it writes under `build/staging-repo/`. `Publish` uploads the same files, with their signatures
(`.teamcity/README.md`, "What a run uploads").

Then run the TeamCity build `Publish` on that commit.

### 7. Tag the published commit

When the run of `Publish` passes, tag the commit that it built:

```bash
git tag -s v<version> <commit> -m "XDL <version>"
git push origin refs/tags/v<version>
```

A tag never moves. A change after the run of `Publish` is published at a new version.

### 8. Take the version in gradle/gradle

gradle/gradle then takes the new version, by the steps of its `platforms/dsl/docs/xdl/gradle-scripting-language.md`
§8, "Taking a new XDL version". A failure of its coverage check is fixed here (`docs/specs/stable-contract.md` §6),
and the fix is published at a new version through steps 2 to 7.

## What is not in place

- No workflow of GitHub Actions publishes the modules. `xdl.published-library` signs each file only when the
  environment gives a key, and no job of the workflows has one, so a publication to `staging` from a checkout is
  unsigned. A publication to `remote` with no key fails before it uploads a file.

## What a release costs

On 2026-11-26, one release changed an annotated declaration and raised the version of `editPlanner`. On one machine
with 4 cores and 15 GB of memory, its steps took 31 minutes: 3 for the plan, 9 here, of which Gradle ran 4, and 19 in
gradle/gradle, of which Gradle ran 15, in a clone with no build cache. The time does not include the review of the
comments.
