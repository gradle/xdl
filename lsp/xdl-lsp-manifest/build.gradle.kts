plugins {
    id("xdl.kotlin-module")
    id("xdl.published-library")
}

description = "The disk format between the sync of a Gradle build and the XDL language server: the universe model, " +
    "its JSON encoding, and the writers and the reader of the universe files and the manifest."

// Deliberate: the module depends on no module of the Gradle integration of gradle/gradle, the producer of the format
// (`docs/specs/multiverse-manifest.md`). The producer takes this module as a published artifact.
dependencies {
    // Deliberate: the codec is `implementation` and not `api`, because no type of this module's surface is a
    // `xdl.json.Json`. A consumer reads and writes the format through the model, so it cannot write a shape the
    // model has no field for.
    implementation(project(":xdl-json"))

    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
    testImplementation(libs.kotest.property)
}
