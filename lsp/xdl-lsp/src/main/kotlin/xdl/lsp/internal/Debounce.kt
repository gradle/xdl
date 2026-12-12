package xdl.lsp.internal

import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * A task that runs once after a quiet period of [delayMillis]. Each [schedule] cancels the pending run and starts the
 * wait again.
 *
 * A caller passes a [scheduler] to share one it owns, and a test to run the task with no thread or clock. A caller
 * that keeps the scheduler it passes sets [ownsScheduler] to false, and [shutdown] then leaves the scheduler running.
 */
internal class Debounce(
    private val delayMillis: Long,
    private val scheduler: ScheduledExecutorService = newDaemonScheduler(),
    private val ownsScheduler: Boolean = true,
    private val task: Runnable,
) {
    @Volatile
    private var pending: ScheduledFuture<*>? = null

    fun schedule() {
        synchronized(this) {
            pending?.cancel(false)
            // After the scheduler shuts down, which the writer thread can reach while the server stops, a call
            // schedules nothing.
            pending = try {
                scheduler.schedule(task, delayMillis, TimeUnit.MILLISECONDS)
            } catch (_: RejectedExecutionException) {
                null
            }
        }
    }

    fun cancel() {
        synchronized(this) {
            pending?.cancel(false)
            pending = null
        }
    }

    fun awaitIdle(timeoutMillis: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val p = pending
            if (p == null || p.isDone) return true
            Thread.sleep(5)
        }
        return false
    }

    fun shutdown() {
        cancel()
        if (ownsScheduler) {
            scheduler.shutdown()
            runCatching { scheduler.awaitTermination(2, TimeUnit.SECONDS) }
        }
    }
}

/** A single-thread scheduler whose thread, named [threadName], is a daemon. */
internal fun newDaemonScheduler(threadName: String = "xdl-lsp-debounce"): ScheduledExecutorService =
    Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, threadName).apply { isDaemon = true }
    }
