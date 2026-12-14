plugins {
    id("xdl.kotlin-module")
    application
}

dependencies {
    implementation(project(":xdl-schema"))
    implementation(project(":schema-fixtures"))
    implementation(project(":xdl-data"))
    implementation(project(":data-fixtures"))

    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

application {
    mainClass.set("xdl.treesitter.MainKt")
}

tasks.named<JavaExec>("run") {
    // The corpus paths of `main` are relative to the repository root.
    workingDir = rootDir
}

tasks.test {
    useJUnitPlatform()
    systemProperty("xdl.test.treeSitter", toolVersion("tree-sitter").get().isNotEmpty().toString())
    listOf("tree-sitter-xdls", "tree-sitter-xdl").forEach { grammar ->
        inputs.files(fileTree(grammar) { include("grammar.js", "src/**", "queries/**", "test/**") })
            .withPropertyName(grammar).withPathSensitivity(PathSensitivity.RELATIVE)
    }
    // Deliberate: in a build that runs both, this task runs after the rebuild tasks, which write `src/`, and does not
    // depend on them. A rebuild requires the tree-sitter CLI, and this task runs without it.
    mustRunAfter("rebuildXdlsGrammar", "rebuildXdlGrammar")
}

// The version of the tree-sitter CLI that generated the committed parsers. The rebuild tasks warn when the local CLI
// is another version, since another version writes a parser that differs at least in its banner line. A maintainer
// who changes this pin regenerates both grammars with the new version.
val ciPinnedTreeSitterCli = "0.25.9"

// Deliberate: the generated parser declares ABI 14 (`--abi 14`), and not 15, the default of the CLI. A parser of ABI 15
// requires a tree-sitter runtime of 0.25 or later. The runtime of Neovim 0.10 is older, and so is the runtime of an
// Emacs linked against an older libtree-sitter. The committed parsers declare 14, and with the flag so does a parser
// that any version of the CLI regenerates. The CLI 0.25 falls back to 14 when the grammar has no
// `tree-sitter.json`, and 0.27 does not.
//
// Deliberate: the command passes no `--no-bindings`. The flag has been a no-op since the CLI 0.24, and 0.27
// fails on it.
//
// Deliberate: `--output $soFile` gives the library the suffix `.so` on every platform, as nvim-treesitter names a
// parser library. Without it, `tree-sitter build` gives the suffix of the host, `.dylib` on macOS and `.dll` on
// Windows. On macOS, `dlopen` loads a Mach-O library whatever its suffix.
fun registerRebuildGrammarTask(taskName: String, dirName: String, soFile: String) {
    val command = "tree-sitter generate --abi 14 && tree-sitter build --output $soFile"
    tasks.register<Exec>(taskName) {
        description = "Rebuild $dirName: `$command`."
        group = "tree-sitter"
        val grammarDir = layout.projectDirectory.dir(dirName)
        workingDir = grammarDir.asFile
        commandLine("sh", "-c", command)
        inputs.file(grammarDir.file("grammar.js"))
        outputs.dir(grammarDir.dir("src"))
        outputs.file(grammarDir.file(soFile))
        val pinned = ciPinnedTreeSitterCli
        doFirst {
            val installed = runCatching {
                ProcessBuilder("tree-sitter", "--version").redirectErrorStream(true).start()
                    .inputStream.bufferedReader().readText().trim().substringAfterLast(' ')
            }.getOrNull()
            if (installed != null && installed != pinned) {
                logger.warn(
                    "$taskName: tree-sitter $installed is not the CI-pinned $pinned, so the regenerated " +
                        "sources will differ from what CI reproduces (.github/workflows/test.yml). " +
                        "Regenerate with $pinned before committing, or bump the pin in lockstep.",
                )
            }
        }
    }
}

registerRebuildGrammarTask("rebuildXdlsGrammar", "tree-sitter-xdls", "xdls.so")
registerRebuildGrammarTask("rebuildXdlGrammar", "tree-sitter-xdl", "xdl.so")

tasks.register("rebuildGrammars") {
    description = "Rebuild both tree-sitter grammars (xdls + xdl)."
    group = "tree-sitter"
    dependsOn("rebuildXdlsGrammar", "rebuildXdlGrammar")
}
