package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.yaml.snakeyaml.Yaml
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.AuthorityOrder
import xdl.defaults.ContributorId
import xdl.defaults.DefaultsComposer
import xdl.defaults.LayerId
import xdl.defaults.Layers
import xdl.defaults.presetResolver
import xdl.editor.EditSession.Companion.CONFIG_DOCUMENT
import xdl.editor.EditSession.Companion.PROJECT
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.lsp.ParsedSchema
import xdl.lsp.SchemaIndex
import java.io.File

/**
 * The golden scenarios of the editor model (`docs/specs/visual-editor-model.md` §7), read in the format below. Each
 * file under `editor-scenarios/` declares its `schemas` once, and its cases, each a `config` and the expected dump
 * of its `model` ([EditorModelDump]). The optional `hosts` are defaults documents, each with a `name`, a `layer` and
 * a `text`, lowest layer first. The config is evaluated at the [EditSession.PROJECT] layer above them.
 *
 * Unlike [EditSession.model], the model holds the errors and warnings of the defaults composition that are located
 * in the config.
 */
class EditorModelGoldenSpec : FunSpec({
    val dir = File(checkNotNull(EditorModelGoldenSpec::class.java.getResource("/editor-scenarios")).toURI())
    dir.listFiles { f -> f.name.endsWith(".yaml") }!!.sortedBy { it.name }.forEach { scenarioFile ->
        val scenario = Yaml().load<Map<String, Any>>(scenarioFile.readText())
        // SnakeYAML reads the scenario as untyped maps and lists. Each cast below follows the scenario format of
        // the doc comment of this class.
        @Suppress("UNCHECKED_CAST")
        val schemas = (scenario["schemas"] as List<Map<String, String>>).map { NamedSchema(it.getValue("name"), it.getValue("text")) }
        @Suppress("UNCHECKED_CAST")
        val hosts = scenario["hosts"] as List<Map<String, String>>? ?: emptyList()
        @Suppress("UNCHECKED_CAST")
        val cases = scenario["cases"] as List<Map<String, String>>

        context(scenarioFile.nameWithoutExtension) {
            cases.forEach { case ->
                test(case.getValue("name")) {
                    val registry = when (val built = SchemaRegistry.build(schemas)) {
                        is RegistryBuildResult.Built -> built.registry
                        is RegistryBuildResult.Errors -> error("schemas do not build: ${built.errors}")
                    }
                    val contributions = hosts.flatMap { host ->
                        val doc = parse(host.getValue("name"), host.getValue("text"))
                        DefaultsComposer.contributionsFor(
                            host.getValue("name"), doc.file, registry, LayerId(host.getValue("layer")), ContributorId(host.getValue("name")),
                        )
                    }
                    val layers = Layers.of((hosts.map { it.getValue("layer") } + PROJECT).distinct().map(::LayerId))
                    val parsed = parse("config", case.getValue("config"))
                    // As `EditSession` does, this test folds the rules of the config in at `PROJECT`. A config that
                    // hosts rules, such as a settings file, is then evaluated with them.
                    val own = DefaultsComposer.contributionsFor(CONFIG_DOCUMENT, parsed.file, registry, LayerId(PROJECT), ContributorId(CONFIG_DOCUMENT))
                    val resolution = DefaultsComposer.resolve(contributions + own, layers, AuthorityOrder.NONE, registry)
                    val result = Evaluator.evaluate(
                        registry, parsed.file, parsed.sourceMap,
                        resolution.environment, resolution.ruleResolver, resolution.presetResolver(PROJECT),
                    )
                    val index = SchemaIndex.build(schemas.map { schema ->
                        val p = xdl.schema.Parser.parse(schema.documentName, schema.source) as xdl.schema.ParseResult.Valid
                        ParsedSchema(schema.documentName, p.file, p.sourceMap)
                    })
                    val model = EditorModelBuilder.build(
                        registry, parsed.file, parsed.sourceMap, result, index,
                        defaultsErrors = resolution.environment.errors.filter { it.documentName == CONFIG_DOCUMENT },
                        presets = resolution.presets,
                        defaultsWarnings = resolution.environment.warnings.filter { it.documentName == CONFIG_DOCUMENT },
                        // The contributions of the hosts. The builder reads the rules of the config from its text.
                        presetSources = contributions,
                    )
                    val dump = EditorModelDump.render(model)
                    if (REGEN) regenerate(File("src/jvmTest/resources/editor-scenarios", scenarioFile.name), case.getValue("name"), dump)
                    else dump shouldBe case.getValue("model")
                }
            }
        }
    }
})

/**
 * Whether this spec writes the dump of each case into its `model:` block, in place of comparing them. A Gradle run
 * with `-Dxdl.regen=true` sets it, through `lsp/xdl-editor-core/build.gradle.kts`.
 */
private val REGEN = System.getProperty("xdl.regen") == "true"

/** Replaces the `model: |` block of the case named [name] in [file] with [dump], keeping the rest verbatim. */
private fun regenerate(file: File, name: String, dump: String) {
    val lines = file.readLines().toMutableList()
    val caseAt = lines.indexOfFirst { it.trim() == "- name: $name" }
    check(caseAt >= 0) { "case '$name' not found in ${file.name}" }
    val modelAt = (caseAt + 1 until lines.size).first { lines[it].trim() == "model: |" }
    val indent = lines[modelAt].takeWhile { it == ' ' } + "  "
    var end = modelAt + 1
    while (end < lines.size && (lines[end].isBlank() && end + 1 < lines.size && lines[end + 1].startsWith(indent) || lines[end].startsWith(indent))) end++
    val replacement = dump.trimEnd('\n').lines().map { indent + it }
    lines.subList(modelAt + 1, end).clear()
    lines.addAll(modelAt + 1, replacement)
    file.writeText(lines.joinToString("\n", postfix = "\n"))
}

private fun parse(name: String, text: String): ParseResult.Valid =
    Parser.parse(name, text) as? ParseResult.Valid ?: error("$name does not parse")
