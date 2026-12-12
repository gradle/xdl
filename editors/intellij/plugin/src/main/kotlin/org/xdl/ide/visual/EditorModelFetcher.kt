package org.xdl.ide.visual

import com.google.gson.JsonPrimitive
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.redhat.devtools.lsp4ij.LSPIJUtils
import org.eclipse.lsp4j.ExecuteCommandParams
import org.xdl.ide.XdlServerFeatures
import org.xdl.ide.XdlServerState
import xdl.editor.model.Control
import xdl.editor.model.EditorModel
import xdl.editor.model.EditorModelJson
import xdl.editor.model.Node
import xdl.json.Json
import java.util.concurrent.CompletableFuture

/**
 * The `xdl.editorModel` request of the Visual tab, which asks the XDL server for the editor model of a
 * document. The request takes its server from [XdlServerAccess].
 *
 * Deliberate: the request does not use LSP4IJ's `CommandExecutor`, which returns a pending request before the server
 * is up. That request then fails.
 */
internal object EditorModelFetcher {

    const val COMMAND = "xdl.editorModel"

    /** The result of [fetch]. */
    sealed interface Result {
        data class Model(val model: EditorModel) : Result
        /** The server refused, for example because the text does not parse. The editor keeps its last model. */
        data class Failed(val message: String) : Result
        /** No XDL server is running for the project, for example while it starts. */
        data object NoServer : Result
        /**
         * The server does not serve the editor model at the version of the plugin, and the fetch sends it no command.
         * [message] says which server runs and what to do (`docs/specs/intellij-lsp4ij-plugin.md` §4.13).
         */
        data class Unsupported(val message: String) : Result
    }

    fun fetch(project: Project, file: VirtualFile): CompletableFuture<Result> {
        val uri = LSPIJUtils.toUri(file).toASCIIString()
        return XdlServerAccess.forFile(project, file)
            .thenCompose { item ->
                if (item == null) CompletableFuture.completedFuture(Result.NoServer)
                else item.initializedServer.thenCompose { server ->
                    // Deliberate: the gates read the capabilities of the server of `item`, which the command goes to,
                    // and not the announcement that `XdlServerState` recorded for the project.
                    val experimental = item.serverCapabilities?.experimental
                    val unsupported = XdlServerState.of(project).unsupported(XdlServerFeatures.Feature.EDIT_PLANNER, experimental)
                    if (unsupported != null) CompletableFuture.completedFuture<Result>(Result.Unsupported(unsupported))
                    else {
                        val classFields = XdlServerFeatures.status(experimental, XdlServerFeatures.Feature.CLASS_REF) == XdlServerFeatures.Status.SERVED
                        VisualTiming.mark("fetch.server")
                        server.workspaceService.executeCommand(ExecuteCommandParams(COMMAND, listOf<Any>(uri)))
                            .thenApply<Result> { value ->
                                VisualTiming.mark("fetch.received")
                                val model = EditorModelJson.decode(Json.parse(commandResultText(value)))
                                Result.Model(if (classFields) model else withoutClassFields(model)).also { VisualTiming.mark("fetch.decoded") }
                            }
                    }
                }
            }
            .exceptionally { error -> Result.Failed(rootMessage(error)) }
    }

    private fun rootMessage(error: Throwable): String {
        var cause: Throwable = error
        while (cause.cause != null && cause.cause !== cause) cause = cause.cause!!
        return cause.message ?: cause.javaClass.simpleName
    }
}

/**
 * The JSON text of the server's result [value] for a command of the Visual tab. LSP4J gives it as a Gson
 * `JsonPrimitive` or as a `String`.
 *
 * @throws IllegalStateException when [value] is neither a `JsonPrimitive` nor a `String`.
 */
internal fun commandResultText(value: Any?): String = when (value) {
    is JsonPrimitive -> value.asString
    is String -> value
    else -> error("unexpected result ${value?.javaClass?.name}")
}

/**
 * [model] with no class field (`docs/specs/visual-editor-model.md` §5.1), for a server that does not serve `classRef`
 * at the version of the plugin.
 *
 * Deliberate: the fetch drops the class fields from the model, and no reader of a class field checks the
 * announcement. Every reader then reads the model of a server without the class fields, which it already handles.
 */
internal fun withoutClassFields(model: EditorModel): EditorModel = model.copy(root = model.root?.let(::withoutClassFields))

private fun withoutClassFields(node: Node): Node =
    node.copy(type = node.type.copy(control = withoutClassFields(node.type.control)), children = node.children.map(::withoutClassFields))

private fun withoutClassFields(control: Control): Control = when (control) {
    is Control.Text -> control.copy(classRef = null)
    is Control.ListOf -> control.copy(element = withoutClassFields(control.element))
    is Control.MapOf -> control.copy(key = withoutClassFields(control.key), value = withoutClassFields(control.value))
    is Control.Union -> control.copy(branches = control.branches.map { it.copy(control = it.control?.let(::withoutClassFields)) })
    else -> control
}
