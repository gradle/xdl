package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * The contract of [FingerprintMemo]: the condition of a hit, a null result of the computation, callers that race on one
 * key, and the read of [FingerprintMemo.peek].
 */
class FingerprintMemoSpec : FunSpec({

    fun universe(): Universe = Universe.build(emptyList(), emptyList())

    test("miss computes and caches; an identical call returns the cached value without recomputing") {
        val memo = FingerprintMemo<String, String>()
        val u = universe()
        val fp = listOf("a" to 1)
        val calls = AtomicInteger(0)

        memo.getOrCompute("k", u, fp) { calls.incrementAndGet(); "v1" } shouldBe "v1"
        memo.getOrCompute("k", u, fp) { calls.incrementAndGet(); "v2" } shouldBe "v1"
        calls.get() shouldBe 1
    }

    test("fingerprint drift recomputes; a structurally-equal but distinct fingerprint instance hits") {
        val memo = FingerprintMemo<String, String>()
        val u = universe()
        val calls = AtomicInteger(0)

        memo.getOrCompute("k", u, listOf("a" to 1)) { calls.incrementAndGet(); "v1" } shouldBe "v1"
        // An equal fingerprint, in new instances of `List` and `Pair`.
        memo.getOrCompute("k", u, listOf("a" to 1)) { calls.incrementAndGet(); "v2" } shouldBe "v1"
        calls.get() shouldBe 1

        memo.getOrCompute("k", u, listOf("a" to 2)) { calls.incrementAndGet(); "v3" } shouldBe "v3"
        calls.get() shouldBe 2
    }

    test("a universe replaced by an equal-content but different-identity instance forces recompute") {
        val memo = FingerprintMemo<String, String>()
        val u1 = universe()
        val u2 = universe() // equal in content to `u1`, and a distinct object
        val fp = listOf("a" to 1)
        val calls = AtomicInteger(0)

        memo.getOrCompute("k", u1, fp) { calls.incrementAndGet(); "v1" } shouldBe "v1"
        memo.getOrCompute("k", u2, fp) { calls.incrementAndGet(); "v2" } shouldBe "v2"
        calls.get() shouldBe 2
    }

    test("a null fingerprint hits against itself") {
        val memo = FingerprintMemo<String, String>()
        val u = universe()
        val calls = AtomicInteger(0)

        memo.getOrCompute("k", u, null) { calls.incrementAndGet(); "v1" } shouldBe "v1"
        memo.getOrCompute("k", u, null) { calls.incrementAndGet(); "v2" } shouldBe "v1"
        calls.get() shouldBe 1
    }

    test("compute returning null is not cached — the next call recomputes") {
        val memo = FingerprintMemo<String, String>()
        val u = universe()
        val fp = listOf("a" to 1)
        val calls = AtomicInteger(0)

        memo.getOrCompute("k", u, fp) { calls.incrementAndGet(); null } shouldBe null
        memo.getOrCompute("k", u, fp) { calls.incrementAndGet(); null } shouldBe null
        calls.get() shouldBe 2

        memo.getOrCompute("k", u, fp) { calls.incrementAndGet(); "v1" } shouldBe "v1"
        calls.get() shouldBe 3
        // A value that is not null is stored.
        memo.getOrCompute("k", u, fp) { calls.incrementAndGet(); "v2" } shouldBe "v1"
        calls.get() shouldBe 3
    }

    test("remove drops one key; clear drops every key") {
        val memo = FingerprintMemo<String, String>()
        val u = universe()
        val fp = listOf("a" to 1)
        memo.getOrCompute("k1", u, fp) { "v1" }
        memo.getOrCompute("k2", u, fp) { "v2" }

        val calls1 = AtomicInteger(0)
        val calls2 = AtomicInteger(0)
        memo.remove("k1")
        memo.getOrCompute("k1", u, fp) { calls1.incrementAndGet(); "v1b" } shouldBe "v1b"
        memo.getOrCompute("k2", u, fp) { calls2.incrementAndGet(); "v2b" } shouldBe "v2"
        calls1.get() shouldBe 1
        calls2.get() shouldBe 0

        memo.clear()
        memo.getOrCompute("k1", u, fp) { calls1.incrementAndGet(); "v1c" } shouldBe "v1c"
        memo.getOrCompute("k2", u, fp) { calls2.incrementAndGet(); "v2c" } shouldBe "v2c"
        calls1.get() shouldBe 2
        calls2.get() shouldBe 1
    }

    test("peek is a test-only raw read with no freshness validation") {
        val memo = FingerprintMemo<String, String>()
        val u1 = universe()
        val u2 = universe()
        val fp = listOf("a" to 1)

        memo.peek("k").shouldBeNull()
        memo.getOrCompute("k", u1, fp) { "v1" }
        memo.peek("k") shouldBe "v1"

        // A `getOrCompute` with another universe computes again, and `peek` returns the stored value with no check.
        memo.getOrCompute("k", u2, fp) { "v2" }
        memo.peek("k") shouldBe "v2"
    }

    test("N threads racing getOrCompute on the same key all observe a non-null, equal value") {
        val memo = FingerprintMemo<String, String>()
        val u = universe()
        val fp = listOf("a" to 1)
        val errors = ConcurrentLinkedQueue<Throwable>()
        val results = ConcurrentLinkedQueue<String?>()

        // Each thread computes the same value from the same inputs, as a caller of `FingerprintMemo` does (see its doc
        // comment). A value that differs per thread would build a race into the test instead of checking the guarantee.
        val threads = (1..16).map {
            Thread {
                try {
                    results += memo.getOrCompute("k", u, fp) { "v" }
                } catch (t: Throwable) {
                    errors += t
                }
            }.apply { isDaemon = true }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(5_000) }

        errors.toList() shouldBe emptyList()
        results.size shouldBe 16
        results.toSet() shouldBe setOf("v")
    }
})
