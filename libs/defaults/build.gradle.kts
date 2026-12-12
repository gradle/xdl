plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The composition of the defaults and the presets of XDL configurations, over layers and contributors."

kotlin {
    sourceSets {
        commonMain.dependencies {
            // This module composes defaults over the registry, the evaluator and the defaults environment of
            // `:xdl-eval`.
            implementation(project(":xdl-eval"))
            // This module extracts the rules from the AST of a configuration. `:xdl-eval` declares `:xdl-data` as
            // `implementation`, an edge that does not reach this module.
            implementation(project(":xdl-data"))
            // No source set of this module names a declaration of `:xdl-schema`, and no member of `:xdl-eval` that it
            // calls names one in its signature.
            implementation(project(":xdl-schema"))
        }
        jvmTest.dependencies {
            // The golden harness, `EvalScenarioRunner`, which runs the scenarios with the extraction and the
            // composition of this module as its hooks, and the generators of `CompositionArbs`.
            implementation(project(":eval-fixtures"))
            // No test of this module reads YAML itself. `:eval-fixtures`, whose loader reads the scenarios with
            // snakeyaml, declares it as `api`.
            implementation(libs.snakeyaml)
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
            implementation(libs.kotest.property)
        }
    }
}
