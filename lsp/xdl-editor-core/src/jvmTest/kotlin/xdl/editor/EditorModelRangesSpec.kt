package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.AuthorityOrder
import xdl.defaults.ContributorId
import xdl.defaults.DefaultsComposer
import xdl.defaults.LayerId
import xdl.defaults.Layers
import xdl.defaults.presetResolver
import xdl.editor.model.Location
import xdl.editor.model.Node
import xdl.editor.model.Range
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The locations of the model's nodes that its dump does not print, `written`, `writtenValue` and `declaredAt`
 * (`docs/specs/visual-editor-model.md` §3). Each config is evaluated with the element of `tags` that [PLUGIN]
 * contributes from another document.
 */
class EditorModelRangesSpec : FunSpec({

    test("a written list's elements range over their literals") {
        val config = "app {\n  labels [\"a\", \"bb\"]\n}\n"
        val labels = build(config).child("labels")
        labels.child("labels[1]").written shouldBe range(config, "\"bb\"")
        labels.child("labels[1]").writtenValue shouldBe range(config, "\"bb\"")
    }

    test("a written map's entries range from key to value") {
        val config = "app {\n  env [\"K\": \"v\"]\n}\n"
        val entry = build(config).child("env").child("env[\"K\"]")
        entry.written shouldBe range(config, "\"K\": \"v\"")
        entry.writtenValue shouldBe range(config, "\"v\"")
    }

    test("a record element's properties range inside the element") {
        val config = "app {\n  services [{ name \"a\" }]\n}\n"
        val element = build(config).child("services").child("services[0]")
        element.written shouldBe range(config, "{ name \"a\" }")
        element.child("services[0].name").written shouldBe range(config, "name \"a\"")
    }

    test("in a composed list only the config element has ranges; the inherited one has its rule's location") {
        val config = "app {\n  tags { append [\"c\"] }\n}\n"
        val tags = build(config).child("tags")
        tags.child("tags[0]").written shouldBe null
        tags.child("tags[0]").source?.at?.document shouldBe "plugin.xdl"
        tags.child("tags[1]").written shouldBe range(config, "\"c\"")
    }

    context("the declaration of a node") {
        test("a property's declaration is its name in the schema, written or not") {
            val config = "app {\n  labels [\"a\"]\n}\n"
            val root = build(config)
            root.child("labels").declaredAt shouldBe Location("app.xdls", range(SCHEMA, "labels"))
            root.child("env").declaredAt shouldBe Location("app.xdls", range(SCHEMA, "env"))
            root.child("tags").declaredAt shouldBe Location("app.xdls", range(SCHEMA, "tags"))
        }

        test("a trait-supplied property's declaration is in the trait's document") {
            val root = build("app {\n}\n")
            root.child("owner").declaredAt shouldBe Location("named.xdls", range(NAMED, "owner"))
        }

        test("an extension's declaration is its type name; the root's its block name; an element has none") {
            val config = "app {\n  labels [\"a\"]\n  fast { level 2 }\n}\n"
            val root = build(config)
            val blockName = range(SCHEMA, "app {").let { Range(it.start, it.start + "app".length) }
            root.declaredAt shouldBe Location("app.xdls", blockName)
            root.child("fast").declaredAt shouldBe Location("app.xdls", range(SCHEMA, "Fast"))
            root.child("fast").child("fast.level").declaredAt shouldBe Location("app.xdls", range(SCHEMA, "level"))
            root.child("labels").child("labels[0]").declaredAt shouldBe null
        }
    }
})

private val SCHEMA = """
    record Svc { name: String }
    root Host { host { defaults: [default]? } }
    root App with Named {
      app {
        labels: [String]?
        env: [String: String]?
        services: [Svc]?
        tags: [String]?
      }
    }
    extension Fast for App { fast { level: Int? } }
""".trimIndent()

/** A second schema document, so that the trait that supplies a property of the root is not in the root's document. */
private val NAMED = """
    trait Named { owner: String? }
""".trimIndent()

private const val PLUGIN = """host { defaults [ app { tags { append ["p"] } } ] }"""

private fun build(config: String): Node {
    val registry = (SchemaRegistry.build(listOf(NamedSchema("app.xdls", SCHEMA), NamedSchema("named.xdls", NAMED))) as RegistryBuildResult.Built).registry
    val plugin = parse("plugin.xdl", PLUGIN)
    val contributions = DefaultsComposer.contributionsFor("plugin.xdl", plugin.file, registry, LayerId("plugin"), ContributorId("plugin.xdl"))
    val resolution = DefaultsComposer.resolve(contributions, Layers.of(listOf(LayerId("plugin"), LayerId(EditSession.PROJECT))), AuthorityOrder.NONE, registry)
    val parsed = parse("config", config)
    val result = Evaluator.evaluate(
        registry, parsed.file, parsed.sourceMap,
        resolution.environment, resolution.ruleResolver, resolution.presetResolver(EditSession.PROJECT),
    )
    return checkNotNull(EditorModelBuilder.build(registry, parsed.file, parsed.sourceMap, result).root)
}

private fun Node.child(id: String): Node = children.firstOrNull { it.id == id } ?: error("no child '$id' among ${children.map { it.id }}")

private fun range(text: String, snippet: String): Range {
    val start = text.indexOf(snippet).also { check(it >= 0) { "'$snippet' not in the config" } }
    return Range(start, start + snippet.length)
}

private fun parse(name: String, text: String): ParseResult.Valid =
    Parser.parse(name, text) as? ParseResult.Valid ?: error("$name does not parse")
