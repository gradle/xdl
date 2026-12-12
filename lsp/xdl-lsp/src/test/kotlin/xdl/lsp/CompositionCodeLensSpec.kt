package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.CleanMapEntry
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveProperty
import xdl.eval.ElementProvenance
import xdl.eval.Evaluator
import xdl.eval.PoisonContributor
import xdl.eval.PoisonedMapEntry
import xdl.eval.PrimitiveValue
import xdl.eval.Provenance
import xdl.eval.ResolvedMap
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildRegistry
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf
import xdl.text.SourceMap

/**
 * The code lens of a composed property, which counts its contributions, removals and conflicts and runs
 * [ExplainCommands.EXPLAIN_VALUE] ([CompositionCodeLensProvider]). The initialization option `provenance.codeLens`
 * turns it on.
 */
class CompositionCodeLensSpec : FunSpec({

    val schema = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        root JavaLibrary {
          javaLib {
            name: String
            tags: [String]?
          }
        }
    """.trimIndent() + "\n"

    fun fixtureWithSchema() = fixtureWithSchema(schema)

    test("a composed property (settings + config + one config remove) yields exactly '2 contributions · 1 removed — Explain'") {
        val (fx, ws) = fixtureWithSchema()
        fx.coordinator.setCompositionCodeLensEnabled(true)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"a\"] } }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"b\"] remove [\"a\"] }\n}\n")
        fx.awaitIdle()

        val lenses = fx.coordinator.computeCodeLenses(appUri)
        lenses shouldHaveSize 1
        val lens = lenses[0]
        lens.command.title shouldBe "2 contributions · 1 removed — Explain"
        lens.command.command shouldBe ExplainCommands.EXPLAIN_VALUE

        val args = ExplainCommands.parseExplainValueArgs(lens.command.arguments)
        checkNotNull(args) { "expected decodable explainValue args" }
        args.uri shouldBe appUri
        // Line 2 holds the property name `tags`.
        args.position.line shouldBe 2

        val explained = fx.coordinator.executeCommand(
            ExplainCommands.EXPLAIN_VALUE,
            ExplainCommands.explainValueArgs(args.uri, args.position),
        ).get() as String
        explained shouldContain "`tags`"
    }

    test("a scalar property yields no lens") {
        val (fx, ws) = fixtureWithSchema()
        fx.coordinator.setCompositionCodeLensEnabled(true)
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        fx.coordinator.computeCodeLenses(appUri).shouldBeEmpty()
    }

    test("the gate off yields none at all, even for a composed property") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"a\"] } }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"b\"] }\n}\n")
        fx.awaitIdle()

        fx.coordinator.computeCodeLenses(appUri).shouldBeEmpty()
    }

    context("K conflicts (a surviving poison in the subtree)") {
        // The tree is built by hand. A poisoned map entry comes from two contributors that do not depend on each
        // other, which the only defaults host of the fixture above does not give.

        fun trivialDefinition(): Pair<EffectiveDefinition, SourceMap> {
            val registry = buildRegistry(listOf(LspDoc("file:///s.xdls", "root T {\n  t {\n    name: String\n  }\n}\n")))
            val config = "t {\n  name \"x\"\n}\n"
            val parsed = DataParser.parse("file:///app.xdl", config)
            check(parsed is DataParseResult.Valid)
            val def = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap).definition!!
            return def to parsed.sourceMap
        }

        test("a surviving poison in the subtree is counted as K conflicts") {
            val (def, sm) = trivialDefinition()
            val strType = def.record.properties.first { it.name == "name" }.type
            val mapType = ResolvedMap(strType, strType)
            val cleanEntry = CleanMapEntry(
                EffectivePrimitive(PrimitiveValue.Str("kotlin"), strType, -1, -1),
                EffectivePrimitive(PrimitiveValue.Str("1.9"), strType, -1, -1),
                ElementProvenance(CompositionOrigin.Config, CompositionOp.PUT),
            )
            val poisonedEntry = PoisonedMapEntry(
                EffectivePrimitive(PrimitiveValue.Str("groovy"), strType, -1, -1),
                listOf(PoisonContributor("plugin-a = \"4.0\""), PoisonContributor("plugin-b = \"5.0\"")),
                "incomparable — neither depends on the other",
            )
            val composed = EffectiveComposedMap(
                entries = listOf(poisonedEntry, cleanEntry), removed = emptyList(), type = mapType, loc = -1, endLoc = -1,
            )
            val prop = EffectiveProperty("versions", mapType, composed, Provenance.Composed, nameLoc = 6, nameEndLoc = 14)
            val doctored = def.copy(record = def.record.copy(properties = listOf(prop)))

            val lenses = CompositionCodeLensProvider.compute(doctored, "file:///app.xdl", sm)
            lenses shouldHaveSize 1
            lenses[0].command.title shouldBe "1 contribution · ⚠ 1 conflict — Explain"
        }
    }
})
