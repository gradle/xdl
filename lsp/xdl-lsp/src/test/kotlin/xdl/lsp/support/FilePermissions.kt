package xdl.lsp.support

import java.nio.file.Files

/**
 * Whether a directory can be made unreadable on this machine. It cannot as root, which reads it all the same, nor on
 * a file system that ignores the permission. A spec that makes a directory unreadable runs only where this holds.
 */
internal fun canDenyReading(): Boolean = runCatching {
    val probe = Files.createTempDirectory("unreadable-probe").toFile()
    try {
        probe.setReadable(false, false) && !probe.canRead()
    } finally {
        probe.setReadable(true, false)
        probe.delete()
    }
}.getOrDefault(false)
