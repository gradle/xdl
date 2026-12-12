plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The canonical formatter of the XDL schema and configuration languages."

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(project(":xdl-text"))
            implementation(project(":xdl-schema"))
            implementation(project(":xdl-data"))
        }
        jvmTest.dependencies {
            // The golden scenarios of the two parsers, and `Dumper`.
            implementation(project(":schema-fixtures"))
            implementation(project(":data-fixtures"))
            // The reader of the format scenarios of this module.
            implementation(libs.snakeyaml)
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
        }
    }
}
