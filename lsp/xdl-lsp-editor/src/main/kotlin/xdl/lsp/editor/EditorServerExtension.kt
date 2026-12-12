package xdl.lsp.editor

import xdl.editor.model.EditorFeatures
import xdl.lsp.extension.ExtensionContext
import xdl.lsp.extension.ServerExtension
import xdl.lsp.extension.WriterView

/**
 * The server extension of the visual editor (`docs/specs/visual-editor-model.md` §12). It sends the notification
 * [EditorCommands.EDITOR_MODEL_CHANGED] and answers no command. The model and the plans come from `:xdl-lsp-planner`,
 * which the regular `xdl-lsp` package carries.
 */
class EditorServerExtension : ServerExtension {

    override val commands: List<String> = emptyList()

    override val features: Map<String, Int> =
        mapOf(EditorFeatures.EDITOR_MODEL_CHANGED to EditorFeatures.EDITOR_MODEL_CHANGED_VERSION)

    /** The context of the connected client, when that client asked for [EditorCommands.EDITOR_MODEL_CHANGED]. */
    @Volatile
    private var notifying: ExtensionContext? = null

    override fun initialize(context: ExtensionContext) {
        notifying = context.takeIf { it.booleanOption(EditorCommands.EDITOR_MODEL_CHANGED_OPTION) }
    }

    override fun execute(command: String, arguments: List<Any?>, server: WriterView): Any? =
        error("the visual editor's extension has no command: $command")

    override fun onReevaluated(uri: String) {
        notifying?.notify(EditorCommands.EDITOR_MODEL_CHANGED, EditorModelChangedParams(uri))
    }
}

/** The params of [EditorCommands.EDITOR_MODEL_CHANGED]: `{ "uri": "<document uri>" }`. */
data class EditorModelChangedParams(val uri: String = "")

/** The visual editor's notification name and the option that asks for it. */
object EditorCommands {

    /**
     * The notification `xdl/editorModelChanged`, with [EditorModelChangedParams]. The extension sends it from
     * [ServerExtension.onReevaluated], and only to a client that sets [EDITOR_MODEL_CHANGED_OPTION]. When it is sent,
     * and the state that a model asked for in response reads, are `docs/specs/visual-editor-model.md` §12.
     */
    const val EDITOR_MODEL_CHANGED = "xdl/editorModelChanged"

    /**
     * The boolean `initializationOptions` entry by which a client asks for [EDITOR_MODEL_CHANGED]
     * (`docs/specs/visual-editor-model.md` §12).
     */
    const val EDITOR_MODEL_CHANGED_OPTION = "editorModelChanged"
}
