package xdl.lsp.support

import org.eclipse.lsp4j.launch.LSPLauncher
import org.eclipse.lsp4j.services.LanguageServer
import xdl.lsp.ServerEnvironment
import xdl.lsp.XdlLanguageServer
import xdl.lsp.extension.ServerExtension
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * An [XdlLanguageServer] connected to [client] by two pipes, for a test that drives the server over LSP. The server's
 * exit is recorded ([awaitExit], [exitCode]) and does not call `System.exit`, so that the JVM of the test goes on.
 */
class ServerFixture(
    /** The client the server talks to; a subclass may handle a server extension's notifications. */
    val client: InProcessClient = InProcessClient(),
    /** The server extensions the server carries; by default those on the classpath, as in production. */
    extensions: List<ServerExtension> = ServerExtension.discover(),
) : AutoCloseable {

    /** The server in process, for a test that reads its state. */
    val server: XdlLanguageServer

    /** The server as [client] reaches it, over the pipes. A test sends its requests and notifications through it. */
    val serverProxy: LanguageServer

    private val exitLatch = CountDownLatch(1)
    private val capturedExitCode = AtomicInteger(EXIT_NOT_CALLED)

    private val clientToServerOut: PipedOutputStream
    private val clientToServerIn: PipedInputStream
    private val serverToClientOut: PipedOutputStream
    private val serverToClientIn: PipedInputStream

    private val serverFuture: Future<Void>
    private val clientFuture: Future<Void>

    init {
        server = XdlLanguageServer(
            onExit = { code ->
                capturedExitCode.set(code)
                exitLatch.countDown()
            },
            environment = PIPED_STDIO,
            extensions = extensions,
        )

        clientToServerOut = PipedOutputStream()
        clientToServerIn = PipedInputStream(clientToServerOut, PIPE_SIZE)
        serverToClientOut = PipedOutputStream()
        serverToClientIn = PipedInputStream(serverToClientOut, PIPE_SIZE)

        val serverLauncher =
            LSPLauncher.createServerLauncher(server, clientToServerIn, serverToClientOut)
        val clientLauncher =
            LSPLauncher.createClientLauncher(client, serverToClientIn, clientToServerOut)

        server.connect(serverLauncher.remoteProxy)
        serverProxy = clientLauncher.remoteProxy
        serverFuture = serverLauncher.startListening()
        clientFuture = clientLauncher.startListening()
    }

    /**
     * The code with which the server exited, waiting at most [timeoutMillis] for the exit.
     *
     * @throws IllegalStateException when the server does not exit in time.
     */
    fun awaitExit(timeoutMillis: Long = 2_000): Int {
        check(exitLatch.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
            "exit handler not invoked within ${timeoutMillis}ms"
        }
        return capturedExitCode.get()
    }

    /** The code with which the server exited, or -1 when it has not exited. */
    fun exitCode(): Int = capturedExitCode.get()

    /** Whether the server became idle within [timeoutMillis] ([XdlLanguageServer.awaitIdle]). */
    fun awaitIdle(timeoutMillis: Long = 5_000): Boolean = server.awaitIdle(timeoutMillis)

    override fun close() {
        runCatching { server.shutdownExecutors() }
        runCatching { clientToServerOut.close() }
        runCatching { serverToClientOut.close() }
        runCatching { clientToServerIn.close() }
        runCatching { serverToClientIn.close() }
        runCatching { serverFuture.cancel(true) }
        runCatching { clientFuture.cancel(true) }
    }

    private companion object {
        const val PIPE_SIZE = 64 * 1024
        const val EXIT_NOT_CALLED = -1

        /**
         * The environment of the fixture: [ServerEnvironment.Stdio], whose `exit` stops the server, with pull
         * diagnostics advertised. A test sends `textDocument/diagnostic`, and a client sends only what the server
         * advertises.
         */
        val PIPED_STDIO: ServerEnvironment = object : ServerEnvironment by ServerEnvironment.Stdio {
            override val advertisesPullDiagnostics: Boolean get() = true
        }
    }
}
