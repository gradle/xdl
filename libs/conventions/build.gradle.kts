plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The rules that the layers of the XDL tools compute identically: the escape of an XDL name to a Java " +
    "identifier, the grammar of a class reference and the labels of the branches of a union."

// Deliberate: the module has no production dependency, not even `:xdl-text`, but the compile-only `:xdl-annotations` of
// `xdl.published-library`; see `docs/specs/conventions-charter.md` §2.
kotlin {
    sourceSets {
        jvmTest.dependencies {
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
            // The laws of `JavaNamesSpec` and `JavaClassNamesSpec` are property checks over generated names.
            implementation(libs.kotest.property)
        }
    }
}
