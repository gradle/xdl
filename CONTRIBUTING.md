# Contributing to XDL

This file is the entry point for contributors. It points to the documents that describe the project and its conventions.

- `README.md`: the spec of the two languages, cited by heading in the code and in the specs. Read it before a change of the semantics of a language.
- `docs/specs/`: the design specs of the language and the tooling. Read the spec of a topic before a change of its design. The design of the Gradle integration is gradle/gradle's, in `platforms/dsl/docs/xdl/`.
- `contributing/code-comments.md`: the rules for code comments, followed whenever a comment is written, by hand or by an agent.
- `contributing/commit-messages.md`: the rules of a commit message, and of its sign-off under the DCO.
- `contributing/releasing.md`: the procedure of a release of the published modules, from the plan of the Gradle side to the publication.
- `contributing/releasing-editors.md`: the procedure of a release of the IntelliJ plugin and of the VS Code extension, apart from the releases of the published modules.
- `contributing/performance-measurements.md`: the procedure that measures the configuration time of one large Gradle build in the Kotlin DSL, the Groovy DSL and XDL, with the script `perf/gradle-configuration/measure.py`.

In the docs, a code block of the schema language is fenced as `` ```schema ``, and one of the configuration language as `` ```configuration ``. The names are those of the two languages, not of highlighters that exist. Do not rename them.

## Modules

Before you change a module, read its README, or, for a module with no README, the comments of its build script. Each module is included in `settings.gradle.kts` by a flat project path, with its directory, and the modules are grouped by role in the regions of that file.

The editor packages under `editors/`, for IntelliJ IDEA, VS Code, Neovim and Emacs, are not modules of this build. Before you change one, read its README.

## Build and test

```bash
./gradlew build                     # every module, with its tests
./gradlew test                      # the tests of every module
./gradlew :xdl-schema:test          # the tests of one module
./gradlew :xdl-eval:jvmTest --tests "*EvalGoldenSpec*"   # one test class of a multiplatform module
./gradlew :buildSrc:test            # the tests of the build logic, not run by `check`
./gradlew checkStableContract       # see "Declarations marked `@StableContract`"
./gradlew :tree-sitter:run          # write both tree-sitter corpora again (`tree-sitter/README.md`)
./gradlew :playground-app:serve     # serve the playground at http://localhost:8080/ (`js/playground-app/README.md`)
./gradlew -p editors/intellij/plugin test buildPlugin   # the IntelliJ plugin (`editors/intellij/plugin/README.md`)
```

In a multiplatform module, `test` is an alias of `jvmTest`, and a `--tests` filter is given to `jvmTest` (`xdl.kotlin-multiplatform-module` in `buildSrc`). The tests are run on the JVM only, and the JS target is checked by the parity harness, `js/playground/golden/diff-all.sh` (`js/playground/README.md`). The checks of a release, and their order, are in step 4 of `contributing/releasing.md`.

The IntelliJ plugin is a build of its own, apart from `./gradlew build`, so it is built and tested with `-p editors/intellij/plugin`.

A run of either build publishes a Build Scan to `develocity.gradle.org`, the Develocity server of gradle/gradle, when Gradle has an access key for that server, and none without one. `--no-scan` turns the publication off for one run. The two Develocity plugins that do it are applied in the `settings.gradle.kts` of each build.

The build cache is on in both builds (`org.gradle.caching` in their `gradle.properties`). A run reads the remote build cache of the same server, and a run on CI with an access key that has the permission writes to it too. `--no-build-cache` turns the cache off for one run.

After a change of a golden scenario of a parser, or of a translator of `:tree-sitter`, write both tree-sitter corpora again with `./gradlew :tree-sitter:run`, and commit them with the change. A change to the named nodes or the fields of a parse needs the same change in the grammar and in its translator (`docs/specs/tree-sitter-grammars.md` §2).

To check a change against the Gradle integration, keep a checkout of gradle/gradle beside this one, so that this checkout is reached from it with `--include-build ../xdl`. The `org.gradle.xdl` modules are taken by the build of gradle/gradle from a Maven repository, from the staging repository of this build (`./gradlew publishAllPublicationsToStagingRepository`), or from this checkout. How each is done is in §8 of `platforms/dsl/docs/xdl/gradle-scripting-language.md` of gradle/gradle, in its paragraphs "The source of the `org.gradle.xdl` modules" and "Building against an XDL checkout".

