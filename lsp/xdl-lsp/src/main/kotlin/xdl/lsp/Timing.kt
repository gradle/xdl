package xdl.lsp

import java.io.File

/**
 * The server's part of the timing trace of `docs/specs/visual-editor-ux.md` §12. The trace is off unless the JVM is
 * started with `-Dxdl.timing.file=<path>`. Each measured step then appends one line to that file,
 * `<ms since start> <name> <fields>`.
 */
object Timing {
    private val file: File? = System.getProperty("xdl.timing.file")?.let(::File)
    private val started = System.nanoTime()

    val enabled: Boolean get() = file != null

    fun log(name: String, vararg fields: Pair<String, Any?>) {
        val f = file ?: return
        val at = (System.nanoTime() - started) / 1_000_000
        synchronized(this) { f.appendText("$at $name ${fields.joinToString(" ") { "${it.first}=${it.second}" }}\n") }
    }

    /** The result of [block]. Logs its duration as [name] with [fields] when the trace is on. */
    inline fun <T> timed(name: String, vararg fields: Pair<String, Any?>, block: () -> T): T {
        if (!enabled) return block()
        val t0 = System.nanoTime()
        try {
            return block()
        } finally {
            log(name, *fields, "ms" to (System.nanoTime() - t0) / 1_000_000)
        }
    }
}
