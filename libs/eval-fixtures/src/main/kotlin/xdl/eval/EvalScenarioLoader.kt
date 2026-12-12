package xdl.eval

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.InputStream

/**
 * The reader of the [golden scenarios][EvalScenario] of the evaluator, from YAML files in the format of [loadFile].
 * [EvalScenarioRunner] runs the scenarios that it reads.
 */
object EvalScenarioLoader {
    /**
     * The scenarios that [loadFile] reads from each `.yaml` file directly under the classpath directory
     * `eval-scenarios/`. It reads the files in the order of their names. This module has no such directory, and the
     * test resources of a module that depends on it can hold one. When the classpath has several, it reads only the
     * first that `Class.getResource` finds.
     *
     * @throws IllegalArgumentException when the directory has no `.yaml` file, or when [loadFile] throws it for a
     * file.
     * @throws IllegalStateException when no directory or jar of the classpath holds `eval-scenarios/`, the class loader
     * cannot open a listed file, or [loadFile] throws it.
     * @throws org.yaml.snakeyaml.error.YAMLException when [loadFile] throws it for a file.
     */
    fun loadAll(): List<EvalScenario> {
        val resourceRoot = "/eval-scenarios/"
        val files = listResourceFiles(resourceRoot)
        require(files.isNotEmpty()) { "No scenario files found under $resourceRoot" }
        return files.flatMap { fileName ->
            val stream = EvalScenarioLoader::class.java.getResourceAsStream("$resourceRoot$fileName")
                ?: error("scenario file $fileName not found")
            stream.use { loadFile(fileName, it) }
        }
    }

