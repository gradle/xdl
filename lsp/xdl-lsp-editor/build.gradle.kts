plugins {
    id("xdl.kotlin-module")
    id("xdl.published-library")
}

description = "The server extension of the XDL language server that notifies the visual editor of a changed model."

dependencies {
    // The extension point, `ServerExtension` with the views that the server passes to it.
    implementation(project(":xdl-lsp"))
    // The name and the version of the feature that the extension announces, `EditorFeatures`, and the model and its
    // codec, which the tests read.
    implementation(project(":xdl-editor-model"))
    // TODO: Declare `:xdl-lsp-planner` as a `testImplementation` dependency, and drop `:xdl-editor-core`.
    // Today both are `implementation` dependencies, though the main code names a declaration of neither.
    //
    // `PlannerServerExtension`, which the tests run beside this module's extension, and the command names of
    // `PlannerCommands`.
    implementation(project(":xdl-lsp-planner"))
    // No code of this module, the tests included, names a declaration of `:xdl-editor-core`.
    implementation(project(":xdl-editor-core"))
    // Deliberate: each module below is declared, though it also reaches the compile classpath through an `api` edge
    // of `:xdl-lsp-core` or `:xdl-editor-model`. No reason for declaring it is recorded.
    //
    // The main code names no declaration of `:xdl-data`.
    implementation(project(":xdl-data"))
    // The main code names no declaration of `:xdl-defaults`.
    implementation(project(":xdl-defaults"))
    // The main code names no declaration of `:xdl-schema`.
    implementation(project(":xdl-schema"))
    // The main code names no declaration of `:xdl-text`.
    implementation(project(":xdl-text"))
    // The main code names no declaration of `:xdl-json`.
    implementation(project(":xdl-json"))

    // `ExtensionFixture`, `ServerFixture` and `InProcessClient`, which drive the coordinator and the server in process.
    testImplementation(testFixtures(project(":xdl-lsp")))
    // The protocol types of LSP4J, which the tests send and read, and its `JsonNotification`, which binds the
    // notification to a method of their client.
    //
    // Deliberate: it is declared, though it also reaches the test compile classpath through an `api` edge of
    // `:xdl-lsp-core`. No reason for declaring it is recorded.
    testImplementation(libs.lsp4j)
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

// The jars of the extension, as a variant; see `ToolingDistribution.SERVER_EXTENSION_USAGE`.
val serverImage = ToolingDistribution.installImage(project, "serverImage", ":xdl-lsp")
val serverExtensionImage = tasks.register<Sync>("serverExtensionImage") {
    // A local variable, so that the exclude spec below captures only the file collection, for the configuration cache.
    val image = serverImage
    inputs.files(image).withPropertyName("serverImage")
    from(tasks.jar)
    from(configurations.runtimeClasspath) {
        exclude { File(ToolingDistribution.imageDir(image), "lib/${it.name}").exists() }
    }
    into(layout.buildDirectory.dir("server-extension"))
}
configurations.consumable("serverExtensionElements") {
    attributes {
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, ToolingDistribution.SERVER_EXTENSION_USAGE))
    }
    outgoing.artifact(serverExtensionImage.map { it.destinationDir }) {
        type = ToolingDistribution.ARTIFACT_TYPE
        builtBy(serverExtensionImage)
    }
}
