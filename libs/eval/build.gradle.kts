plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The XDL schema registry and evaluator: it builds a set of schemas into a registry, and evaluates a " +
    "configuration against it into an effective definition with the provenance of each value."

kotlin {
    sourceSets {
        commonMain.dependencies {
            // This module reads `xdl.text` itself: `SourceMap` and the locations of its diagnostics, `renderDouble`
            // for a float literal, and `DocReferenceScanner` and `DocTextMap` for `XdlsDocResolver`. `:xdl-text` also
            // reaches the compile classpath through the `api` edges of `:xdl-schema` and `:xdl-data`.
            implementation(project(":xdl-text"))
            implementation(project(":xdl-schema"))
            implementation(project(":xdl-data"))
        }
        jvmTest.dependencies {
            // The golden harness, `EvalScenarioRunner` with its loader, and the property generators of
            // `CompositionArbs`. They are a module of their own, not test fixtures, for the reason that
            // `libs/eval-fixtures/build.gradle.kts` gives.
            implementation(project(":eval-fixtures"))
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
        }
    }
}
