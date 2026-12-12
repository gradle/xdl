package xdl.data

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.InputStream

/**
 * The reader of the [golden scenarios][Scenario] in the YAML files of this module's `data-scenarios/` resources.
 * Other modules compare each scenario with the parse of its source, or read the valid ones as sources that the parser
 * accepts.
 */
object ScenarioLoader {
    /**
     * The scenarios that [loadFile] reads from each `.yaml` file directly under the resource directory
     * `data-scenarios/`, with the files in the order of their names.
     *
     * @throws IllegalArgumentException when [loadFile] throws it for a file.
     * @throws IllegalStateException when [loadFile] throws it for a file.
     * @throws org.yaml.snakeyaml.error.YAMLException when [loadFile] throws it for a file.
     */
    fun loadAll(): List<Scenario> {
        // This directory differs from the directory of `:schema-fixtures`, `/schema-scenarios/`. A module that reads
        // both puts both modules on one classpath, where `getResource` finds a path in only the first entry that holds
        // it.
        val resourceRoot = "/data-scenarios/"
        val files = listResourceFiles(resourceRoot)
        require(files.isNotEmpty()) { "No scenario files found under $resourceRoot" }
        return files.flatMap { fileName ->
            val stream = ScenarioLoader::class.java.getResourceAsStream("$resourceRoot$fileName")
                ?: error("scenario file $fileName not found")
            stream.use { loadFile(fileName, it) }
        }
    }

    private fun listResourceFiles(resourceRoot: String): List<String> {
        val url = ScenarioLoader::class.java.getResource(resourceRoot)
            ?: error("scenarios directory not found at $resourceRoot")
        // This module's resources are a directory or a jar on the classpath, and `File` cannot list a directory
        // inside a jar.
        return when (url.protocol) {
            "file" -> java.io.File(url.toURI()).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".yaml") }
                ?.map { it.name }
                ?.sorted()
                .orEmpty()
            "jar" -> {
                val prefix = resourceRoot.removePrefix("/").removeSuffix("/") + "/"
                val jarConn = url.openConnection() as java.net.JarURLConnection
                jarConn.jarFile.use { jar ->
                    jar.entries().asSequence()
                        .map { it.name }
                        .filter { it.startsWith(prefix) && it.endsWith(".yaml") && !it.removePrefix(prefix).contains('/') }
                        .map { it.removePrefix(prefix) }
                        .sorted()
                        .toList()
                }
            }
            else -> error("Unsupported scenarios URL protocol: ${url.protocol}")
        }
    }

    /**
     * The scenarios of the YAML text [input], in their order in the text, with [fileName] as their [Scenario.file].
     * The text is a list of maps, one per scenario. Each has a string `name`, a string `source` and its
     * [expectation][Scenario.Expectation], which is a string `ast` or a string `errors`, not both. No two scenarios of
     * the text have the same name, and no map repeats a key. A text whose value is null, such as an empty one, holds no
     * scenario.
     *
     * @throws IllegalArgumentException when the text is not a list of maps, two scenarios have the same name, or a
     * scenario has no expectation or two.
     * @throws IllegalStateException when a scenario has no string `name` or no string `source`.
     * @throws org.yaml.snakeyaml.error.YAMLException when [input] is unreadable, is not one YAML document within the
     * limits of [LoaderOptions], has a non-standard tag, or repeats a key.
     */
    fun loadFile(fileName: String, input: InputStream): List<Scenario> {
        val options = LoaderOptions().apply {
            isAllowDuplicateKeys = false
        }
        val yaml = Yaml(
            SafeConstructor(options),
            org.yaml.snakeyaml.representer.Representer(org.yaml.snakeyaml.DumperOptions()),
            org.yaml.snakeyaml.DumperOptions(),
            options,
        )
        val raw = yaml.load<Any?>(input)
            ?: return emptyList()
        require(raw is List<*>) { "$fileName: top-level must be a YAML list of scenarios" }

        val scenarios = raw.mapIndexed { idx, entry ->
            require(entry is Map<*, *>) { "$fileName[$idx]: scenario must be a map" }
            val name = entry["name"] as? String
                ?: error("$fileName[$idx]: missing 'name' string")
            val source = entry["source"] as? String
                ?: error("$fileName: scenario '$name': missing 'source' string")
            val ast = entry["ast"] as? String
            val errors = entry["errors"] as? String
            require((ast == null) != (errors == null)) {
                "$fileName: scenario '$name': must specify exactly one of 'ast' or 'errors'"
            }
            val expectation: Scenario.Expectation =
                if (ast != null) Scenario.Ast(ast) else Scenario.Errors(errors!!)
            Scenario(fileName, name, source, expectation)
        }

        val duplicates = scenarios.groupBy { it.name }.filterValues { it.size > 1 }.keys
        require(duplicates.isEmpty()) { "$fileName: duplicate scenario names: $duplicates" }

        return scenarios
    }
}
