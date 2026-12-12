plugins {
    id("xdl.kotlin-module")
    id("xdl.published-library")
}

description = "The server extension of the XDL language server that answers the visual editor's model of a " +
    "configuration and plans its edits."

dependencies {
    // The extension point, `ServerExtension` with the views that the server passes to it, and `Timing`, the timing
    // trace of a command.
    implementation(project(":xdl-lsp"))
    // The builder of the model, the planner and the batch, with `EditorModelDump` and `ClassRefSlots`.
    implementation(project(":xdl-editor-core"))
    // Deliberate: each dependency below is declared, though it also reaches the compile classpath through an `api`
    // edge of `:xdl-lsp` or `:xdl-editor-core`. No reason for declaring it is recorded.
    //
    // The model, the op and the plan, with their JSON forms, `EditorModelJson` and `EditOpJson`.
    implementation(project(":xdl-editor-model"))
    // `SchemaIndex`, which a `ClassRefSlotsProvider` takes.
    implementation(project(":xdl-lsp-core"))
    // `Parser`, which parses each text that a batch reads, and its `ParseResult`.
    implementation(project(":xdl-data"))
    // `SchemaRegistry`, which a `ClassRefSlotsProvider` takes.
    implementation(project(":xdl-eval"))
    // The main code names no declaration of `:xdl-defaults`.
    implementation(project(":xdl-defaults"))
    // The main code names no declaration of `:xdl-schema`.
    implementation(project(":xdl-schema"))
    // The main code names no declaration of `:xdl-text`.
    implementation(project(":xdl-text"))
    // `Json`, which reads the ops and writes the `textSha` of an answer.
    implementation(project(":xdl-json"))
    // Gson, which LSP4J brings. The extension writes a `List` argument as JSON text with it, and reads a boolean one.
    implementation(libs.lsp4j)

    // `ExtensionFixture`, which drives the coordinator in process.
    testImplementation(testFixtures(project(":xdl-lsp")))
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}
