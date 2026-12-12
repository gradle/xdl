package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionKind
import xdl.data.ast.ConfigFile
import xdl.eval.EffectiveDefinition
import xdl.lsp.support.crossFileFixture
import xdl.text.SourceMap

/**
 * The "Compose as" refactors of [ComposeAsRefactor] on a container property whose written value is a non-empty list
 * or map literal, in a configuration body and in a defaults rule body.
 */
class ComposeAsRefactorSpec : FunSpec({

    val uri = "file:///app.xdl"

    val schema = """
        package demo
        root Cfg {
          cfg {
            tags: [String]
            deps: [String: String]
            name: String
          }
        }
        root Host {
          host {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    /** The parse of a configuration and its evaluated tree, which the refactor reads. */
    class Rig(val file: ConfigFile, val sourceMap: SourceMap, val definition: EffectiveDefinition)

    fun rigFor(config: String, withDefaults: Boolean = false): Rig {
        val fx = crossFileFixture("file:///s.xdls" to schema, uri to config, withDefaults = withDefaults)
        val parsed = fx.xdlDocs.single { it.uri == uri }
        return Rig(parsed.file, parsed.sourceMap, fx.effectiveDefinitions.getValue(uri))
    }

    fun actionsAt(config: String, cursor: Int, withDefaults: Boolean = false): List<CodeAction> {
        val rig = rigFor(config, withDefaults)
        return ComposeAsRefactor.actionsFor(uri, config, rig.file, rig.sourceMap, rig.definition, cursor)
    }

    context("a list literal offers append and prepend, wrapping the original bytes verbatim") {
        val listConfig = "cfg {\n  tags [\"a\", \"b\"]\n}\n"

        test("non-empty list literal offers 'Compose as append' / 'Compose as prepend', cursor on the name") {
            val actions = actionsAt(listConfig, listConfig.indexOf("tags"))

            actions.map { it.title } shouldBe listOf("Compose as 'append'", "Compose as 'prepend'")
            actions.forEach { it.kind shouldBe CodeActionKind.RefactorRewrite }

            val appendEdit = actions[0].edit.changes.getValue(uri).single()
            appendEdit.newText shouldBe "{ append [\"a\", \"b\"] }"
            val prependEdit = actions[1].edit.changes.getValue(uri).single()
            prependEdit.newText shouldBe "{ prepend [\"a\", \"b\"] }"

            // The append edit replaces the span of the written value and nothing around it.
            val rig = rigFor(listConfig)
            val start = rig.sourceMap.offsetOfLspPosition(appendEdit.range.start)
            val end = rig.sourceMap.offsetOfLspPosition(appendEdit.range.end)
            listConfig.substring(start, end) shouldBe "[\"a\", \"b\"]"
        }

        test("cursor anywhere inside the list value also offers the fix (not just the name)") {
            actionsAt(listConfig, listConfig.indexOf("\"a\"") + 1).map { it.title } shouldBe
                listOf("Compose as 'append'", "Compose as 'prepend'")
            actionsAt(listConfig, listConfig.indexOf("[\"a\"")).map { it.title } shouldBe
                listOf("Compose as 'append'", "Compose as 'prepend'")
        }
    }

    context("a map literal offers put only") {
        val mapConfig = "cfg {\n  deps [\"k\": \"v\"]\n}\n"

        test("non-empty map literal offers only 'Compose as put'") {
            val actions = actionsAt(mapConfig, mapConfig.indexOf("deps"))

            actions.map { it.title } shouldBe listOf("Compose as 'put'")
            val edit = actions.single().edit.changes.getValue(uri).single()
            edit.newText shouldBe "{ put [\"k\": \"v\"] }"

            val rig = rigFor(mapConfig)
            val start = rig.sourceMap.offsetOfLspPosition(edit.range.start)
            val end = rig.sourceMap.offsetOfLspPosition(edit.range.end)
            mapConfig.substring(start, end) shouldBe "[\"k\": \"v\"]"
        }
    }

    context("a rule-body host gets the same fix, with no special-casing") {
        val ruleConfig = "host {\n  defaults [\n    cfg { tags [\"a\"] }\n  ]\n}\n"

        test("a defaults rule body's container property also offers the fix") {
            val actions = actionsAt(ruleConfig, ruleConfig.indexOf("tags"), withDefaults = true)

            actions.map { it.title } shouldBe listOf("Compose as 'append'", "Compose as 'prepend'")
            val edit = actions[0].edit.changes.getValue(uri).single()
            edit.newText shouldBe "{ append [\"a\"] }"
        }
    }

    context("exclusions") {
        test("an empty list literal offers nothing (the empty-seed reset fix's territory)") {
            val config = "cfg {\n  tags []\n}\n"
            actionsAt(config, config.indexOf("tags")) shouldBe emptyList()
        }

        test("an empty map literal offers nothing") {
            val config = "cfg {\n  deps [:]\n}\n"
            actionsAt(config, config.indexOf("deps")) shouldBe emptyList()
        }

        test("a value already written as an op-record (AnonymousBlock) offers nothing") {
            val config = "cfg {\n  tags { append [\"a\"] }\n}\n"
            actionsAt(config, config.indexOf("tags")) shouldBe emptyList()
        }

        test("a scalar property offers nothing") {
            val config = "cfg {\n  name \"x\"\n}\n"
            actionsAt(config, config.indexOf("name")) shouldBe emptyList()
        }
    }
})
