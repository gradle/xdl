package xdl.lsp.internal

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.lsp.support.ManualScheduler
import java.util.concurrent.atomic.AtomicInteger

/**
 * The coalescing of the schedules of [Debounce], with a [ManualScheduler] in place of a timer. `LanguageServerSpec`
 * asserts only that the same rebuild path converges, since a count of rebuilds through the asynchronous connection
 * would depend on timing.
 *
 * [ManualScheduler] ignores the delay, and each test runs the due tasks itself. The tests then assert the cancel and
 * the new schedule of [Debounce], not the clock.
 */
class DebounceSpec : FunSpec({

    fun debounce(scheduler: ManualScheduler, runs: AtomicInteger): Debounce =
        Debounce(100L, scheduler, ownsScheduler = false) { runs.incrementAndGet() }

    test("rapid schedules within one window coalesce to a single task run") {
        val scheduler = ManualScheduler()
        val runs = AtomicInteger(0)
        val debounce = debounce(scheduler, runs)

        repeat(5) { debounce.schedule() }

        // A debounce that did not cancel the earlier schedules would leave five live tasks, and `runDue` would
        // run the task five times.
        scheduler.pendingCount() shouldBe 1

        scheduler.runDue()
        runs.get() shouldBe 1
    }

    test("cancel disarms a pending schedule so the task never runs") {
        val scheduler = ManualScheduler()
        val runs = AtomicInteger(0)
        val debounce = debounce(scheduler, runs)

        debounce.schedule()
        debounce.cancel()

        scheduler.pendingCount() shouldBe 0
        scheduler.runDue()
        runs.get() shouldBe 0
        // No schedule is pending after the cancel, and `awaitIdle` returns true without a wait.
        debounce.awaitIdle(1_000) shouldBe true
    }

    test("a fresh schedule after a fire re-arms the task") {
        val scheduler = ManualScheduler()
        val runs = AtomicInteger(0)
        val debounce = debounce(scheduler, runs)

        debounce.schedule()
        scheduler.runDue()
        runs.get() shouldBe 1

        debounce.schedule()
        scheduler.runDue()
        runs.get() shouldBe 2
    }

    test("schedule after shutdown is a no-op, not a thrown RejectedExecutionException") {
        // The writer thread can call `schedule` while `Coordinator.shutdown` shuts the debounce down. The debounce
        // here owns its scheduler, since a `ManualScheduler` never throws the `RejectedExecutionException` of a
        // terminated `ScheduledExecutorService`.
        val runs = AtomicInteger(0)
        val debounce = Debounce(10L) { runs.incrementAndGet() }
        debounce.shutdown()

        debounce.schedule() // after its scheduler has terminated

        Thread.sleep(50)
        runs.get() shouldBe 0
    }
})
