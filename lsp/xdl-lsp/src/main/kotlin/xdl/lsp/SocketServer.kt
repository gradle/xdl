package xdl.lsp

import org.eclipse.lsp4j.launch.LSPLauncher
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.BindException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ClosedChannelException
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The socket server: one shared [XdlLanguageServer] behind a Unix domain socket, which serves its clients one
 * connection at a time.
 *
 * Deliberate: one process serves every client, and not a process per validation, so that its registries and its
 * `UniverseCache` stay built from one connection to the next.
 *
 * A client of the socket sends no `processId`, and no `shutdown` or `exit`. It closes its documents and
 * disconnects. [ServerEnvironment.Socket] holds every behavior in which this deployment differs, so that a
 * disconnect cannot stop the server.
 *
 * The server closes the documents of a connection when the connection ends, however it ends ([acceptLoop],
 * [XdlLanguageServer.Connection]). A client that dies during its exchange then leaves no text that the later
 * connections read in place of the file on disk.
 *
 * Deliberate: the connections are served one at a time, since the shared server has one proxy of its client. Two
 * connections at once would write over each other's output. The time limits below keep one connection from holding
 * up the others.
 */
object SocketServer {
    /**
     * The longest time a connection is served, against a client that hangs. A validation exchange takes seconds
     * (measurement not recorded).
     */
    private const val CONNECTION_TIMEOUT_MINUTES = 10L

    /**
     * The time within which a connection sends its first byte, or the server closes it. Without it, a client that
     * connects and sends nothing would hold the server for [CONNECTION_TIMEOUT_MINUTES], and every other client
     * would wait. A client sends `initialize` as soon as it connects.
     */
    private const val HANDSHAKE_TIMEOUT_SECONDS = 30L

    /** The pause after a failed accept, so that an error that lasts, such as `EMFILE`, does not make the loop spin. */
    private const val ACCEPT_ERROR_BACKOFF_MS = 100L

    /**
     * How [run] ended.
     *
     * Deliberate: [run] returns it and does not exit. `main` then sets the exit code, and a test can run the bind in
     * process without exiting its JVM.
     */
    sealed interface Outcome {
        /** The server owned the socket, and its accept loop ended at the close of the socket ([acceptLoop]). */
        data object Stopped : Outcome

        /** A live server owns the path. The run bound nothing and deleted nothing. */
        data object AlreadyRunning : Outcome

        /** The run could not bind the socket, for the reason [message], which `main` prints for the user. */
        data class Failed(val message: String) : Outcome
    }

