package xdl.lsp

import org.eclipse.lsp4j.ApplyWorkspaceEditParams
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ShowDocumentParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.Endpoint
import org.eclipse.lsp4j.services.LanguageClient
import java.util.concurrent.CompletableFuture

/**
 * The requests and notifications of the server to the client, other than the log, the diagnostics and the
 * registration of the file watchers. A function that returns a future completes it with the client's answer, or with
 * `false`, null for [showMessageRequest], when no client is connected.
 *
 * [fileLog] receives the lines of [showMessage] too, such as the warnings that a sync is stale or that a universe
 * failed to load. Such a message is gone when the user dismisses it. The other functions are requests and edits,
 * which mean nothing in a log file.
 */
internal class WindowClient(
    private val fileLog: FileLog? = null,
    private val client: () -> LanguageClient?,
) {

    /**
     * Sends [message] as a `window/showMessage`, for a state that no file of the user shows. Writes it to [fileLog]
     * too, at `WARN` for an error or a warning, and at `INFO` otherwise.
     */
    fun showMessage(type: MessageType, message: String) {
        client()?.showMessage(MessageParams(type, message))
        fileLog?.let {
            val line = "showMessage: $message"
            if (type == MessageType.Error || type == MessageType.Warning) it.warn(line) else it.info(line)
        }
    }

    /**
     * Asks the client to request the inlay hints again (`workspace/inlayHint/refresh`). A client requests them again
     * only after an edit of the document. The tree of a document also changes at an edit of a defaults host or of a
     * plugin descriptor, and at a rebuild of its schemas. Its hints are then stale until this request.
     */
    fun refreshInlayHints() {
        client()?.refreshInlayHints()
    }

    /**
     * Asks the client to request the semantic tokens again (`workspace/semanticTokens/refresh`). A client requests
     * them again only after an edit of the document. The semantic tokens highlight the `///` doc references of an open
     * `.xdls` by what they resolve to in its universe. An edit of another schema or a manifest load can rebuild that
     * universe.
     */
    fun refreshSemanticTokens() {
        client()?.refreshSemanticTokens()
    }

    /**
     * Sends the notification [method] with [params] to the client. It is the notification of a server
     * extension ([xdl.lsp.extension.ExtensionContext.notify]), which no interface of LSP4J declares. The
     * client proxy of LSP4J is also an [Endpoint] (`ServiceEndpoints.toServiceObject`), whose
     * [Endpoint.notify] sends any method. This function sends nothing to a client that is not an [Endpoint], such as
     * one built in process. Nothing waits for the client.
     */
    fun notify(method: String, params: Any?) {
        (client() as? Endpoint)?.notify(method, params)
    }

    /**
     * Sends the notification [method] with [params] in place of the `window/showMessage` warning [message], for a
     * client that asked for the notification. Writes [message] to [fileLog] at `WARN`, as [showMessage] does.
     */
    fun notifyInPlaceOfWarning(method: String, params: Any, message: String) {
        notify(method, params)
        fileLog?.warn("$method: $message")
    }

    /**
     * The title of the action that the user picks in a `window/showMessageRequest` with [actions] as its buttons, or
     * null when the user dismisses it or no client is connected.
     *
     * A cancel of the returned future cancels the request of LSP4J too, which then sends `$/cancelRequest`. A cancel
     * of a future derived with `thenApply` does not reach the future it derives from. A caller that stops waiting
     * cancels this future, such as `confirmPartialRename` in `Coordinator.kt` at its time limit.
     */
    fun showMessageRequest(message: String, actions: List<String>): CompletableFuture<String?> {
        val c = client() ?: return CompletableFuture.completedFuture(null)
        val params = ShowMessageRequestParams(actions.map { MessageActionItem(it) }).apply {
            type = MessageType.Info
            this.message = message
        }
        val request = c.showMessageRequest(params)
        val result = request.thenApply { it?.title }
        result.whenComplete { _, _ -> if (result.isCancelled) request.cancel(true) }
        return result
    }

    /** Whether the client applied [edit] (`workspace/applyEdit`). */
    fun applyEdit(edit: WorkspaceEdit): CompletableFuture<Boolean> {
        val c = client() ?: return CompletableFuture.completedFuture(false)
        return c.applyEdit(ApplyWorkspaceEditParams(edit)).thenApply { it?.isApplied ?: false }
    }

    fun showDocument(uri: String, range: Range): CompletableFuture<Boolean> {
        val c = client() ?: return CompletableFuture.completedFuture(false)
        val params = ShowDocumentParams(uri).apply {
            selection = range
            takeFocus = true
        }
        return c.showDocument(params).thenApply { it?.isSuccess ?: false }
    }
}
