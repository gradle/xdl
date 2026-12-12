package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import java.io.File
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf

/**
 * The "Show Effective Definition" code lens of a whole document. The initialization option
 * `provenance.documentLens` turns it on, apart from the lens of each composed property; see
 * `documentEffectiveDefinitionLensEnabled` in `Coordinator.kt`.
 */
class DocumentEffectiveDefinitionLensSpec : FunSpec({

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

    test("the gate on + a cached tree yields the top lens with exact title/command/args at line 0") {
        val (fx, ws) = fixtureWithSchema()
        fx.coordinator.setDocumentEffectiveDefinitionLensEnabled(true)
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val lenses = fx.coordinator.computeCodeLenses(appUri)
        lenses shouldHaveSize 1
        val lens = lenses[0]
        lens.command.title shouldBe "Show Effective Definition"
        lens.command.command shouldBe ExplainCommands.SHOW_EFFECTIVE_DEFINITION
        lens.command.arguments shouldBe ExplainCommands.showEffectiveDefinitionArgs(appUri)
        lens.range.start.line shouldBe 0
        lens.range.start.character shouldBe 0
        lens.range.end.line shouldBe 0
        lens.range.end.character shouldBe 0
    }

    test("the gate off (default) yields no document lens, even with a cached tree") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        fx.coordinator.computeCodeLenses(appUri).shouldBeEmpty()
    }

    test("both gates on: the document lens and the per-property lens coexist, document lens first") {
        val (fx, ws) = fixtureWithSchema()
        fx.coordinator.setDocumentEffectiveDefinitionLensEnabled(true)
        fx.coordinator.setCompositionCodeLensEnabled(true)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"a\"] } }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"b\"] }\n}\n")
        fx.awaitIdle()

        val lenses = fx.coordinator.computeCodeLenses(appUri)
        lenses shouldHaveSize 2

        val docLens = lenses[0]
        docLens.command.title shouldBe "Show Effective Definition"
        docLens.command.command shouldBe ExplainCommands.SHOW_EFFECTIVE_DEFINITION
        docLens.range.start.line shouldBe 0

        val propLens = lenses[1]
        propLens.command.command shouldBe ExplainCommands.EXPLAIN_VALUE
        propLens.command.title shouldBe "2 contributions — Explain"
    }
})
