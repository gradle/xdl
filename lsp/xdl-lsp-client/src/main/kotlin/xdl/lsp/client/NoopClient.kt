package xdl.lsp.client

import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.UnregistrationParams
import org.eclipse.lsp4j.services.LanguageClient
import java.util.concurrent.CompletableFuture

/**
 * The client side of the LSP connection, which LSP4J requires and which ignores every notification
 * of the server. `Validator` in `Main.kt` pulls the diagnostics, and does not read them from
 * `publishDiagnostics`.
 */
class NoopClient : LanguageClient {
    override fun telemetryEvent(obj: Any?) {}
    override fun publishDiagnostics(params: PublishDiagnosticsParams?) {}
    override fun showMessage(params: MessageParams?) {}
    override fun showMessageRequest(params: ShowMessageRequestParams?): CompletableFuture<MessageActionItem> =
        CompletableFuture.completedFuture(null)
    override fun logMessage(params: MessageParams?) {}
    // Deliberate: LSP4J's default implementation throws `UnsupportedOperationException`, and this one
    // acknowledges the request. A server may register a capability dynamically, for example a file
    // watcher (`xdl-lsp` in socket mode registers none).
    override fun registerCapability(params: RegistrationParams?): CompletableFuture<Void> =
        CompletableFuture.completedFuture(null)
    override fun unregisterCapability(params: UnregistrationParams?): CompletableFuture<Void> =
        CompletableFuture.completedFuture(null)
}
