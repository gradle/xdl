package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.Position
import java.io.File
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf

/**
 * The hover of a container property written in a `[default]` rule body, which shows the composition of its ops
 * (`renderPropertyValueTail` in [EffectiveValueHover]).
 */
class RuleBodyContainerHoverSpec : FunSpec({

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

    fun hoverText(hover: org.eclipse.lsp4j.Hover?): String =
        hover?.contents?.let { if (it.isRight) it.right.value else "" } ?: ""

    test("hovering a rule body's container property renders its composition body") {
        val (fx, ws) = fixtureWithSchema(schema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val settingsText =
            "settings {\n" +
                "  defaults [\n" +
                "    javaLib { tags { append [\"a\", \"b\"] } }\n" +
                "  ]\n" +
                "}\n"
        fx.open(settingsUri, settingsText)
        fx.awaitIdle()

        // The cursor on `tags` in the rule body.
        val cursor = Position(2, settingsText.lines()[2].indexOf("tags") + 1)
        val text = hoverText(fx.coordinator.computeHover(settingsUri, cursor))

        text shouldContain "JavaLibrary.tags"
        text shouldContain "— composed from 1 contribution"
        text shouldContain "\"a\""
        text shouldContain "\"b\""
    }
})
