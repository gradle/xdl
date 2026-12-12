plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The data of the XDL visual editor: the model of a configuration, its edit operations and their plans, " +
    "with their JSON forms."

// Deliberate: the model and its edit operations are in a module of their own, and not in the module that builds the
// model from an evaluation. A module of a client's user interface can then depend on this module without the
// evaluator. Its only production dependency is `:xdl-json`, besides the compile-only `:xdl-annotations` of
// `xdl.published-library`.
kotlin {
    sourceSets {
        commonMain.dependencies {
            // The codec of the wire forms of the model and of the edit operations. It is `api`, since
            // `EditorModelJson` and `EditOpJson` take and return its `Json` values.
            api(project(":xdl-json"))
        }
        jvmTest.dependencies {
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
        }
    }
}
