plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The lexical and positional substrate of the XDL parsers: source locations, the packed token list, the " +
    "scanners of literals and the surface tokens."

kotlin {
    sourceSets {
        jvmTest.dependencies {
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
        }
    }
}
