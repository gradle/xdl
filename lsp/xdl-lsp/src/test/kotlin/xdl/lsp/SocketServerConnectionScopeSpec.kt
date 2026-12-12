package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentDiagnosticParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceFolder
import org.eclipse.lsp4j.launch.LSPLauncher
import org.eclipse.lsp4j.services.LanguageServer
import xdl.lsp.support.InProcessClient
import xdl.lsp.support.WebAppFixture
import xdl.lsp.support.shortSocketDir
import java.io.BufferedInputStream
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The documents of a socket connection end with it ([XdlLanguageServer.Connection]). After a client dies between
 * `didOpen` and `didClose`, the next connection validates a configuration against the schema on disk, and not
 * against the buffer of the dead client. That buffer declares no `WebApp` root, so that the configuration does not
 * validate while the buffer is open.
 *
 * The test is deterministic since [SocketServer] accepts one connection at a time. The end of the dead connection
 * queues the close of its documents on the writer before the server accepts the next connection.
 */
class SocketServerConnectionScopeSpec : FunSpec({

    val scratch = mutableListOf<File>()

    afterSpec {
        scratch.forEach { dir -> dir.walkBottomUp().forEach { runCatching { it.delete() } } }
    }

    fun workspace(): File =
        WebAppFixture.writeWorkspace(
            File.createTempFile("xdl-cs-", "").let { it.delete(); it.mkdirs(); it }.also { scratch += it }
        )

    /** Starts a [SocketServer] on a socket of its own, runs [body], then stops the server's accept loop. */
    fun withServer(body: (Path) -> Unit) {
        val socketDir = shortSocketDir().also { scratch += it }
        val socket = File(socketDir, "x.sock").toPath()
        val serverThread = thread(isDaemon = true, name = "test-socket-server-scope") {
            runCatching { SocketServer.run(socket.toString()) }
        }
        try {
            val deadline = System.currentTimeMillis() + 30_000
            while (!Files.exists(socket) && System.currentTimeMillis() < deadline) Thread.sleep(50)
            Files.exists(socket) shouldBe true
            body(socket)
        } finally {
            // The interrupt closes the server channel, so that the thread leaves its accept loop and does not stay
            // blocked for the rest of the suite.
            serverThread.interrupt()
        }
    }

    test("a client that dies without didClose leaves no buffer shadowing disk") {
        val ws = workspace()
        val schema = File(ws, "schema.xdls")
        val config = File(ws, "good.xdl")

        withServer { socket ->
            val dying = SocketConnection(socket, ws)
            // A schema buffer that declares no `WebApp` root.
            dying.didOpen(schema, WebAppFixture.brokenSchema)
            dying.didOpen(config, WebAppFixture.goodConfig)
            dying.diagnostics(config).shouldNotBeEmpty()

            // The client dies with no `didClose` and no `exit`.
            dying.kill()

            val next = SocketConnection(socket, ws)
            try {
                next.didOpen(config, WebAppFixture.goodConfig)
                // The schema on disk declares the root.
                next.diagnostics(config) shouldBe emptyList<Diagnostic>()
            } finally {
                next.kill()
            }
        }
    }
})

/**
 * An LSP client connection to the socket server, over the adapters of [ChannelStreams]. Unlike a client that ends
 * its session, it can close the channel in the middle of the session ([kill]), as a killed client process does.
 */
private class SocketConnection(socket: Path, workspace: File) {

    private val channel = SocketChannel.open(StandardProtocolFamily.UNIX).apply {
        connect(UnixDomainSocketAddress.of(socket))
    }

    private val launcher = LSPLauncher.createClientLauncher(
        InProcessClient(),
        BufferedInputStream(ChannelStreams.input(channel)),
        ChannelStreams.output(channel),
    )

    private val listening = launcher.startListening()

    private val server: LanguageServer = launcher.remoteProxy

    init {
        server.initialize(
            InitializeParams().apply {
                workspaceFolders = listOf(WorkspaceFolder(uriOf(workspace), "ws"))
            }
        ).get(60, TimeUnit.SECONDS)
        server.initialized(InitializedParams())
    }

    fun didOpen(file: File, text: String) {
        val languageId = if (file.name.endsWith(".xdls")) "xdls" else "xdl"
        server.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uriOf(file), languageId, 1, text))
        )
    }

    /**
     * The pull diagnostics of [file]. The server answers them after it has applied every notification sent before,
     * so the call also waits for those.
     */
    fun diagnostics(file: File): List<Diagnostic> =
        server.textDocumentService
            .diagnostic(DocumentDiagnosticParams(TextDocumentIdentifier(uriOf(file))))
            .get(60, TimeUnit.SECONDS)
            .relatedFullDocumentDiagnosticReport.items

    /** Closes the connection with no `shutdown` or `exit`, as a client process that is killed does. */
    fun kill() {
        runCatching { channel.close() }
        runCatching { listening.cancel(true) }
    }
}

/**
 * The URI of [file] as the scan of a workspace folder spells it (`Path.toUri`), so that a difference of spelling
 * between the client and the scan plays no part in the test.
 */
private fun uriOf(file: File): String = file.toPath().toUri().toString()
