package xdl.treesitter

import xdl.schema.Scenario
import xdl.schema.ScenarioLoader

/**
 * The reader of the valid [golden scenarios][Scenario] of `:schema-fixtures`, the sources of the corpus of
 * `tree-sitter-xdls`. It leaves out an invalid scenario, since a translator writes the S-expression of an AST.
 */
object XdlsScenarioReader {
    /**
     * The valid scenarios of each YAML file, in their order in the file, with the files in the order of their names
     * ([ScenarioLoader.loadAll]).
     */
    fun readValidScenariosByFile(): Map<String, List<Scenario>> =
        ScenarioLoader.loadAll()
            .filter { it.expected is Scenario.Ast }
            .groupBy { it.file }
}
