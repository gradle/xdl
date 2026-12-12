package xdl.treesitter

import java.io.File

/**
 * The writer of a tree-sitter corpus from golden scenarios. Each scenario is a block of a corpus file, with its name,
 * its source and the S-expression of its translation:
 *
 * ```text
 * ==================
 * scenario name
 * ==================
 *
 * <source verbatim>
 *
 * ---
 *
 * <S-expression from the translator>
 * ```
 */
object CorpusWriter {
    private const val DIVIDER = "=================="
    private const val CORPUS_FILE_SUFFIX = ".txt"

    /**
     * Replaces the corpus files of [targetDir] with one file for each YAML file of [scenariosByFile], such as
     * `roots.txt` for `roots.yaml`. Deletes every `.txt` file of [targetDir] first, so that a YAML file that a
     * maintainer removes or renames leaves no corpus file behind.
     *
     * It is generic over the type of a scenario, since `:schema-fixtures` and `:data-fixtures` declare two `Scenario`
     * classes with no common supertype.
     */
    fun <T> writeAll(
        targetDir: File,
        scenariosByFile: Map<String, List<T>>,
        name: (T) -> String,
        source: (T) -> String,
        translate: (String) -> String,
    ) {
        targetDir.mkdirs()
        targetDir.listFiles { f -> f.isFile && f.name.endsWith(CORPUS_FILE_SUFFIX) }
            ?.forEach { it.delete() }
        scenariosByFile.forEach { (yamlFile, scenarios) ->
            val stem = yamlFile.removeSuffix(".yaml")
            val outputFile = File(targetDir, "$stem$CORPUS_FILE_SUFFIX")
            outputFile.writeText(formatFile(scenarios, name, source, translate))
        }
    }

    private fun <T> formatFile(
        scenarios: List<T>,
        name: (T) -> String,
        source: (T) -> String,
        translate: (String) -> String,
    ): String = buildString {
        scenarios.forEachIndexed { idx, scenario ->
            if (idx > 0) append('\n')
            append(DIVIDER).append('\n')
            append(name(scenario)).append('\n')
            append(DIVIDER).append('\n')
            append('\n')
            val src = source(scenario)
            append(src)
            if (!src.endsWith("\n")) append('\n')
            append('\n')
            append("---").append('\n')
            append('\n')
            append(translate(src)).append('\n')
        }
    }
}