    /**
     * How the socket server at [socketPath] ended. Binds the socket, and serves its connections until the socket
     * closes. [handshakeTimeoutSeconds] is the handshake limit, [HANDSHAKE_TIMEOUT_SECONDS] by default, and [fileLog]
     * the log file of the whole server.
     *
     * Deliberate: the lines of the log carry no prefix of their connection. The order of the lines shows which
     * connection wrote them, since the connections are served one at a time.
     */
    fun run(
        socketPath: String,
        handshakeTimeoutSeconds: Long = HANDSHAKE_TIMEOUT_SECONDS,
        fileLog: FileLog? = null,
    ): Outcome {
        val path = Path.of(socketPath)
        path.parent?.let { Files.createDirectories(it) }
        val address = UnixDomainSocketAddress.of(path)

        // Two starts of the server can race for the path; see `bindOwning`.
        val serverChannel = when (val bound = bindOwning(address, path)) {
            is Bind.Owned -> bound.channel
            is Bind.Taken -> return Outcome.AlreadyRunning
            is Bind.Failed -> return Outcome.Failed(bound.message)
        }

        val server = XdlLanguageServer(environment = ServerEnvironment.Socket, fileLog = fileLog)

        // One timer thread for the server, since one connection at a time runs its handshake limit.
        val watchdog = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "xdl-lsp-socket-watchdog").apply { isDaemon = true }
        }

        // A start that lost the race deletes no socket, since only the server that bound the path registers the
        // hook. When a person deletes the socket file while the server runs, and another server binds the path,
        // this hook deletes the other server's file. No race between two starts can cause that.
        Runtime.getRuntime().addShutdownHook(
            Thread {
                runCatching { serverChannel.close() }
                runCatching { watchdog.shutdownNow() }
                runCatching { server.shutdownExecutors() }
                runCatching { Files.deleteIfExists(path) }
            }
        )

        try {
            acceptLoop(serverChannel, server, watchdog, handshakeTimeoutSeconds)
        } finally {
            runCatching { watchdog.shutdownNow() }
            runCatching { Files.deleteIfExists(path) }
        }
        return Outcome.Stopped
    }

    /** Accepts and serves the connections on [serverChannel], one at a time, until the channel is closed. */
    private fun acceptLoop(
        serverChannel: ServerSocketChannel,
        server: XdlLanguageServer,
        watchdog: ScheduledExecutorService,
        handshakeTimeoutSeconds: Long,
    ) {
        while (serverChannel.isOpen) {
            val channel = try {
                serverChannel.accept()
            } catch (_: ClosedChannelException) {
                // The loop ends when the server channel is closed, by the shutdown hook at a `SIGTERM` or by an
                // interrupt (`ClosedByInterruptException` is a `ClosedChannelException`).
                break
            } catch (e: Exception) {
                // Deliberate: a failed accept, such as `EMFILE`, does not stop the server, since every later
                // client would then start a cold one.
                System.err.println("xdl-lsp: accept failed (${e.javaClass.simpleName}: ${e.message}); retrying")
                runCatching { Thread.sleep(ACCEPT_ERROR_BACKOFF_MS) }
                continue
            }
            // The launcher serves the connection's scope over the server, and not the server, so that the
            // documents of the connection are closed when it ends (see `XdlLanguageServer.Connection`).
            val connection = server.openConnection()
            try {
                val handshakeSeen = AtomicBoolean(false)
                // The input is buffered (see `ChannelStreams`), so that a header costs one read of the channel and
                // not about 25. `FirstReadFlag` wraps the buffer, and sets its flag at the first byte that the
                // buffer delivers.
                val input = FirstReadFlag(BufferedInputStream(ChannelStreams.input(channel)), handshakeSeen)
                val output = ChannelStreams.output(channel)
                val launcher = LSPLauncher.createServerLauncher(connection, input, output)
                server.connect(launcher.remoteProxy)
                // When no byte has arrived within the handshake limit, the timer closes the channel. The reader
                // then ends, `startListening` returns, and the loop accepts the next client. A connection that sent
                // its first byte runs under `CONNECTION_TIMEOUT_MINUTES` only.
                val guard = watchdog.schedule(
                    { if (!handshakeSeen.get()) runCatching { channel.close() } },
                    handshakeTimeoutSeconds, TimeUnit.SECONDS,
                )
                try {
                    // Waits until the client closes the socket or a limit runs out. The clients that connect
                    // meanwhile wait in the backlog of the socket.
                    launcher.startListening().get(CONNECTION_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                } finally {
                    guard.cancel(false)
                }
            } catch (_: Exception) {
                // A connection that fails or runs out of time, such as with a `TimeoutException`, does not
                // stop the server.
            } finally {
                // The channel is closed before the documents. The close ends the reader, so that no `didOpen`
                // arrives after the drain. `get` can return at its limit while a reader that hangs still runs.
                runCatching { channel.close() }
                // The server closes the documents that the connection left open, however it ended (see
                // `ConnectionScope`).
                //
                // Deliberate: the closes are queued on the writer, and the loop does not wait for them. A schema's
                // close can read the disk and rebuild its context, which would delay the next client. The closes run
                // before anything the next connection sends, since the loop queues them before the next accept.
                val stranded = runCatching { connection.closeOpenDocuments() }.getOrDefault(emptyList())
                if (stranded.isNotEmpty()) {
                    // On standard error, since the client that `window/logMessage` would reach is gone.
                    System.err.println(
                        "xdl-lsp: connection ended with ${stranded.size} document(s) still open; " +
                            "closed them (${stranded.joinToString()})"
                    )
                }
            }
        }
    }

    /** The outcome of [bindOwning]: the bound channel, a path that a live server owns, or a failure. */
    private sealed interface Bind {
        class Owned(val channel: ServerSocketChannel) : Bind
        data object Taken : Bind
        data class Failed(val message: String) : Bind
    }

    /**
     * The channel bound at [address], or why there is none. Binds without deleting [path] first, so that a server
     * started at the same time cannot delete a live server's socket.
     *
     * Only a [BindException], an address in use, leads to a probe of the path. A connect that succeeds shows a live
     * owner, and gives [Bind.Taken] with nothing touched. A connect that fails shows a file that a crashed run left,
     * which this function deletes before one more bind.
     *
     * Any other failure gives [Bind.Failed] with its cause, and deletes nothing. Examples are a path too long for a
     * Unix domain socket, a permission and a missing directory. Such a failure does not say that the path is in use,
     * and its cause would be lost behind an "address in use".
     */
    private fun bindOwning(address: UnixDomainSocketAddress, path: Path): Bind {
        val first = openAndBind(address)
        first.getOrNull()?.let { return Bind.Owned(it) }
        val cause = first.exceptionOrNull()
        if (cause !is BindException) return Bind.Failed("cannot bind socket $path: ${describe(cause)}")

        if (probeConnect(address)) return Bind.Taken

        // A crashed run left the file, since nothing answers at the path.
        runCatching { Files.deleteIfExists(path) }
            .onFailure { return Bind.Failed("cannot remove stale socket $path: ${describe(it)}") }

        val retry = openAndBind(address)
        retry.getOrNull()?.let { return Bind.Owned(it) }
        return Bind.Failed(
            "cannot bind socket $path after removing a stale socket: ${describe(retry.exceptionOrNull())}"
        )
    }

    /**
     * A new channel bound to [address], or the failure of the bind, whose exception [bindOwning] reads. Each attempt
     * opens a channel of its own.
     */
    private fun openAndBind(address: UnixDomainSocketAddress): Result<ServerSocketChannel> {
        val channel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        return runCatching {
            channel.bind(address)
            channel
        }.onFailure { runCatching { channel.close() } }
    }

    private fun describe(t: Throwable?): String =
        t?.message?.takeIf { it.isNotBlank() } ?: t?.javaClass?.simpleName ?: "unknown error"

    /** Whether a server listens on [address], that is, whether the socket file has a live owner. */
    private fun probeConnect(address: UnixDomainSocketAddress): Boolean = runCatching {
        SocketChannel.open(StandardProtocolFamily.UNIX).use { it.connect(address) }
    }.getOrDefault(false)

    /**
     * The input of a connection, which sets [seen] when it delivers its first byte. The timer of the handshake limit
     * closes a connection whose flag is still clear.
     */
    private class FirstReadFlag(
        private val delegate: InputStream,
        private val seen: AtomicBoolean,
    ) : InputStream() {
        override fun read(): Int = delegate.read().also { if (it >= 0) seen.set(true) }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            delegate.read(b, off, len).also { if (it > 0) seen.set(true) }
    }
}
