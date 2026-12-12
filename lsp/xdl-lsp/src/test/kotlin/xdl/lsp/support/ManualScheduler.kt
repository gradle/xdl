package xdl.lsp.support

import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Delayed
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * A [ScheduledExecutorService] with no thread, for [xdl.lsp.internal.Debounce] and the delayed work of
 * [xdl.lsp.Coordinator]. `schedule(Runnable, …)` records the task, and the test runs the live tasks, those neither
 * cancelled nor run, with [runDue]. With [pendingCount], a test counts the live tasks, which shows how the schedules
 * of [xdl.lsp.internal.Debounce] coalesce.
 *
 * Every other method that would run a task throws, so that a test fails when the code under test starts to call it.
 */
class ManualScheduler : AbstractExecutorService(), ScheduledExecutorService {

    // A coordinator schedules from its writer thread while the test runs the tasks from its own.
    private val tasks = CopyOnWriteArrayList<ManualFuture>()

    fun pendingCount(): Int = tasks.count { !it.cancelled && !it.ran }

    fun scheduledDelays(): List<Long> = tasks.map { it.delayMillis }

    fun runDue() {
        for (t in tasks.toList()) {
            if (!t.cancelled && !t.ran) {
                t.ran = true
                t.command.run()
            }
        }
    }

    override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
        ManualFuture(command, unit.toMillis(delay)).also { tasks.add(it) }

    // region Methods that the debouncer and the coordinator do not call
    override fun <V : Any?> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> =
        throw UnsupportedOperationException()

    override fun scheduleAtFixedRate(command: Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*> =
        throw UnsupportedOperationException()

    override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
        throw UnsupportedOperationException()

    override fun execute(command: Runnable): Unit = throw UnsupportedOperationException()
    override fun shutdown() {}
    override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
    // endregion
}

/** The future that [ManualScheduler] returns for a task. Only `cancel`, `isCancelled` and `isDone` read its state. */
class ManualFuture(val command: Runnable, val delayMillis: Long) : ScheduledFuture<Any?> {
    @Volatile var cancelled = false
    @Volatile var ran = false

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
        if (ran || cancelled) return false
        cancelled = true
        return true
    }

    override fun isCancelled(): Boolean = cancelled
    override fun isDone(): Boolean = ran || cancelled
    override fun get(): Any? = null
    override fun get(timeout: Long, unit: TimeUnit): Any? = null
    override fun getDelay(unit: TimeUnit): Long = 0L
    override fun compareTo(other: Delayed): Int = 0
}
