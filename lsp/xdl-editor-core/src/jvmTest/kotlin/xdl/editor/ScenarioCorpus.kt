package xdl.editor

import org.yaml.snakeyaml.Yaml
import xdl.data.ParseResult
import xdl.data.Parser
import java.io.File

/**
 * The documents of the golden scenarios, as a corpus for the tests that check a property of every model or every
 * plan. Each case of `editor-scenarios/` and `edit-scenarios/` gives its `config`, and an edit case with a `result`
 * gives that text too. Each document has the schemas and the hosts of its file. A document that does not parse is
 * left out, since such a document does not reach the builder (`docs/specs/visual-editor-model.md` §3).
 */
internal object ScenarioCorpus {

    /** One document, with the schemas and the hosts of its scenario file. */
    class Doc(val file: String, val case: String, val schemas: List<Pair<String, String>>, val hosts: List<Triple<String, String, String>>, val config: String) {
        val label: String get() = "$file / $case"
        fun session(): EditSession = EditSession(schemas, config, hosts)
        override fun toString(): String = label
    }

    val docs: List<Doc> by lazy { load("/editor-scenarios") + load("/edit-scenarios") }

    private fun load(resource: String): List<Doc> {
        val dir = File(checkNotNull(ScenarioCorpus::class.java.getResource(resource)).toURI())
        return dir.listFiles { f -> f.name.endsWith(".yaml") }!!.sortedBy { it.name }.flatMap { scenarioFile ->
            val scenario = Yaml().load<Map<String, Any>>(scenarioFile.readText())
            // SnakeYAML reads the scenario as untyped maps and lists. Each cast below follows the scenario format
            // of `EditorModelGoldenSpec` and `EditPlanGoldenSpec`.
            @Suppress("UNCHECKED_CAST")
            val schemas = (scenario["schemas"] as List<Map<String, String>>).map { it.getValue("name") to it.getValue("text") }
            @Suppress("UNCHECKED_CAST")
            val hosts = (scenario["hosts"] as List<Map<String, String>>? ?: emptyList())
                .map { Triple(it.getValue("name"), it.getValue("layer"), it.getValue("text")) }
            @Suppress("UNCHECKED_CAST")
            val cases = scenario["cases"] as List<Map<String, Any>>
            val name = scenarioFile.nameWithoutExtension
            cases.flatMap { case ->
                val caseName = case.getValue("name").toString()
                listOfNotNull(case["config"]?.toString(), case["result"] as String?)
                    .distinct()
                    .filter { Parser.parse("corpus", it) is ParseResult.Valid }
                    .mapIndexed { i, text -> Doc(name, if (i == 0) caseName else "$caseName (result)", schemas, hosts, text) }
            }
        }
    }
}
