package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import xdl.lsp.internal.Uris

/**
 * The evaluation of the closed scripts of a find-references fan-out on a pool apart from the evaluation pool
 * (`fanOutPool` in `Coordinator.kt`).
 *
 * The test parks the only worker of the evaluation pool on a latch. A `ForkJoinPool` adds no worker for a task
 * blocked on a `CountDownLatch`, so a task submitted to that pool waits until the latch is released. The test
 * asserts that the request completes while the latch is still held, which no task queued behind the parked worker
 * can do.
 */
class CoordinatorFanOutExecutorSpec : FunSpec({

    val schemaText = "root Lib {\n  lib {\n    version: Int\n  }\n}\n"

    fun uriOf(f: File): String = Uris.toUri(f.toPath())
    fun write(ws: File, rel: String, text: String): File =
        File(ws, rel).apply { parentFile.mkdirs(); writeText(text) }

    fun libManifest(id: String, dir: File, source: File) = ContextManifest(
        id = id, displayName = id, kind = "schemaSources",
        selectors = listOf(FileSelector.SchemaSources(dir.toPath(), listOf("*.xdls", "*.xdl"))),
        members = listOf(MemberRef(uriOf(source), readOnly = false)),
    )

    fun consumerManifest(id: String, root: File, vararg members: MemberRef) = ContextManifest(
        id = id, displayName = id, kind = "buildScripts",
        selectors = listOf(FileSelector.ConfigScripts(root.toPath())),
        members = members.toList(),
    )

    test("a references fan-out completes while every dispatch-pool worker is blocked") {
        // One worker, so that one parked task occupies the pool.
        val evalPool = ForkJoinPool(1, ForkJoinPool.defaultForkJoinWorkerThreadFactory, null, true)
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator = Coordinator(
            store, pool, contexts, DiagnosticsPublisher { null },
            evalPoolOverride = evalPool,
        )

        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", schemaText)
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }
        // Closed scripts, which the fan-out evaluates on its pool (`claimedConfigsOnDisk`). Two of them, so that
        // the order of the joins shows in the result.
        val configA = write(ws, "consumer/a/build.gradle.xdl", "lib {\n  version 21\n}\n")
        val configB = write(ws, "consumer/b/build.gradle.xdl", "lib {\n  version 17\n}\n")

        coordinator.commitManifests(
            "gradle", listOf(
                libManifest("schemas:lib", libDir, source),
                consumerManifest(
                    "build:consumer", consumerRoot,
                    MemberRef(uriOf(source), readOnly = false),
                ),
            )
        )
        check(coordinator.awaitIdle()) { "coordinator did not go idle" }

        // The result with both pools free, which the result of the blocked run must equal.
        val baseline = coordinator.computeReferences(uriOf(source), Position(1, 3), includeDeclaration = true)
        baseline.map { it.uri }.toSet() shouldBe setOf(uriOf(source), uriOf(configA), uriOf(configB))

        val release = CountDownLatch(1)
        val parked = CountDownLatch(evalPool.parallelism)
        val blocked = AtomicReference<List<Location>>()
        val done = CountDownLatch(1)
        try {
            repeat(evalPool.parallelism) {
                evalPool.execute {
                    parked.countDown()
                    release.await()
                }
            }
            check(parked.await(10, TimeUnit.SECONDS)) { "dispatch pool workers never parked" }

            // On a thread of its own, so that a fan-out queued behind the parked worker fails the wait on `done`
            // and does not hang the suite.
            thread(isDaemon = true, name = "fanout-request") {
                blocked.set(coordinator.computeReferences(uriOf(source), Position(1, 3), includeDeclaration = true))
                done.countDown()
            }

            withClue("the fan-out must not queue behind the saturated dispatch pool") {
                done.await(10, TimeUnit.SECONDS) shouldBe true
            }
            withClue("the fan-out must complete BEFORE the dispatch pool is released") {
                release.count shouldBe 1L
            }
            // The fan-out joins its tasks in path order, whichever pool runs them.
            blocked.get() shouldBe baseline
        } finally {
            release.countDown()
            coordinator.shutdown()
        }
    }
})
