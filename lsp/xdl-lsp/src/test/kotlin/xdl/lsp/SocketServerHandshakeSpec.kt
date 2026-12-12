package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.lsp.support.shortSocketDir
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Two cases of the start and the connections of [SocketServer]:
 *
 * - a client that connects and sends nothing, which the server closes when the handshake timeout ends
 *   (`HANDSHAKE_TIMEOUT_SECONDS` in `SocketServer.kt`);
 * - a second server started on the socket path of a live one, which returns [SocketServer.Outcome.AlreadyRunning]
 *   and leaves the live server and its socket file as they are.
 */
class SocketServerHandshakeSpec : FunSpec({

    val dirs = mutableListOf<File>()

    fun socketDir(): File = shortSocketDir().also { dirs += it }

    afterSpec {
        // The spec deletes the directories that `shortSocketDir` made, and ignores a failed delete.
        dirs.forEach { dir -> dir.walkBottomUp().forEach { runCatching { it.delete() } } }
    }

    test("a silent client is closed once the handshake window lapses") {
        val socket = File(socketDir(), "x.sock").toPath()

        val serverThread = thread(isDaemon = true, name = "test-socket-server") {
            runCatching { SocketServer.run(socket.toString(), handshakeTimeoutSeconds = 1) }
        }
        try {
            val deadline = System.currentTimeMillis() + 10_000
            while (!Files.exists(socket) && System.currentTimeMillis() < deadline) Thread.sleep(50)
            Files.exists(socket) shouldBe true

            val ch = SocketChannel.open(StandardProtocolFamily.UNIX)
            ch.connect(UnixDomainSocketAddress.of(socket))
            // The client sends nothing. The server's close of the connection reads here as the end of the stream,
            // -1. The wait of 10 s leaves room for a slow machine, and is far below the connection cap of 10 minutes.
            val eof = CompletableFuture.supplyAsync { ch.read(ByteBuffer.allocate(16)) }
            eof.get(10, TimeUnit.SECONDS) shouldBe -1
            ch.close()
        } finally {
            // The interrupt closes the server channel, so that the thread leaves its accept loop and does not stay
            // blocked for the rest of the suite.
            serverThread.interrupt()
        }
    }

    test("a second server on an owned path exits AlreadyRunning without touching the live socket") {
        // Two starts on one path, as when two clients each start a server. The bind of the second fails, and its
        // probe connects to the first (see `bindOwning` in `SocketServer.kt`).
        val socket = File(socketDir(), "x.sock").toPath()
        val address = UnixDomainSocketAddress.of(socket)

        val serverThread = thread(isDaemon = true, name = "test-socket-server-first") {
            runCatching { SocketServer.run(socket.toString(), handshakeTimeoutSeconds = 1) }
        }
        try {
            val deadline = System.currentTimeMillis() + 10_000
            while (!Files.exists(socket) && System.currentTimeMillis() < deadline) Thread.sleep(50)
            Files.exists(socket) shouldBe true

            val second = CompletableFuture.supplyAsync {
                SocketServer.run(socket.toString(), handshakeTimeoutSeconds = 1)
            }
            second.get(20, TimeUnit.SECONDS) shouldBe SocketServer.Outcome.AlreadyRunning

            // The first server keeps its socket file, and still accepts a connection.
            Files.exists(socket) shouldBe true
            val stillServing = runCatching {
                SocketChannel.open(StandardProtocolFamily.UNIX).use { it.connect(address) }
            }.getOrDefault(false)
            stillServing shouldBe true
        } finally {
            serverThread.interrupt()
        }
    }
})
