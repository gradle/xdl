package xdl.treesitter

import java.io.File

/**
 * Writes the corpus of each tree-sitter grammar from the valid golden scenarios of a fixture module, which
 * [XdlsScenarioReader] and [XdlScenarioReader] read. `./gradlew :tree-sitter:run` runs it, from the repository root.
 * Why it writes the corpus from the golden scenarios is in `docs/specs/tree-sitter-grammars.md` §3.2.
 *
 * The output depends only on the scenarios, in their order in each YAML file. A corpus that it writes again from
 * unchanged scenarios then equals the committed corpus.
 */
fun main() {
    runXdls()
    runXdl()
}

private fun runXdls() {
    val targetDir = File("tree-sitter/tree-sitter-xdls/test/corpus/from-schema-goldens")
    val byFile = XdlsScenarioReader.readValidScenariosByFile()
    CorpusWriter.writeAll(targetDir, byFile, { it.name }, { it.schema }, XdlsTranslator::translate)
    val total = byFile.values.sumOf { it.size }
    println("[xdls] Wrote $total entries across ${byFile.size} files to ${targetDir.path}")
}

private fun runXdl() {
    val targetDir = File("tree-sitter/tree-sitter-xdl/test/corpus/from-data-goldens")
    val byFile = XdlScenarioReader.readValidScenariosByFile()
    CorpusWriter.writeAll(targetDir, byFile, { it.name }, { it.source }, XdlTranslator::translate)
    val total = byFile.values.sumOf { it.size }
    println("[xdl] Wrote $total entries across ${byFile.size} files to ${targetDir.path}")
}
