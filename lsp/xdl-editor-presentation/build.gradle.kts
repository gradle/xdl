plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The presentation rules of the XDL visual editor over its model."

kotlin {
    sourceSets {
        commonMain.dependencies {
            // The editor model, whose nodes and edit operations this module reads. It is `api`, since the public
            // functions take and return its types, such as `Node`, `Control` and `Location`.
            api(project(":xdl-editor-model"))
        }
        jvmTest.dependencies {
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
        }
    }
}