    private fun listResourceFiles(resourceRoot: String): List<String> {
        val url = EvalScenarioLoader::class.java.getResource(resourceRoot)
            ?: error("scenarios directory not found at $resourceRoot")
        // `File` cannot list a directory in a jar.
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
     * The scenarios of the YAML text [input], with [fileName] as their [EvalScenario.file]. Those of `valid` come
     * first, and each list keeps its order in the text. The text is a map, and each of its keys is optional:
     *
     * - `environment`, a map whose list `schemas` holds the schemas of every scenario that has no `schemas` of its own.
     *   A schema is a map of a string `documentName` and a string `schema`, its source ([NamedSchema]).
     * - `valid`, a list of scenarios that must give no error. Each has a `definition` or a `resolution`, or both, and a
     *   `config` when it has a `definition`.
     * - `invalid`, a list of scenarios that must give errors. Each has a `config` and one of `buildErrors`,
     *   `evalErrors` and `defaultsErrors`, not two. It has a `partialDefinition` only beside `evalErrors`.
     *
     * A scenario is a map with a string `name`, which no other scenario of the text has. It may also have `schemas`,
     * `warnings`, `configWarnings`, `defaultsWarnings` and `resolution`, and at most one of `defaults` and
     * `contributors`. Its `schemas` is a list of schemas, as in `environment`. `contributors` is a list of maps, each
     * with a string `documentName`, `source` and `layer`, and a list of strings `dependsOn`, which may be absent. Every
     * other key holds a string. Of these keys, an optional one whose value is not a string reads as absent, and a
     * required one as missing.
     *
     * `definition`, `buildErrors`, `evalErrors` and `defaultsErrors` give [EvalScenario.expected]. The loader reads
     * `partialDefinition` into [EvalScenario.EvalErrors], and `warnings`, `configWarnings` and `defaultsWarnings` into
     * [EvalScenario.expectedWarnings], [EvalScenario.expectedConfigWarnings] and
     * [EvalScenario.expectedDefaultsWarnings]. It reads each other key of a scenario or a contributor into the property
     * of its name.
     *
     * No map repeats a key. A text whose value is null, such as an empty one, holds no scenario. The loader reads no
     * other key, at any level, and accepts one with no error; see the `TODO` at [EvalScenarioRunner.run].
     *
     * @throws IllegalArgumentException when a value is not the map or list it must be, two scenarios share a
     * name, or a scenario breaks a rule.
     * @throws IllegalStateException when a required string is missing, or `dependsOn` holds a value that is not a
     * string.
     * @throws org.yaml.snakeyaml.error.YAMLException when SnakeYAML cannot read [input] as one YAML document within the
     * limits of [LoaderOptions], with standard tags and no repeated key.
     */
    fun loadFile(fileName: String, input: InputStream): List<EvalScenario> {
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
        require(raw is Map<*, *>) { "$fileName: top-level must be a YAML map with 'environment', 'valid', and/or 'invalid'" }

        val defaultSchemas = parseSchemas(fileName, raw["environment"])
        val valid = parseValid(fileName, raw["valid"], defaultSchemas)
        val invalid = parseInvalid(fileName, raw["invalid"], defaultSchemas)
        val all = valid + invalid

        val duplicates = all.groupBy { it.name }.filterValues { it.size > 1 }.keys
        require(duplicates.isEmpty()) { "$fileName: duplicate scenario names: $duplicates" }

        return all
    }

    private fun parseSchemas(fileName: String, environment: Any?): List<NamedSchema> {
        if (environment == null) return emptyList()
        require(environment is Map<*, *>) { "$fileName: 'environment' must be a map" }
        val rawSchemas = environment["schemas"] ?: return emptyList()
        return parseSchemaList(fileName, "environment.schemas", rawSchemas)
    }

    private fun parseSchemaList(fileName: String, location: String, raw: Any?): List<NamedSchema> {
        require(raw is List<*>) { "$fileName: '$location' must be a list" }
        return raw.mapIndexed { idx, entry ->
            require(entry is Map<*, *>) { "$fileName: $location[$idx] must be a map" }
            val documentName = entry["documentName"] as? String
                ?: error("$fileName: $location[$idx]: missing 'documentName' string")
            val schema = entry["schema"] as? String
                ?: error("$fileName: $location[$idx]: missing 'schema' string")
            NamedSchema(documentName, schema)
        }
    }

    private fun parseValid(
        fileName: String,
        rawValid: Any?,
        defaultSchemas: List<NamedSchema>,
    ): List<EvalScenario> {
        if (rawValid == null) return emptyList()
        require(rawValid is List<*>) { "$fileName: 'valid' must be a list" }
        return rawValid.mapIndexed { idx, entry ->
            require(entry is Map<*, *>) { "$fileName: valid[$idx] must be a map" }
            val name = entry["name"] as? String
                ?: error("$fileName: valid[$idx]: missing 'name' string")
            val config = entry["config"] as? String
            val definition = entry["definition"] as? String
            val resolution = entry["resolution"] as? String
            require(definition != null || resolution != null) {
                "$fileName: scenario '$name': must specify at least one of 'definition' or 'resolution'"
            }
            require(config != null || definition == null) {
                "$fileName: scenario '$name': 'definition' requires 'config'"
            }
            val expected = definition?.let { EvalScenario.Definition(it) }
            val schemas = scenarioSchemas(fileName, name, entry["schemas"], defaultSchemas)
            val warnings = entry["warnings"] as? String
            val configWarnings = entry["configWarnings"] as? String
            val defaults = entry["defaults"] as? String
            val defaultsWarnings = entry["defaultsWarnings"] as? String
            val contributors = parseContributors(fileName, name, entry["contributors"])
            require(defaults == null || contributors == null) {
                "$fileName: scenario '$name': specify either 'defaults' or 'contributors', not both"
            }
            EvalScenario(
                file = fileName,
                name = name,
                schemas = schemas,
                config = config,
                expected = expected,
                expectedWarnings = warnings,
                defaults = defaults,
                expectedDefaultsWarnings = defaultsWarnings,
                contributors = contributors,
                resolution = resolution,
                expectedConfigWarnings = configWarnings,
            )
        }
    }

    private fun parseInvalid(
        fileName: String,
        rawInvalid: Any?,
        defaultSchemas: List<NamedSchema>,
    ): List<EvalScenario> {
        if (rawInvalid == null) return emptyList()
        require(rawInvalid is List<*>) { "$fileName: 'invalid' must be a list" }
        return rawInvalid.mapIndexed { idx, entry ->
            require(entry is Map<*, *>) { "$fileName: invalid[$idx] must be a map" }
            val name = entry["name"] as? String
                ?: error("$fileName: invalid[$idx]: missing 'name' string")
            val config = entry["config"] as? String
                ?: error("$fileName: scenario '$name': missing 'config' string")
            val resolution = entry["resolution"] as? String
            val schemas = scenarioSchemas(fileName, name, entry["schemas"], defaultSchemas)
            val warnings = entry["warnings"] as? String
            val configWarnings = entry["configWarnings"] as? String
            val defaults = entry["defaults"] as? String
            val defaultsWarnings = entry["defaultsWarnings"] as? String
            val contributors = parseContributors(fileName, name, entry["contributors"])
            require(defaults == null || contributors == null) {
                "$fileName: scenario '$name': specify either 'defaults' or 'contributors', not both"
            }

            val buildErrors = entry["buildErrors"] as? String
            val evalErrors = entry["evalErrors"] as? String
            val defaultsErrors = entry["defaultsErrors"] as? String
            val partialDefinition = entry["partialDefinition"] as? String
            require(listOf(buildErrors, evalErrors, defaultsErrors).count { it != null } == 1) {
                "$fileName: scenario '$name': must specify exactly one of 'buildErrors', 'evalErrors', or 'defaultsErrors'"
            }
            require(partialDefinition == null || evalErrors != null) {
                "$fileName: scenario '$name': 'partialDefinition' is only valid alongside 'evalErrors'"
            }
            val expectation: EvalScenario.Expectation = when {
                buildErrors != null -> EvalScenario.BuildErrors(buildErrors)
                defaultsErrors != null -> EvalScenario.DefaultsErrors(defaultsErrors)
                else -> EvalScenario.EvalErrors(evalErrors!!, partialDefinition)
            }
            EvalScenario(
                file = fileName,
                name = name,
                schemas = schemas,
                config = config,
                expected = expectation,
                expectedWarnings = warnings,
                defaults = defaults,
                expectedDefaultsWarnings = defaultsWarnings,
                contributors = contributors,
                resolution = resolution,
                expectedConfigWarnings = configWarnings,
            )
        }
    }

    private fun parseContributors(
        fileName: String,
        name: String,
        raw: Any?,
    ): List<EvalScenario.ContributorSource>? {
        if (raw == null) return null
        require(raw is List<*>) { "$fileName: scenario '$name': 'contributors' must be a list" }
        return raw.mapIndexed { idx, entry ->
            require(entry is Map<*, *>) { "$fileName: scenario '$name': contributors[$idx] must be a map" }
            val documentName = entry["documentName"] as? String
                ?: error("$fileName: scenario '$name': contributors[$idx]: missing 'documentName' string")
            val source = entry["source"] as? String
                ?: error("$fileName: scenario '$name': contributors[$idx]: missing 'source' string")
            val layer = entry["layer"] as? String
                ?: error("$fileName: scenario '$name': contributors[$idx]: missing 'layer' string")
            val rawDependsOn = entry["dependsOn"]
            val dependsOn = if (rawDependsOn == null) {
                emptyList()
            } else {
                require(rawDependsOn is List<*>) {
                    "$fileName: scenario '$name': contributors[$idx].dependsOn must be a list"
                }
                rawDependsOn.map { it as? String ?: error("$fileName: scenario '$name': contributors[$idx].dependsOn must be a list of strings") }
            }
            EvalScenario.ContributorSource(documentName, source, layer, dependsOn)
        }
    }

    private fun scenarioSchemas(
        fileName: String,
        name: String,
        raw: Any?,
        defaultSchemas: List<NamedSchema>,
    ): List<NamedSchema> {
        if (raw == null) return defaultSchemas
        return parseSchemaList(fileName, "scenario '$name': schemas", raw)
    }
}
