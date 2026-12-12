package xdl.treesitter

import io.kotest.core.spec.style.StringSpec
import java.io.File

/**
 * The parse of each corpus by its grammar, which must give the S-expressions of the corpus. They are those the
 * translators wrote ([main]) and those of the corpus file `handwritten.txt`.
 */
class TreeSitterIntegrationSpec : StringSpec({
    val cliAvailable = isTreeSitterCliAvailable()

    "tree-sitter test against the xdls corpus".config(enabled = cliAvailable) {
        runTreeSitterTest("tree-sitter-xdls")
    }

    "tree-sitter test against the xdl corpus".config(enabled = cliAvailable) {
        runTreeSitterTest("tree-sitter-xdl")
    }
})

private fun runTreeSitterTest(grammarDirName: String) {
    // Gradle runs the tests in the project directory of `:tree-sitter`, which holds the two grammar directories.
    val grammarDir = File(grammarDirName)
    check(grammarDir.isDirectory) {
        "expected $grammarDirName/ at ${grammarDir.absolutePath} — " +
            "this test runs from :tree-sitter's projectDir"
    }
    val proc = ProcessBuilder("tree-sitter", "test")
        .directory(grammarDir)
        .redirectErrorStream(true)
        .start()
    val output = proc.inputStream.bufferedReader().readText()
    val exit = proc.waitFor()
    check(exit == 0) {
        "tree-sitter test failed in $grammarDirName: exit $exit:\n$output"
    }
}

private fun isTreeSitterCliAvailable(): Boolean {
    return try {
        val proc = ProcessBuilder("which", "tree-sitter")
            .redirectErrorStream(true)
            .start()
        proc.waitFor() == 0
    } catch (_: Exception) {
        false
    }
}
