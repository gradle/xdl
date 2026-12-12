plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The JSON codec of the XDL toolkit, with a byte-deterministic writer."

// Deliberate: the module has no production dependency, neither a third-party library nor another module of this
// repository but the compile-only `:xdl-annotations` of `xdl.published-library`. After the split, a maintainer can
// publish a module that depends on it to a Gradle repository, with no other dependency on this repository.
kotlin {
    sourceSets {
        jvmTest.dependencies {
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
            implementation(libs.kotest.property)
        }
    }
}
