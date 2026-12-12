package xdl.lsp.planner

// The fixtures that the specs of this module share. They are the coordinator with the planner and its model, the
// schema and the hosts of the preset tests, and the hash of a text.

import io.kotest.core.TestConfiguration
import io.kotest.engine.spec.tempdir
import xdl.editor.model.EditorModel
import xdl.editor.model.EditorModelJson
import xdl.json.Json
import xdl.lsp.support.ExtensionFixture
import java.io.File
import java.security.MessageDigest

/**
 * The coordinator with [PlannerServerExtension] in process, and its workspace, which holds [schema]; see
 * [ExtensionFixture.withSchema] for the other parameters. The spec closes the coordinator when it ends.
 */
internal fun TestConfiguration.fixture(
    schema: String,
    withDefaultsHost: Boolean = true,
    bootstrap: String? = null,
): Pair<ExtensionFixture, File> {
    val (fx, ws) = ExtensionFixture.withSchema(tempdir(), schema, listOf(PlannerServerExtension()), bootstrap, withDefaultsHost, null)
    return autoClose(fx) to ws
}

/** The model that [PlannerCommands.EDITOR_MODEL] answers for the document [uri], decoded. */
internal fun ExtensionFixture.editorModel(uri: String): EditorModel =
    EditorModelJson.decode(Json.parse(executeCommand(PlannerCommands.EDITOR_MODEL, listOf(uri)).get() as String))

/**
 * The Gradle bootstrap, reduced to the slots of rules and presets of its plugin descriptor; see
 * [ExtensionFixture.withSchema].
 */
internal val DESCRIPTOR_BOOTSTRAP = """
    root PluginDescriptor {
      plugin {
        defaults: [default]?
        presets: [String: default]?
      }
    }
""".trimIndent() + "\n"

/**
 * A schema whose `settings` block holds the rules and the presets of the defaults host, with a root, a record and an
 * extension that a preset can head.
 */
internal val PRESET_SCHEMA = """
    extension Hot for App {
      hot {
        interval: Int = 5
      }
    }
    record Res {
      cpu: Int = 1
    }
    root Settings {
      settings {
        defaults: [default]?
        presets: [String: default]?
      }
    }
    root App {
      app {
        port: Int = 8080
        res: Res?
      }
    }
""".trimIndent() + "\n"

/**
 * The defaults host of [PRESET_SCHEMA], with one preset of each head kind. `fast` heads a root, `big` a record and
 * `quick` an extension. The XDL doc comments of the first two give each a display name.
 */
internal val PRESET_SETTINGS = "settings {\n  presets [\n" +
    "    /// # Fast app\n" +
    "    fast: app { port 7070 }\n" +
    "    /// # Big\n" +
    "    big: Res { cpu 8 }\n" +
    "    quick: hot { interval 1 }\n" +
    "  ]\n}\n"

/** The hash of [text] that a `textSha` carries (`docs/specs/visual-editor-edits.md` §1). */
internal fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
