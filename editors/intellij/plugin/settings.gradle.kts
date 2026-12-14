// Deliberate: this build is standalone, and not a project or an included build of the repository's root build. The
// root build then never configures the IntelliJ Platform Gradle Plugin or resolves an IDE distribution. The
// gradle/gradle composite that includes the root build has no artifact of an IDE to verify either. A run of this build
// names it with `-p editors/intellij/plugin`. The shapes that lost are in `docs/specs/intellij-lsp4ij-plugin.md` §4.1.
rootProject.name = "xdl-intellij"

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

// The server, and the server extension and the two modules of the visual editor, come from the root build, whose
// projects Gradle substitutes for their coordinates: `org.gradle.xdl:xdl-lsp`, `xdl-lsp-editor`, `xdl-editor-model` and
// `xdl-editor-presentation` (`build.gradle.kts`).
includeBuild("../../..")
