plugins {
    id("xdl.kotlin-module")
    application
    // The install image as a variant, for the modules that run the client; see `xdl.tooling-distribution`.
    id("xdl.tooling-distribution")
    id("xdl.published-library")
}

description = "xdl-lsp-client, the command-line client of the XDL language server: it validates files, reads the " +
    "JSON exports of the server and edits configurations through its edit planner."

application {
    mainClass = "xdl.lsp.client.MainKt"
    applicationName = "xdl-lsp-client"
}

dependencies {
    // Deliberate: the client depends on LSP4J and on no module of this repository, to stay a thin LSP client
    // any agent or editor can run. The compile-only `:xdl-annotations` of `xdl.published-library` is the only
    // exception. The client speaks standard LSP to the server. It mirrors the server's command names, its
    // export format, the keys of its announcement of features and the feature of the edit planner as values
    // (`EXECUTE_COMMANDS` and `EDIT_PLANNER` in `Main.kt`, `Json.EXPORT_FORMAT`), and `Json` in this module
    // writes the JSON.
    implementation(libs.lsp4j)

    testImplementation(project(":xdl-lsp"))
    // The schema and config pair of `WebAppFixture`, and `shortSocketDir`, which these tests share with the
    // server's tests.
    testImplementation(testFixtures(project(":xdl-lsp")))
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

// The test task depends on both install images, since several specs run the installed client binary, and
// some the installed server too.
//
// Why a module shares its image as a variant is in `xdl.tooling-distribution`.
val lspImage = ToolingDistribution.installImage(project, "lspDist", ":xdl-lsp")

// A project cannot resolve a consumable configuration it declares, so this module's image is the output of its
// `installDist` task.
val clientImage = files(tasks.named<Sync>("installDist").map { it.destinationDir })

tasks.test {
    // Deliberate: Gradle serializes the argument provider below into the configuration cache. A lambda
    // that reads the script-level `val`s captures the script object with them, which is not
    // serializable. A local of this block captures only the `FileCollection`.
    val lspFiles = lspImage
    val clientFiles = clientImage

    // `ChannelStreamsTwinSpec` compares the two source files of the `ChannelStreams` twin. A comment-only edit
    // to the `:xdl-lsp` copy that shifts no code line leaves every class file on this task's classpath
    // unchanged. Without the file inputs, the task would stay up to date after it.
    val repoRoot = projectDir.parentFile.parentFile
    systemProperty("repoRoot", repoRoot.absolutePath)
    inputs.files(
        file("src/main/kotlin/xdl/lsp/client/ChannelStreams.kt"),
        File(repoRoot, "lsp/xdl-lsp/src/main/kotlin/xdl/lsp/ChannelStreams.kt"),
    ).withPropertyName("channelStreamsTwins").withPathSensitivity(PathSensitivity.RELATIVE)
    // `SocketPathSpec` sources the hook's socket-path library and compares the derived paths with
    // `SocketPath`'s, and `HooksSpec` runs the hooks. A shell-only edit changes no class file either.
    inputs.dir(File(repoRoot, "agents/skills/xdl-lang/hooks"))
        .withPropertyName("hooks").withPathSensitivity(PathSensitivity.RELATIVE)
    // `ReadmeUsageSpec` compares the usage block of this module's `README.md` with `USAGE`. A README
    // edit changes no class file either.
    inputs.file(file("README.md")).withPropertyName("readme").withPathSensitivity(PathSensitivity.RELATIVE)

    // The images are inputs, not only system properties; see `ToolingDistribution.installImage`.
    inputs.files(lspFiles).withPropertyName("lspImage").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(clientFiles).withPropertyName("clientImage").withPathSensitivity(PathSensitivity.RELATIVE)
    // The lambda captures the `FileCollection`s and resolves them at execution; see
    // `ToolingDistribution.imageDir`.
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "-DxdlLspBin=${File(ToolingDistribution.imageDir(lspFiles), "bin/xdl-lsp")}",
            "-DxdlLspClientBin=${File(ToolingDistribution.imageDir(clientFiles), "bin/xdl-lsp-client")}",
        )
    })
}
