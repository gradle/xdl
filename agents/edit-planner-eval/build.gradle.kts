plugins {
    id("xdl.kotlin-module")
    application
}

application {
    mainClass = "xdl.editeval.MainKt"
    applicationName = "xdl-eval"
}

dependencies {
    // `SourceMap`, the parsers of the two languages, the registry, the evaluator and the composition of the defaults
    // and the presets. `TierOneBuild` evaluates the documents of a workspace with them.
    implementation(project(":xdl-text"))
    implementation(project(":xdl-schema"))
    implementation(project(":xdl-data"))
    implementation(project(":xdl-eval"))
    implementation(project(":xdl-defaults"))
    // The JSON codec of the run records, the call log and the output of the stand-in client (`Client`).
    implementation(project(":xdl-json"))
    // `SchemaIndex`, which the builder of the editor model takes.
    implementation(project(":xdl-lsp-core"))
    // The serializers of the JSON exports and `ExtensionPayloads`, with which the stand-in client writes the output
    // formats of the shipped client.
    implementation(project(":xdl-lsp"))
    // The editor model, the edit ops and their plans, the builder of the model, the planner and `EditBatch`.
    implementation(project(":xdl-editor-model"))
    implementation(project(":xdl-editor-core"))
    // The writers of the universe files and the manifest of a tier-2 run.
    implementation(project(":xdl-lsp-manifest"))
    // The reader of the task files and the patch file of the direct-edit skills, and the reader and the writer of the
    // file of a mid-task change.
    implementation(libs.snakeyaml)

    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

val gradleSkills: File? = providers.gradleProperty("evalGradleSkills").orNull?.let { file(it) }

tasks.test {
    // The tests read the workspaces, the tasks and the patch file under `evalDir`, and the shipped skills, in
    // `agents/skills/` beside it and in `gradleSkills`. These directories are inputs of the task, so that an edit to
    // one of them runs the tests again.
    systemProperty("evalDir", projectDir.absolutePath)
    gradleSkills?.let { systemProperty("gradleSkills", it.absolutePath) }
    inputs.dir(projectDir.resolve("workspaces")).withPropertyName("workspaces").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(projectDir.resolve("tasks")).withPropertyName("tasks").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(projectDir.resolve("skills")).withPropertyName("skillVariants").withPathSensitivity(PathSensitivity.RELATIVE)
    // Deliberate: the input of `agents/skills/` is its file tree without `build/`, and not `inputs.dir`. `build/` is
    // the build directory of `:xdl-lang`, and Gradle fails a task whose input holds an output of another task that it
    // does not depend on.
    inputs.files(fileTree(projectDir.resolve("../skills")) { exclude("build") })
        .withPropertyName("shippedSkills").withPathSensitivity(PathSensitivity.RELATIVE)
    // Deliberate: `inputs.files`, not `inputs.dir`. The Gradle property can name a directory that does not exist, and
    // Gradle fails the task on an input directory that does not exist.
    gradleSkills?.let {
        inputs.files(it).withPropertyName("gradleSkills").withPathSensitivity(PathSensitivity.RELATIVE)
    }
    // `ReadmeUsageSpec` compares the usage block of the README with `USAGE`, so an edit of the README runs it again.
    inputs.file(projectDir.resolve("README.md")).withPropertyName("readme").withPathSensitivity(PathSensitivity.RELATIVE)
}

// region agentEvals
// The runs of agents through the tasks (`docs/specs/edit-planner-eval.md` §8). The task fails when `xdl-eval run`
// fails; see `run` in `Main.kt`.
//
// Deliberate: `check` does not depend on the task. A run starts Claude Code, so it costs API usage and time, and its
// scores vary from run to run.

// Each property of `evalProperties` passes the option of `xdl-eval run` that it is named after (`USAGE` in
// `Main.kt`). A property that is not set passes its default below, when it has one.
val evalProperties = listOf("evalVariant", "evalModel", "evalTasks", "evalRuns", "evalJobs", "evalSkill", "evalOut", "evalApiKeyFile")
    .associateWith { providers.gradleProperty(it) }
tasks.register<Exec>("agentEvals") {
    group = "verification"
    description = "Run agents through the edit planner eval's tasks (xdl-eval run). Manual, not part of `check`."
    dependsOn(tasks.installDist)
    // The `xdl-lsp-client` of each run starts the installed `xdl-eval` again, and `xdl-eval` finds the tasks and the
    // workspaces from `XDL_EVAL_DIR`.
    executable = tasks.installDist.get().destinationDir.resolve("bin/xdl-eval").path
    environment("XDL_EVAL_DIR", projectDir.absolutePath)
    val props = evalProperties
    val gradleSkillsPath = gradleSkills?.absolutePath
    argumentProviders.add(CommandLineArgumentProvider {
        fun value(name: String, default: String? = null): String? = props.getValue(name).orNull ?: default
        val skills = gradleSkillsPath ?: throw GradleException(
            "agentEvals needs the Gradle property evalGradleSkills, a directory that holds the xdl-gradle-lang " +
                "plugin, such as the tools/skills directory of a Gradle distribution with XDL support"
        )
        val out = value("evalOut") ?: File(System.getProperty("java.io.tmpdir"), "xdl-eval-${System.currentTimeMillis()}").path
        listOf("run", "--out", out, "--gradle-skills", skills) +
            listOf("--variant", value("evalVariant", "direct-edit,structured-edit")!!, "--model", value("evalModel", "haiku")!!) +
            listOf("--runs", value("evalRuns", "1")!!, "--jobs", value("evalJobs", "4")!!, "--skill", value("evalSkill", "invoke")!!) +
            (value("evalTasks")?.let { listOf("--tasks", it) } ?: emptyList()) +
            (value("evalApiKeyFile")?.let { listOf("--api-key-file", it) } ?: emptyList())
    })
    outputs.upToDateWhen { false }
}
// endregion
