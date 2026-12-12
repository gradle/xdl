package org.xdl.ide.visual

import com.intellij.openapi.diagnostic.Logger
import java.util.concurrent.atomic.AtomicInteger

/**
 * The timing trace of the update pipeline of the Visual editor, which logs where the time of an edit goes
 * (`docs/specs/visual-editor-ux.md` §12). The trace is off unless the debug log category `#xdl.visual.timing` is on.
 * A user turns the category on in Help | Diagnostic Tools | Debug Log Settings. `runIde` with `-PxdlTiming` turns it
 * on in the sandbox IDE.
 *
 * When the trace is on, each step of an edit logs one line to `idea.log`, `timing#<edit> <event> +<ms since the
 * edit>`. The plugin then also starts the server with a trace of its own (`XdlServerConnectionProvider`).
 */
internal object VisualTiming {
    private val log = Logger.getInstance("#xdl.visual.timing")

    val enabled: Boolean get() = log.isDebugEnabled

    private var serial = 0
    private var startedAt = 0L
    private val treeCompositions = AtomicInteger()
    private val rowCompositions = AtomicInteger()

    /** The serial number of a new edit [what]. Starts the trace of the edit, and times each later event from here. */
    fun start(what: String): Int {
        if (!enabled) return 0
        serial++
        startedAt = System.nanoTime()
        treeCompositions.set(0)
        rowCompositions.set(0)
        log.debug("timing#$serial $what +0")
        return serial
    }

    fun mark(event: String) {
        if (!enabled) return
        log.debug("timing#$serial $event +${(System.nanoTime() - startedAt) / 1_000_000}")
    }

    /**
     * Logs [event] with the compositions of the tree and of its rows since the edit began, or since the last such log.
     * Resets the two counts.
     */
    fun markCompositions(event: String) {
        if (!enabled) return
        mark("$event tree=${treeCompositions.getAndSet(0)} rows=${rowCompositions.getAndSet(0)}")
    }

    fun treeComposed() { if (enabled) treeCompositions.incrementAndGet() }
    fun rowComposed() { if (enabled) rowCompositions.incrementAndGet() }
}
