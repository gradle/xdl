package xdl.treesitter

import xdl.data.Scenario
import xdl.data.ScenarioLoader

/**
 * The reader of the valid [golden scenarios][Scenario] of `:data-fixtures`, the sources of the corpus of
 * `tree-sitter-xdl`. It leaves out an invalid scenario, since a translator writes the S-expression of an AST.
 */
object XdlScenarioReader {
    /**
     * The valid scenarios of each YAML file, in their order in the file, with the files in the order of their names
     * ([ScenarioLoader.loadAll]).
     */
    fun readValidScenariosByFile(): Map<String, List<Scenario>> =
        ScenarioLoader.loadAll()
            .filter { it.expected is Scenario.Ast }
            .groupBy { it.file }
}
