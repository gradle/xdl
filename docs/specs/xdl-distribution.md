# Integrating XDL into the regular Gradle release workflow

Status: the split of the recommendation is done. Everything specific to Gradle is in gradle/gradle,
under `platforms/dsl/`: the scripting language implementation, the Gradle-specific editor
integration, the Gradle skills, their evals and their tests. This repository holds the language
toolkit, its editor support and the base skill `xdl-lang`, and depends on nothing that gradle/gradle
builds. gradle/gradle takes the toolkit as the published modules of the group `org.gradle.xdl`, at a
version it pins, and ships `xdl-lsp`, `xdl-fmt`, `xdl-lsp-client` and `xdl-gradle-sync` in the
`tools/` directory of its distribution, with the agent skills in `tools/skills`. The publication
through a TeamCity job is not done. Its settings are in `.teamcity/`, with the repository `remote`
of `xdl.published-library` that the job publishes to, but the TeamCity project does not exist until
an administrator creates it (`.teamcity/README.md`). Until a release is published through the job, a
build of gradle/gradle takes the modules from the staging repository of this build
(`platforms/dsl/docs/xdl/gradle-scripting-language.md` §8, "The source of the `org.gradle.xdl`
modules").

The documents and the comments of the two repositories cite each other in mirrored forms. In
gradle/gradle, a path that starts with `docs/specs/` is a spec of this repository
(`platforms/dsl/docs/xdl/README.md`, "The XDL repository"). Here, a path that starts with
`platforms/dsl/` is a path of gradle/gradle, and a project written with no colon as `xdl-api`,
`xdl-runtime`, `xdl-provider`, `xdl-plugins`, `xdl-tooling-models`, `xdl-tooling-builders`,
`xdl-sync`, `xdl-lsp-extension`, `xdl-benchmark`, `xdl-skills`, `xdl-integ-tests`,
`xdl-common-ecosystem`, `xdl-plugin-development` or `xdl-plugin-development-plugin` is a project of
gradle/gradle. The program `xdl-gradle-sync`, of `xdl-sync`, and the plugin id `xdl-gradle-plugin`, of `xdl-plugins`,
are names of gradle/gradle too. A module of this repository is written as its project path, such as `:xdl-eval`.
The Java facades, the view of an evaluated configuration that is given to the reactions of a Gradle plugin, are
generated from XDL schemas by the Gradle plugin of `xdl-plugins`.

## Overview

XDL was developed apart from `gradle/gradle`, as a prototype meant to demonstrate hands-on the benefits of a pure data, schema-first approach to configuration.

It eventually grew into a full-blown declarative configuration language toolkit.

Before the split, the repository contained:
- a platform agnostic language toolkit implemented in Kotlin Multiplatform:
  - parsers and AST definitions for the schema and configuration languages;
  - a sophisticated engine for the composition of conventional value
    contributions structured around the notions of `defaults` and `presets`
    organized across three dimensions: layer, authority and specificity;
  - an evaluator that can validate and compose configuration documents against a
    set of schemas to produce effective configurations;
- rich editing support via:
  - a language server;
  - a code formatter;
  - separate tree-sitter grammars for the schema and configuration languages;
  - editor packages for IntelliJ, VS Code, Neovim and Emacs;
- a scripting language implementation for Gradle based on the toolkit, complete with editor support.

This amounts to about 185k lines of code almost fully written by Claude, distributed as:

| Area | Lines of code |
|---|---|
| Language toolkit | about 50k |
| Editor support | about 105k |
| Gradle scripting language | about 24k |
| Agent skills and evals | about 6k |

Counted on `main`, tests included; test resources, Markdown and generated parsers are excluded.

## Goals

A separate repository proved to be an excellent choice for a greenfield, fully AI-assisted prototype. Humans and agents were able to move fast, unencumbered by the weight of existing code and conventions. It also meant inconvenient and ad hoc scripting language integration in Gradle distributions.

We want to keep evolving the toolkit and its rich editor support at agentic speed while making it convenient to integrate the scripting language implementation in the Gradle development workflow, with Gradle style end-to-end tests, continuous integration and nightly distributions.

Gradle users receive the editor tooling with their Gradle distribution, so changes to it reach them at each update of the toolkit in Gradle. The toolkit and the editor packages keep their own pace in the XDL repository.

Keeping the schema and configuration languages self-contained, independent of Gradle but capable of expressing what Gradle needs also proved to be an excellent decision. It allowed us to focus on what a great user experience for a schema-first purely data-oriented configuration language required. It kept the architecture modular, allowing extreme test coverage and making it cheap to provide a web-based frontend when it was needed.

We want to preserve those properties and even promote the toolkit as a reusable piece of infrastructure as partners currently consider using it for the frontend of their own products.

## Prior art

### Gradle Kotlin DSL

Initially developed in a [separate repository](https://github.com/gradle/kotlin-dsl) then fully moved into [`gradle/gradle`](https://github.com/gradle/gradle) for easier evolution.

The main factor in the decision to move the repository was the laborious and fragile update workflow caused by the dependency cycle between the two repositories. The cycle was further complicated by a necessary Gradle Plugin Portal publication that had to be choreographed for success.

Before the move, integration was based on [artifacts published to _repo.gradle.org_](https://github.com/gradle/kotlin-dsl-samples/blob/45712d599a1eee4bf5aafe4fbe13547873d51cbb/buildSrc/src/main/kotlin/plugins/public-kotlin-dsl-module.gradle.kts).

### Configuration Cache Report

Initially developed as a subproject of `gradle/gradle` then moved to its own [separate repository](https://github.com/gradle/configuration-cache-report) for better use of resources.

The main factor in the decision to move it was the perceived instability caused by the NPM-based Kotlin JS toolchain in the continuous integration environment. This instability, that ended up affecting everyone, coupled with the slow rate of change of the subproject, made it an ideal candidate for a separate repository with its own separate continuous integration pipeline.

After the move, integration became based on [artifacts published to an internal repository](https://github.com/gradle/configuration-cache-report/blob/main/buildSrc/src/main/kotlin/gradlebuild.publish-libraries.gradle.kts) via a custom [TeamCity job](https://builds.gradle.org/admin/editBuildParams.html?id=buildType%3AGradle_ConfigurationCacheReport_Publish#). `gradle/gradle` resolves them from that repository through _repo.gradle.org_.

### What applies to XDL

XDL resembles the Gradle Kotlin DSL: its scripting language implementation is coupled to Gradle internals and has to evolve with them. The Configuration Cache Report is the precedent for the publishing mechanics only.

Kotlin DSL resolved its dependency cycle by moving into `gradle/gradle` entirely. XDL can stop short of that because, unlike Kotlin DSL, it has a half that does not depend on Gradle: the language toolkit and its editor support. The Gradle-coupled half moves in, as Kotlin DSL did. The toolkit takes the position the Kotlin compiler has for Kotlin DSL: an external dependency pinned to a published version.

This holds only while the dependency stays one-way: `gradle/gradle` depends on published toolkit artifacts, and XDL depends on nothing built by `gradle/gradle`.

## Recommendation

- Split the XDL repository
  - First restructure it so that everything specific to Gradle sits under `./integrations/gradle`: the scripting language implementation, the Gradle-specific editor integration, skills, evals and tests
  - Move everything under `./integrations/gradle` to the `gradle/gradle` repository
- Let `gradle/gradle` depend on XDL libraries published as artifacts to `repo.gradle.org`
- Ship the binaries the editor experience needs (`xdl-lsp`, `xdl-fmt`, `xdl-lsp-client`, `xdl-gradle-sync`) in the Gradle distribution, under `tools/` beside `lib/`
- Let editors find the tools of a build's distribution with `./gradlew --print-tools-path`, which prints the `tools/` directory
- Publish artifacts via a custom TeamCity job, through the same pipeline the Configuration Cache Report uses

### Considered Alternatives

Before settling on the given recommendation, multiple alternatives along the following axes were considered:

- whether to split the XDL repository or not with options *1*, *2* and *3*
- how to split the XDL repository with options *a* and *b*
- how to integrate the separate parts with options *i*, *ii* and *iii*

Under this framework, our recommendation is option **3.a.i**.

*3* because XDL is meant to stand on its own and even become an attractive option for other projects in need of a modern configuration language, which requires its core and repository to be as free of Gradle specifics as possible.

*a* because it naturally follows from the above.

*i* because `gradle/gradle` pins and verifies every binary it ships; *ii* and *iii* would make every Gradle build compile XDL from source and tie the two builds' Kotlin version and build logic together.

#### Should we split the XDL repository?

1. don't split it, keep repositories fully separate
2. don't split it, move XDL repository into `gradle/gradle`
3. split XDL repository by moving relevant parts into `gradle/gradle`

#### How should we split the XDL repository?

If we decide to split it there are a couple of options we can consider based on which direction we want the dependency arrow to point to:

- a. *`gradle/gradle` depends on `gradle/xdl`*
     - language toolkit and editing support stay in `gradle/xdl`
     - Gradle scripting language implementation and Gradle-specific editing support integration moves to `gradle/gradle`
- b. *`gradle/xdl` depends on `gradle/gradle`*
     - editing support stays in `gradle/xdl`
     - everything else moves to `gradle/gradle`

#### How to integrate?

Given a split, there are multiple ways to integrate the separate parts in the Gradle release workflow:

- i. published artifacts
- ii. source dependencies
- iii. included build with git submodule
