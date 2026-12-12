package xdl.lsp.client

import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel

/**
 * `InputStream` and `OutputStream` adapters over a blocking [SocketChannel].
 *
 * Deliberate: the adapters do not use `java.nio.channels.Channels.newInputStream` and `newOutputStream`
 * for a full-duplex LSP connection. On a blocking channel, the streams these two functions return guard
 * the read and the write with one monitor. A reader parked in `read()`, the normal state between two
 * messages, then blocks every `write()`. The client could not send `initialize` while its reader holds
 * the lock. A `SocketChannel` allows one read and one write at a time, with a lock each.
 *
 * The adapters are unbuffered. Their users wrap the input in a `BufferedInputStream`, since LSP4J reads a
 * header one byte at a time.
 *
 * Deliberate: the file exists twice, as `xdl.lsp.ChannelStreams` in `:xdl-lsp` and as
 * `xdl.lsp.client.ChannelStreams` in `:xdl-lsp-client`. The client depends on no module of this
 * repository; see `lsp/xdl-lsp-client/build.gradle.kts`. A test checks that the two copies are
 * byte-identical apart from the `package` line. To change the file, edit one copy, copy it over the
 * other and change that line.
 */
internal object ChannelStreams {
    fun input(channel: SocketChannel): InputStream = object : InputStream() {
        private val one = ByteArray(1)
        override fun read(): Int = if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xff
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            return channel.read(ByteBuffer.wrap(b, off, len))
        }
    }

    fun output(channel: SocketChannel): OutputStream = object : OutputStream() {
        private val one = ByteArray(1)
        override fun write(b: Int) { one[0] = b.toByte(); write(one, 0, 1) }
        override fun write(b: ByteArray, off: Int, len: Int) {
            val buf = ByteBuffer.wrap(b, off, len)
            while (buf.hasRemaining()) channel.write(buf)
        }
    }
}
