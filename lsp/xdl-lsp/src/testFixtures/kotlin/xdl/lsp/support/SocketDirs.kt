package xdl.lsp.support

import java.io.File
import java.util.UUID

/**
 * A new directory for a socket, with a short name under `/tmp`, for a test that binds a socket. The path of a Unix
 * domain socket has at most 104 bytes on macOS. Under the default temporary directory, `/var/folders/…`, the hashed
 * name of a socket would not fit.
 *
 * The caller deletes the directory, so that no directory of a run, some with a live socket file, stays behind.
 */
fun shortSocketDir(): File =
    File("/tmp/xl-${UUID.randomUUID().toString().take(8)}").also { it.mkdirs() }
