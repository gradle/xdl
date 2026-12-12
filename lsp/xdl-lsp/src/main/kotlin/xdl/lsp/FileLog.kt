package xdl.lsp

import java.io.Writer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The log file of the server, for a user who asks for one ([resolvePath]). [LogPublisher] writes each line of
 * `window/logMessage` to it, and [WindowClient] each `window/showMessage`.
 *
 * How visible the log of LSP is depends on the client, and with no client connected nothing shows it. With the file,
 * a user follows the log with `tail -f`, for example to see whether the server loaded the manifest of a new sync.
 *
 * Each message is one line, `<yyyy-MM-dd'T'HH:mm:ss.SSS> <LEVEL> <message>`, in local time. The continuation lines of
 * a message are indented by [CONTINUATION], so that only the timestamps are in their column. The summary of a
 * manifest load is such a message, with one line per universe.
 *
 * The file is opened for append, so that a restart continues it, and each line is flushed, for `tail -f`. Each
 * write is synchronized, since the coordinator's writer and the request threads both write.
 *
 * [open] returns null after one line on standard error, and a later write that fails is dropped, since a broken log
 * file must not stop the server.
 */
class FileLog private constructor(private val writer: Writer, private val path: Path) {

    fun info(message: String) = append("INFO", message)

    fun warn(message: String) = append("WARN", message)

    private fun append(level: String, message: String) {
        val line = "${LocalDateTime.now().format(TIMESTAMP)} $level ${message.replace("\n", "\n$CONTINUATION")}"
        synchronized(this) {
            runCatching {
                writer.write(line)
                writer.write("\n")
                writer.flush()
            }
        }
    }

    /** Closes the file. A failed close is dropped, as a failed write is. */
    fun close() {
        synchronized(this) { runCatching { writer.close() } }
    }

    override fun toString(): String = "FileLog($path)"

    companion object {
        /** The environment variable that names the file when [FLAG] is absent. */
        const val ENV_VAR = "XDL_LSP_LOG_FILE"

        /** The option of the command line whose next argument is the path of the file. */
        const val FLAG = "--log-file"

        private val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS")

        /** The indent of a continuation line, wider than the two spaces that the messages indent with. */
        private const val CONTINUATION = "    "

        /**
         * The log file at [path], or null after one line on standard error when it cannot be opened. Creates its
         * parent directories, and writes a first line with the process id, so that a `tail -f` started before the
         * server shows the start at once.
         */
        fun open(path: Path): FileLog? {
            val writer = runCatching {
                path.toAbsolutePath().parent?.let { Files.createDirectories(it) }
                Files.newBufferedWriter(
                    path,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND,
                )
            }.getOrElse { failure ->
                val reason = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
                System.err.println("xdl-lsp: cannot open log file $path: $reason")
                return null
            }
            return FileLog(writer, path).also {
                it.info("xdl-lsp: file logging started (pid ${ProcessHandle.current().pid()})")
            }
        }

        /**
         * The path of the log file: the argument after [FLAG] in [args], else the value of [ENV_VAR], else null. A
         * blank value gives null. [env] reads an environment variable, the process's by default.
         *
         * Deliberate: a [FLAG] with no path after it gives null, and not the path of [ENV_VAR]. The flag states what
         * the user wants for this run, and the path of the variable would hide the mistake.
         */
        fun resolvePath(args: Array<String>, env: (String) -> String? = System::getenv): Path? {
            val flagIndex = args.indexOf(FLAG)
            if (flagIndex >= 0) return args.getOrNull(flagIndex + 1)?.toPathOrNull()
            return env(ENV_VAR)?.toPathOrNull()
        }

        private fun String.toPathOrNull(): Path? =
            takeIf { it.isNotBlank() }?.let { runCatching { Path.of(it) }.getOrNull() }
    }
}
