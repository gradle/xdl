rootProject.name = "xdl"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("com.gradle.develocity") version "4.6.2"
    id("io.github.gradle.develocity-conventions-plugin") version "0.16.0"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

// A module whose directory is under a group keeps a flat project path through a `projectDir`
// relocation. With the path, its project accessors and its Maven coordinates are unchanged. The artifact id of a
// published module is the name of its project, which starts with `xdl-`. In a build that includes this one, the
// project is then substituted for the module, with no rule in the settings of that build. The artifact id of a target
// of a multiplatform module has `-<target>` after the name of the project.

// region Annotations
include(":xdl-annotations")
project(":xdl-annotations").projectDir = file("libs/annotations")
// endregion

// region Stable contract tool
include(":xdl-stable-contract")
project(":xdl-stable-contract").projectDir = file("libs/stable-contract")
// endregion

// region Conventions
include(":xdl-conventions")
project(":xdl-conventions").projectDir = file("libs/conventions")
// endregion

// region Core language modules
include(":xdl-text")
project(":xdl-text").projectDir = file("libs/text")
include(":xdl-json")
project(":xdl-json").projectDir = file("libs/json")
include(":xdl-schema")
project(":xdl-schema").projectDir = file("libs/schema")
include(":xdl-data")
project(":xdl-data").projectDir = file("libs/data")
include(":xdl-eval")
project(":xdl-eval").projectDir = file("libs/eval")
include(":xdl-defaults")
project(":xdl-defaults").projectDir = file("libs/defaults")
include(":benchmark")
project(":benchmark").projectDir = file("libs/benchmark")
include(":xdl-format")
project(":xdl-format").projectDir = file("libs/format")
// endregion

// region Test fixtures of the core language modules
include(":schema-fixtures")
project(":schema-fixtures").projectDir = file("libs/schema-fixtures")
include(":data-fixtures")
project(":data-fixtures").projectDir = file("libs/data-fixtures")
include(":eval-fixtures")
project(":eval-fixtures").projectDir = file("libs/eval-fixtures")
// endregion

// region Browser playground
include(":playground")
project(":playground").projectDir = file("js/playground")
include(":playground-app")
project(":playground-app").projectDir = file("js/playground-app")
include(":xdl-playground-app-bundle")
project(":xdl-playground-app-bundle").projectDir = file("js/playground-app-bundle")
// endregion

// region Language server
include(":xdl-lsp-core")
project(":xdl-lsp-core").projectDir = file("lsp/xdl-lsp-core")
include(":xdl-lsp")
project(":xdl-lsp").projectDir = file("lsp/xdl-lsp")
include(":xdl-lsp-editor")
project(":xdl-lsp-editor").projectDir = file("lsp/xdl-lsp-editor")
include(":xdl-lsp-planner")
project(":xdl-lsp-planner").projectDir = file("lsp/xdl-lsp-planner")
include(":xdl-lsp-client")
project(":xdl-lsp-client").projectDir = file("lsp/xdl-lsp-client")
include(":xdl-lsp-manifest")
project(":xdl-lsp-manifest").projectDir = file("lsp/xdl-lsp-manifest")
include(":xdl-editor-model")
project(":xdl-editor-model").projectDir = file("lsp/xdl-editor-model")
include(":xdl-editor-presentation")
project(":xdl-editor-presentation").projectDir = file("lsp/xdl-editor-presentation")
include(":xdl-editor-core")
project(":xdl-editor-core").projectDir = file("lsp/xdl-editor-core")
// endregion

// region Command-line applications
include(":xdl-fmt-cli")
project(":xdl-fmt-cli").projectDir = file("apps/xdl-fmt-cli")
// endregion

// region Agent skills
include(":xdl-lang")
// Deliberate: the directory of `:xdl-lang` is `agents/skills`, the directory of the marketplace, and not the plugin
// directory `agents/skills/xdl-lang`. A marketplace install of Claude Code copies the plugin directory to the machine
// of a user. A build script and a build directory in it would reach the user too.
project(":xdl-lang").projectDir = file("agents/skills")
include(":agent-skills-tests")
project(":agent-skills-tests").projectDir = file("agents/skills-tests")
// endregion

// region Agent eval of the edit planner
include(":edit-planner-eval")
project(":edit-planner-eval").projectDir = file("agents/edit-planner-eval")
// endregion

include(":tree-sitter")
