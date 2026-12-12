package xdl.lsp

/**
 * The documents that one connection of the socket server has open, which the server closes when the connection ends
 * ([XdlLanguageServer.Connection.closeOpenDocuments]).
 *
 * The socket server ([SocketServer]) outlives each connection, and every request reads the text of an open document in
 * place of its file on disk. A client can die between a `didOpen` and its `didClose`, at a Ctrl-C or a killed CI job.
 * Its text would then stay in the shared store until the server stops. Every later validation that reads the file
 * would then read that text, and nothing would show or clear it.
 *
 * The opens and closes arrive on the connection's LSP4J reader thread, and [drain] runs on the thread of the accept
 * loop. A monitor guards the set for that reason. The loop drains after the reader has ended, but [drain] does not
 * depend on that order. The loop can stop waiting at its limit while a reader that hangs still runs.
 */
internal class ConnectionScope {

    private val open = LinkedHashSet<String>()

    fun opened(uri: String) {
        synchronized(open) { open += uri }
    }

    fun closed(uri: String) {
        synchronized(open) { open -= uri }
    }

    /**
     * Every URI still open on this connection, in the order of the opens. Removes them, so that a second call returns
     * none. A `didClose` that the client sent has removed its URI already.
     */
    fun drain(): List<String> = synchronized(open) { open.toList().also { open.clear() } }
}
