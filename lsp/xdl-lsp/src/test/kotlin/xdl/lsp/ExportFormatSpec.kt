package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.io.File
import java.lang.reflect.Modifier
import xdl.json.Json
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf

/**
 * The format marker of the JSON exports, [ExplainCommands.EXPORT_FORMAT], the first field of every payload. The tests
 * run over [ExplainCommands.JSON_EXPORTS], and the last one fails when a `*_JSON` constant of [ExplainCommands] is
 * not in that list, so that a new export verb is checked with no change to this spec.
 */
class ExportFormatSpec : FunSpec({

    val schema = """
        root JavaLibrary {
          javaLib {
            name: String
          }
        }
    """.trimIndent() + "\n"

    /** The only argument that the export [command] takes. */
    fun argumentFor(command: String, uri: String, root: File): String =
        if (command == ExplainCommands.LIST_SCRIPTS_JSON) root.absolutePath else uri

    /** The text that a payload opens with, the marker first (see [xdl.lsp.json.exportObj]). */
    val markerPrefix = "{\n  \"format\": ${ExplainCommands.EXPORT_FORMAT},"

    test("every JSON export leads with the format marker") {
        val (fx, ws) = fixtureWithSchema(schema)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        for (command in ExplainCommands.JSON_EXPORTS) {
            withClue(command) {
                val payload = fx.coordinator.executeCommand(command, listOf(argumentFor(command, uri, ws))).get() as String
                payload shouldStartWith markerPrefix
                (Json.parse(payload) as Json.Obj)["format"] shouldBe Json.Num(ExplainCommands.EXPORT_FORMAT.toLong())
            }
        }
    }

    test("every *_JSON command constant is enumerated in JSON_EXPORTS") {
        val declared = ExplainCommands::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java && it.name.endsWith("_JSON") }
            .map { it.get(null) as String }

        withClue("the reflection gate found no *_JSON constants — it would pass vacuously") {
            declared.isEmpty() shouldBe false
        }
        declared.toSet() shouldBe ExplainCommands.JSON_EXPORTS.toSet()
    }
})
