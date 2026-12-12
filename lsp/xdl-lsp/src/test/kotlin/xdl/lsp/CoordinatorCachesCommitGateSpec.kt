package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The commit gate of [CoordinatorCaches.commitIfCurrent] against a close or a reopen of the document. Two races are
 * checked, a close between the fetch and the lock, and a straggler from before a close against the state that a
 * reopen creates. The gate's rule is in the doc comment of [CoordinatorCaches.commitIfCurrent] and in that of
 * `PerUriEvalState` in `CoordinatorCaches.kt`.
 *
 * The tests place the close or the reopen in the window of each race through the hooks
 * [CoordinatorCaches.commitFetchHook] and [CoordinatorCaches.mintCreateHook].
 */
class CoordinatorCachesCommitGateSpec : FunSpec({

    /**
     * The caches of one test. Each test has an instance of its own, so a hook never reaches another test. Each test
     * still clears its hook in a `finally` block, so that a failure leaves no hook set for a later call in the same
     * test.
     */
    fun freshCaches() = CoordinatorCaches()

    test("T1: a close landing between commitIfCurrent's fetch and its lock rejects the orphaned commit") {
        val caches = freshCaches()
        val uri = "file:///race1.xdl"
        val ticket = caches.mintDispatchTicket(uri)

        caches.commitFetchHook = {
            caches.onConfigClosed(uri)
            caches.commitFetchHook = null
        }
        try {
            var ran = false
            val result = caches.commitIfCurrent(uri, ticket.gen) { ran = true }
            result shouldBe false
            ran shouldBe false
        } finally {
            caches.commitFetchHook = null
        }
    }

    test("T2: a close-then-remint landing mid-commit rejects the straggler but leaves the reborn lifetime live") {
        val caches = freshCaches()
        val uri = "file:///race1-cross-lifetime.xdl"
        val ticket = caches.mintDispatchTicket(uri)

        var reborn: CoordinatorCaches.EvalTicket? = null
        caches.commitFetchHook = {
            caches.onConfigClosed(uri)
            reborn = caches.mintDispatchTicket(uri)
            caches.commitFetchHook = null
        }
        try {
            var stragglerRan = false
            val stragglerResult = caches.commitIfCurrent(uri, ticket.gen) { stragglerRan = true }
            stragglerResult shouldBe false
            stragglerRan shouldBe false

            var freshRan = false
            val freshResult = caches.commitIfCurrent(uri, reborn!!.gen) { freshRan = true }
            freshResult shouldBe true
            freshRan shouldBe true
        } finally {
            caches.commitFetchHook = null
        }
    }

    test("T3: a pre-close straggler cannot commit against a freshly reborn state still at its birth gen") {
        val caches = freshCaches()
        val uri = "file:///race2.xdl"
        val ticket = caches.mintDispatchTicket(uri)
        caches.onConfigClosed(uri)

        var stragglerResult = true
        var stragglerRan = false
        caches.mintCreateHook = {
            stragglerResult = caches.commitIfCurrent(uri, ticket.gen) { stragglerRan = true }
            caches.mintCreateHook = null
        }
        try {
            caches.mintDispatchTicket(uri)
            stragglerResult shouldBe false
            stragglerRan shouldBe false
        } finally {
            caches.mintCreateHook = null
        }
    }

    /**
     * Asserts, on two threads, that [close] returns only after the `block` of a commit in flight has finished. The
     * close takes the commit lock of the state; see [CoordinatorCaches.commitIfCurrent].
     */
    fun assertCloseWaitsForInFlightCommit(uri: String, close: (CoordinatorCaches) -> Unit) {
        val caches = freshCaches()
        val ticket = caches.mintDispatchTicket(uri)
        val events = Collections.synchronizedList(mutableListOf<String>())
        val blockStarted = CountDownLatch(1)
        val release = CountDownLatch(1)

        val threadA = Thread({
            caches.commitIfCurrent(uri, ticket.gen) {
                events.add("block-start")
                blockStarted.countDown()
                release.await(5, TimeUnit.SECONDS)
                events.add("block-end")
            }
        }, "commit-A")
        threadA.start()

        blockStarted.await(5, TimeUnit.SECONDS) shouldBe true

        val threadB = Thread({
            close(caches)
            events.add("close-returned")
        }, "close-B")
        threadB.start()

        // `threadB` blocks on the commit lock that `threadA` holds. A close that does not take the lock returns
        // instead, and the poll ends at `TERMINATED`.
        var wentBlocked = false
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadline) {
            val s = threadB.state
            if (s == Thread.State.BLOCKED) {
                wentBlocked = true
                break
            }
            if (s == Thread.State.TERMINATED) break
            Thread.sleep(2)
        }

        wentBlocked shouldBe true

        release.countDown()
        threadA.join(5_000)
        threadB.join(5_000)
        threadA.isAlive shouldBe false
        threadB.isAlive shouldBe false

        events.toList() shouldBe listOf("block-start", "block-end", "close-returned")
    }

    test("T4: onConfigClosed waits for an in-flight commit to finish before removing the state") {
        assertCloseWaitsForInFlightCommit("file:///race1-close.xdl") { it.onConfigClosed("file:///race1-close.xdl") }
    }

    test("T5: onConfigWithdrawn waits for an in-flight commit to finish before removing the state") {
        assertCloseWaitsForInFlightCommit("file:///race1-withdrawn.xdl") { it.onConfigWithdrawn("file:///race1-withdrawn.xdl") }
    }

    test("contract pin: after a plain close returns, a late commit against the old gen is rejected") {
        val caches = freshCaches()
        val uri = "file:///plain-close.xdl"
        val ticket = caches.mintDispatchTicket(uri)

        caches.onConfigClosed(uri)

        var ran = false
        caches.commitIfCurrent(uri, ticket.gen) { ran = true } shouldBe false
        ran shouldBe false
    }
})
