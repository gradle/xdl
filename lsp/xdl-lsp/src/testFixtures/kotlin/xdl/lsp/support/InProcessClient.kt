package xdl.lsp.support

import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowDocumentParams
import org.eclipse.lsp4j.ShowDocumentResult
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.services.LanguageClient
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * A client of the server for tests. It records the diagnostics, the messages and the documents to show that the server
 * sends, and its requests to refresh semantic tokens. A test reads them after it drives the server. It answers a
 * `window/showMessageRequest` with no action. It is open, so that the test of a server extension can add a
 * `@JsonNotification` handler for a notification of the extension.
 */
open class InProcessClient : LanguageClient {

    private val diagnosticsByUri = ConcurrentHashMap<String, MutableList<List<Diagnostic>>>()
    private val logMessages = mutableListOf<MessageParams>()
    private val showMessages = mutableListOf<MessageParams>()
    private val showDocuments = mutableListOf<ShowDocumentParams>()
    private val semanticTokensRefreshes = AtomicInteger(0)

    override fun publishDiagnostics(params: PublishDiagnosticsParams) {
        diagnosticsByUri.compute(params.uri) { _, prior ->
            (prior ?: mutableListOf()).also { it.add(params.diagnostics.toList()) }
        }
    }

    override fun showMessage(params: MessageParams) {
        synchronized(showMessages) { showMessages.add(params) }
    }

    override fun showMessageRequest(params: ShowMessageRequestParams): CompletableFuture<MessageActionItem> =
        CompletableFuture.completedFuture(null)

    override fun logMessage(params: MessageParams) {
        synchronized(logMessages) { logMessages.add(params) }
    }

    override fun telemetryEvent(obj: Any) {
    }

    override fun refreshSemanticTokens(): CompletableFuture<Void> {
        semanticTokensRefreshes.incrementAndGet()
        return CompletableFuture.completedFuture(null)
    }

    override fun showDocument(params: ShowDocumentParams): CompletableFuture<ShowDocumentResult> {
        synchronized(showDocuments) { showDocuments.add(params) }
        return CompletableFuture.completedFuture(ShowDocumentResult(true))
    }

    /**
     * The `window/showDocument` requests received, when there are at least [atLeast], waiting at most [timeoutMillis].
     *
     * @throws IllegalStateException when fewer arrive in time.
     */
    fun awaitShowDocument(atLeast: Int, timeoutMillis: Long = 2_000): List<ShowDocumentParams> {
        var snap = emptyList<ShowDocumentParams>()
        val reached = pollUntil(timeoutMillis) {
            snap = synchronized(showDocuments) { showDocuments.toList() }
            snap.size >= atLeast
        }
        if (reached) return snap
        val final = synchronized(showDocuments) { showDocuments.toList() }
        error("showDocument count reached only ${final.size}/$atLeast within ${timeoutMillis}ms")
    }

    /** `workspace/semanticTokens/refresh` requests received so far. */
    fun semanticTokensRefreshCount(): Int = semanticTokensRefreshes.get()

    /** The diagnostics last published for [uri], or null when none were. */
    fun lastDiagnosticsFor(uri: String): List<Diagnostic>? =
        diagnosticsByUri[uri]?.toList()?.lastOrNull()

    fun publishCount(uri: String): Int =
        diagnosticsByUri[uri]?.size ?: 0

    fun snapshotLogMessages(): List<MessageParams> =
        synchronized(logMessages) { logMessages.toList() }

    /**
     * The diagnostics last published for [uri], when at least [atLeast] publishes for it have arrived, waiting at most
     * [timeoutMillis].
     *
     * @throws IllegalStateException when fewer arrive in time.
     */
    fun awaitPublishCount(uri: String, atLeast: Int, timeoutMillis: Long = 2_000): List<Diagnostic> {
        if (pollUntil(timeoutMillis) { publishCount(uri) >= atLeast }) return lastDiagnosticsFor(uri).orEmpty()
        error("publishCount for $uri reached only ${publishCount(uri)}/$atLeast within ${timeoutMillis}ms")
    }

    /**
     * Waits at most [timeoutMillis] until the diagnostics last published for [uri] equal [expected]. When the server
     * is idle, a publish that it wrote can still be in the pipe, or not yet read by the client's thread.
     *
     * @throws IllegalStateException when they do not equal [expected] in time.
     */
    fun awaitFinalDiagnostics(
        uri: String,
        expected: List<Diagnostic>,
        timeoutMillis: Long = 2_000,
    ) {
        if (pollUntil(timeoutMillis) { lastDiagnosticsFor(uri) == expected }) return
        val actual = lastDiagnosticsFor(uri)
        error("expected diagnostics for $uri to converge to $expected within ${timeoutMillis}ms; last was $actual")
    }

    /** Whether [done] holds within [timeoutMillis], tested every [POLL_MILLIS] until it does. */
    private inline fun pollUntil(timeoutMillis: Long, done: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (done()) return true
            Thread.sleep(POLL_MILLIS)
        }
        return false
    }

    private companion object {
        const val POLL_MILLIS = 10L
    }
}