## Testing

Every feature is written red then green: a failing test first, then the implementation. Golden tests driven by scenarios in YAML are the main mechanism. The format of the files of each harness is stated at its declaration, that of the evaluator at `EvalScenarioLoader.loadFile` in `:eval-fixtures`, and the scenarios under `libs/eval/src/jvmTest/resources/eval-scenarios/` are its examples.

## Error messages

Each error message is written with the location of its source, such as `config:1:1:`, and with a suggested fix where one can be found, such as "did you mean `javaLib`?". How the names of a "did you mean" are chosen is in `docs/specs/schema-registry.md` §5.

## Performance

Before a change on the parse path or the evaluation path, read the doc comments of `Loc`, `SourceMap` and `TokenList` in `:xdl-text`, and `docs/specs/schema-registry.md` §7.1.

## Build logic

- Keep the build logic clean under the configuration cache and isolated projects, which are both on (`gradle.properties`).
- Put a build-wide convention in a convention plugin of `buildSrc`, never in a `subprojects {}` block (`buildSrc/build.gradle.kts`).
- After a change to the build logic, run `./gradlew :buildSrc:test`, which is not run by `check`.

## Dependencies

The dependency graph of the modules is kept under control. A new dependency, on a module or on a third-party library, is a design decision, judged in review, with its reason as a comment at the dependency in the build script (`contributing/code-comments.md` rule 8.1).

No third-party library is used by a module, but by an exception decided on purpose, with its reason at the dependency. The Kotlin standard library is not counted, being the language's own.

A module depends only on modules of its own family and of the families listed before it:

1. the base, with no dependency on another module: `:xdl-text`, `:xdl-json`, `:xdl-conventions`, `:xdl-stable-contract`, and the compile-only `:xdl-annotations` of every published module with code;
2. the language core: `:xdl-schema` and `:xdl-data`, then `:xdl-eval`, `:xdl-defaults` and `:xdl-format`;
3. the portable tooling: `:xdl-lsp-core` and the modules of the visual editor;
4. the programs and their hosts: the language server, its extensions and its manifest library, the formatter, the client and the playground;
5. the tests, the fixtures, the benchmarks and the evals, on which no published module depends.

A smaller set is kept by some modules, with the reason at their build script, such as `:xdl-editor-model`, which depends only on `:xdl-json`, and `:xdl-lsp-client`, which depends on no module of this repository. No module depends on gradle/gradle.

## Declarations marked `@StableContract`

A declaration that carries `@StableContract`, or a member of a type that carries it, is used by the Gradle integration of gradle/gradle, which consumes the published modules at a version that gradle/gradle pins. Change one only with a matching change planned on the Gradle side. Then run `./gradlew updateStableContract` and commit the dump `api/stable-contract.api` of the module with the change, since its diff is what a reviewer sees of the contract. When the coverage check of gradle/gradle fails, annotate or remove in this repository what its message names, and write the dumps again. Do not keep the set by hand. The rules are in `docs/specs/stable-contract.md`.

## The agent skills

The two languages and their tools are documented for agents in the skill `xdl-authoring` of the Claude Code plugin `xdl-lang`, under `agents/skills/`. The skill is kept in step with the code: it is updated in the same change as any change that an author of XDL files would observe. Such a change is a new or changed syntax, a changed rule of defaults or of provenance, a new diagnostic, or a change to the parts of `xdl-lsp` and `xdl-lsp-client` that are run by the skill.

Each part of the skill is updated where needed: the scope and the triggers of its `SKILL.md`, its `reference/*.md`, its `reference/examples/` and its `evals/evals.json`. The version of the plugin is raised too, by the rule of `contributing/releasing.md`, step 2. Then `./gradlew :agent-skills-tests:test` is run again.

Facts of the languages and of the tools are restated in the Gradle skills of gradle/gradle, in `xdl-skills`, too. For a change here to such a fact, a matching change is planned in `xdl-skills`.
