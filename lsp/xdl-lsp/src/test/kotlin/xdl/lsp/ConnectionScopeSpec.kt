package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem

/**
 * The documents that a connection of the socket server leaves open, which
 * [XdlLanguageServer.Connection.closeOpenDocuments] closes when the connection ends ([ConnectionScope]).
 * `SocketServerConnectionScopeSpec` tests the same over a socket.
 */
class ConnectionScopeSpec : FunSpec({

    // URIs with no file behind them, since the tests read only which documents are open.
    val configA = "file:///xdl-connection-scope/a/app.xdl"
    val configB = "file:///xdl-connection-scope/b/app.xdl"
    val text = "webApp {\n}\n"

    fun withServer(body: (XdlLanguageServer) -> Unit) {
        val server = XdlLanguageServer(onExit = {})
        try {
            body(server)
        } finally {
            server.shutdownExecutors()
        }
    }

    fun XdlLanguageServer.Connection.didOpen(uri: String) {
        textDocumentService.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, "xdl", 1, text)))
    }

    fun XdlLanguageServer.Connection.didClose(uri: String) {
        textDocumentService.didClose(DidCloseTextDocumentParams(TextDocumentIdentifier(uri)))
    }

    test("a connection that ends without didClose has its documents closed for it") {
        withServer { server ->
            val connection = server.openConnection()
            connection.didOpen(configA)
            server.awaitIdle() shouldBe true
            server.openDocumentUris() shouldBe setOf(configA)

            // The client sends no `didClose`, `shutdown` or `exit`. The accept loop calls this function when the
            // connection ends.
            connection.closeOpenDocuments() shouldBe listOf(configA)
            server.awaitIdle() shouldBe true
            server.openDocumentUris().shouldBeEmpty()
        }
    }

    test("an explicit didClose leaves the teardown nothing to fire") {
        withServer { server ->
            val connection = server.openConnection()
            connection.didOpen(configA)
            connection.didClose(configA)
            server.awaitIdle() shouldBe true
            server.openDocumentUris().shouldBeEmpty()

            // The client's `didClose` leaves the teardown nothing to close, also when it runs twice.
            connection.closeOpenDocuments().shouldBeEmpty()
            connection.closeOpenDocuments().shouldBeEmpty()
            server.awaitIdle() shouldBe true
            server.openDocumentUris().shouldBeEmpty()

            // A `didClose` of a URI that is not open closes nothing and fails nothing.
            connection.didClose(configA)
            connection.didClose("file:///xdl-connection-scope/never-opened.xdl")
            server.awaitIdle() shouldBe true
            server.openDocumentUris().shouldBeEmpty()
        }
    }

    test("one connection ending does not close another connection's documents") {
        withServer { server ->
            val first = server.openConnection()
            val second = server.openConnection()
            first.didOpen(configA)
            second.didOpen(configB)
            server.awaitIdle() shouldBe true
            server.openDocumentUris() shouldBe setOf(configA, configB)

            first.closeOpenDocuments() shouldBe listOf(configA)
            server.awaitIdle() shouldBe true
            server.openDocumentUris() shouldBe setOf(configB)

            second.closeOpenDocuments() shouldBe listOf(configB)
            server.awaitIdle() shouldBe true
            server.openDocumentUris().shouldBeEmpty()
        }
    }
})
