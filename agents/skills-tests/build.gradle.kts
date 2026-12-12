plugins {
    id("xdl.kotlin-module")
}

dependencies {
    // The parsers, the registry build, the evaluator and `XdlsDocResolver`, which the specs run on the gallery files.
    testImplementation(project(":xdl-schema"))
    testImplementation(project(":xdl-data"))
    testImplementation(project(":xdl-eval"))

    // The language server, which `ServerFixture` of its test fixtures runs in process, with the workspace of
    // `WebAppFixture`. LSP4J gives the types of the messages that a spec sends to the server.
    testImplementation(project(":xdl-lsp"))
    testImplementation(testFixtures(project(":xdl-lsp")))
    testImplementation(libs.lsp4j)
    // The JSON codec, which parses the plugin manifests and `marketplace.json`.
    testImplementation(project(":xdl-json"))

    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

val pluginArchive = ToolingDistribution.skillPluginArchive(project, "skillPlugin", ":xdl-lang")

tasks.test {
    // The specs read the skills, the tree-sitter examples and the `LICENSE` of the repository as files of the checkout,
    // under its root.
    systemProperty("repoRoot", rootDir.absolutePath)
    jvmArgumentProviders.add(
        objects.newInstance(SystemPropertyPathArgumentProvider::class.java).apply {
            systemPropertyName.set("pluginArchive")
            location.from(pluginArchive)
        },
    )

    // A system property is a string only. Without these inputs, an edit of a gallery file would leave this task up
    // to date, and the configuration cache would reuse its run. The specs read the `agents/skills/` tree, and the
    // tree-sitter examples that `GalleryValiditySpec` compares with the language gallery. The paths are relative,
    // since the specs read the layout and the content of the trees, not where the checkout is.
    //
    // Deliberate: the paths are under `rootDir`, and not read from the model of the `:tree-sitter` project. Isolated
    // projects forbid a project to read the model of another.
    //
    // Deliberate: the input of `agents/skills/` is its file tree without `build/`, and not `inputs.dir`. `build/` is
    // the build directory of `:xdl-lang`, and Gradle fails a task whose input holds an output of another task that it
    // does not depend on.
    inputs.files(fileTree(rootDir.resolve("agents/skills")) { exclude("build") })
        .withPropertyName("agentSkills").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootDir.resolve("tree-sitter/tree-sitter-xdls/examples"))
        .withPropertyName("treeSitterXdlsExamples").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootDir.resolve("tree-sitter/tree-sitter-xdl/examples"))
        .withPropertyName("treeSitterXdlExamples").withPathSensitivity(PathSensitivity.RELATIVE)
}

// region Skill evals
// Deliberate: `check` does not depend on these tasks. Each runs a Python harness that drives the `claude` CLI. A run
// costs model usage and time, and its results vary from run to run.
//
// A task fails on an error of its harness, such as an absent `claude` or no eval graded, and never on an eval
// score. The tasks run `claude` and `python3` from the `PATH` of the Gradle daemon.

val behaviorEvals = tasks.register<Exec>("behaviorEvals") {
    group = "verification"
    description = "Run the behavior evals of xdl-authoring (agents/skills/evals-harness/run_evals.py)."
    workingDir = rootDir
    commandLine(
        "python3", rootDir.resolve("agents/skills/evals-harness/run_evals.py").absolutePath, "--skill", "xdl-authoring",
    )
    outputs.upToDateWhen { false }
}

// The agent runs of `:edit-planner-eval:agentEvals` start Claude Code with `--bare`, which reads no login. Without
// an API key, `agentEvals` would fail on an error of its harness.
val agentEvalsKey = providers.gradleProperty("evalApiKeyFile").orElse(providers.environmentVariable("ANTHROPIC_API_KEY"))
tasks.register("skillEvals") {
    group = "verification"
    description = "Run the behavior evals of xdl-authoring, and the edit planner eval with an API key. " +
        "Manual — NOT part of `check`."
    dependsOn(behaviorEvals)
    if (agentEvalsKey.orNull?.isNotEmpty() == true) dependsOn(":edit-planner-eval:agentEvals")
}
// endregion
