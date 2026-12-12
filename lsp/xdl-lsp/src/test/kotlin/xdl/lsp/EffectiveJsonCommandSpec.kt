package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf

/**
 * The JSON exports `xdl.effectiveJson` and `xdl.contributionsJson` of a configuration whose evaluation the eval pool
 * has not committed, as right after `didOpen` (see `effectiveForExport` in `Coordinator.kt`).
 *
 * A cold test sends the command with no `awaitIdle`, which drains the eval pool. The command still runs after the
 * queued `didOpen` ([CoordinatorGate.onWriterAfterQueuedWork]).
 */
class EffectiveJsonCommandSpec : FunSpec({

    val schema = """
        root JavaLibrary {
          javaLib {
            name: String
            version: String?
          }
        }
    """.trimIndent() + "\n"

    val hostedSchema = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n" + schema

    val presetSchema = """
        root Settings {
          settings {
            defaults: [default]?
            presets: [String: default]?
          }
        }
    """.trimIndent() + "\n" + schema

    fun fixture() = fixtureWithSchema(schema, withDefaultsHost = false)

    fun Coordinator.effectiveJson(uri: String): String =
        executeCommand(ExplainCommands.EFFECTIVE_JSON, listOf(uri)).get() as String

    fun Coordinator.contributionsJson(uri: String): String =
        executeCommand(ExplainCommands.CONTRIBUTIONS_JSON, listOf(uri)).get() as String

    test("effectiveJson serves the tree once eval has settled (warm cache)") {
        val (fx, ws) = fixture()
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val json = fx.coordinator.effectiveJson(uri)

        json shouldNotContain "\"error\""
        json shouldContain "\"blockName\": \"javaLib\""
        json shouldContain "\"app\""
    }

    test("effectiveJson computes on a cold cache (nothing warms it first)") {
        val (fx, ws) = fixture()
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "javaLib {\n  name \"app\"\n}\n")

        val json = fx.coordinator.effectiveJson(uri)

        json shouldNotContain "\"error\""
        json shouldContain "\"blockName\": \"javaLib\""
    }

    test("contributionsJson computes on a cold cache (nothing warms it first)") {
        val (fx, ws) = fixture()
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "javaLib {\n  name \"app\"\n}\n")

        val json = fx.coordinator.contributionsJson(uri)

        json shouldNotContain "\"error\""
        json shouldContain "name"
    }

    test("contributionsJson reports the settings default, folded from the tree's own universe") {
        // The settings default stands for a contribution that a defaults environment folded from another universe
        // than the tree's would not report (see `EffectiveForExport` in `Coordinator.kt`).
        val (fx, ws) = fixtureWithSchema(hostedSchema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"1.0\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val json = fx.coordinator.contributionsJson(appUri)

        json shouldNotContain "\"error\""
        json shouldContain "\"kind\": \"default\""
        json shouldContain "\"layer\": \"settings\""
        json shouldContain "1.0"          // the contributed value, an XDL literal escaped for JSON
    }

    test("effectiveJson serializes a [String: default] preset map instead of failing") {
        // The values of the preset map (`docs/specs/presets-spec.md` §2) are `EffectiveDefaultsEntry` nodes, which
        // `EffectiveDefinitionJson` writes under the preset's name.
        val (fx, ws) = fixtureWithSchema(presetSchema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        fx.open(
            settingsUri,
            "settings {\n" +
                "  defaults [\n    javaLib { version \"1.0\" }\n  ]\n" +
                "  presets [\n    fast: javaLib { name \"fast\" }\n  ]\n" +
                "}\n",
        )
        fx.awaitIdle()

        val json = fx.coordinator.effectiveJson(settingsUri)

        json shouldContain "\"kind\": \"defaultsRules\""
        json shouldContain "\"fast\""
        json shouldContain "\"head\": \"javaLib\""
    }
})
