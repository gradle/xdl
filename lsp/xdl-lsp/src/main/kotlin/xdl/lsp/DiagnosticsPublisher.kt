package xdl.lsp

import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.services.LanguageClient

/**
 * The `textDocument/publishDiagnostics` notifications of the server. It keeps the diagnostics last sent for each URI
 * to the client connected now, so that [publishIfChanged] skips a send that changes nothing. Each send and its
 * record are made under one lock, since the writer and the evaluation pool both publish. The record then holds the last
 * diagnostics that the client received.
 */
internal class DiagnosticsPublisher(private val client: () -> LanguageClient?) {

    private val lock = Any()
    private val sent = HashMap<String, List<Diagnostic>>()
    private var sentTo: LanguageClient? = null

    fun publish(uri: String, diagnostics: List<Diagnostic>) {
        send(uri, diagnostics, ifChanged = false)
    }

    /** [publish], unless [diagnostics] are the ones the client was last sent for [uri]. */
    fun publishIfChanged(uri: String, diagnostics: List<Diagnostic>) {
        send(uri, diagnostics, ifChanged = true)
    }

    fun clear(uri: String) {
        publish(uri, emptyList())
    }

    /**
     * Drops the record of what was last sent for [uri], so that the next [publishIfChanged] sends it. A client may
     * drop the diagnostics of a file when its buffer closes, and have none to show when the user opens it again.
     */
    fun forget(uri: String) {
        synchronized(lock) { sent.remove(uri) }
    }

    private fun send(uri: String, diagnostics: List<Diagnostic>, ifChanged: Boolean) {
        synchronized(lock) {
            val c = client() ?: return
            if (c !== sentTo) {
                sent.clear()
                sentTo = c
            }
            if (ifChanged && sent[uri] == diagnostics) return
            sent[uri] = diagnostics
            c.publishDiagnostics(PublishDiagnosticsParams(uri, diagnostics))
        }
    }
}
