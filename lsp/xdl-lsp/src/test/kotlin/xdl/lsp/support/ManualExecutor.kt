package xdl.lsp.support

import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.Executor

/**
 * An [Executor] with no thread, in place of the coordinator's pool of evaluations. A spec holds the evaluations of
 * `.xdl` documents in flight with it, and runs them in an order it chooses. [execute] only queues a task, which runs
 * when the test calls [runNext], for the oldest task, or [runLast], for the newest.
 *
 * The order in which the coordinator dispatches the evaluations follows the order of the test's calls. With this
 * executor, the test also chooses the order in which they run, and so the order of their commits and publishes.
 */
class ManualExecutor : Executor {
    private val queue = ConcurrentLinkedDeque<Runnable>()

    override fun execute(command: Runnable) {
        queue.addLast(command)
    }

    fun runNext(): Boolean = queue.pollFirst()?.also { it.run() } != null

    fun runLast(): Boolean = queue.pollLast()?.also { it.run() } != null

    fun runAll() {
        while (runNext()) {
            // `runNext` runs a task in the condition.
        }
    }

    val pending: Int get() = queue.size
}
