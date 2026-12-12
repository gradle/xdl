package xdl.lsp.editor

// The fixtures of the specs of this module: the coordinator with the planner and this module's extension, the model
// that the planner answers, the notifications of this module, and the hash of a text.

import io.kotest.core.TestConfiguration
import io.kotest.engine.spec.tempdir
import xdl.editor.model.EditorModel
import xdl.editor.model.EditorModelJson
import xdl.json.Json
import xdl.lsp.planner.PlannerCommands
import xdl.lsp.planner.PlannerServerExtension
import xdl.lsp.support.ExtensionFixture
import java.io.File
import java.security.MessageDigest

/**
 * The coordinator with the planner ([PlannerServerExtension]) and [EditorServerExtension] in process, and its
 * workspace, which holds [schema]; see [ExtensionFixture.withSchema] for the other parameters.
 */
internal fun TestConfiguration.fixture(
    schema: String,
    withDefaultsHost: Boolean = true,
    bootstrap: String? = null,
    onNotification: ((method: String, params: Any?) -> Unit)? = null,
): Pair<ExtensionFixture, File> {
    val (fx, ws) = ExtensionFixture.withSchema(
        tempdir(), schema, listOf(PlannerServerExtension(), EditorServerExtension()), bootstrap, withDefaultsHost, onNotification,
    )
    return autoClose(fx) to ws
}

/** The model that [PlannerCommands.EDITOR_MODEL] answers for the document [uri], decoded. */
internal fun ExtensionFixture.editorModel(uri: String): EditorModel =
    EditorModelJson.decode(Json.parse(executeCommand(PlannerCommands.EDITOR_MODEL, listOf(uri)).get() as String))

/** The document URIs of the [EditorCommands.EDITOR_MODEL_CHANGED] notifications that [this] recorded, in order. */
internal fun ExtensionFixture.editorModelChanges(): List<String> =
    notifications.filter { it.first == EditorCommands.EDITOR_MODEL_CHANGED }.map { (it.second as EditorModelChangedParams).uri }

/** The hash of [text] that a model's `textSha` carries; see [xdl.lsp.extension.ConfigDocument.textSha]. */
internal fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
