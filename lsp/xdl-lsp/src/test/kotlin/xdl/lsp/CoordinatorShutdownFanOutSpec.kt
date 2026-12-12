package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentItem
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import xdl.lsp.internal.Uris

/**
 * The shutdown of the coordinator ([Coordinator.shutdown]) while a find-references request or a rebuild's follow-up
 * still submits evaluations to its pools. For the request, see the catch of `RejectedExecutionException` in
 * `assembleFanOut` in `Coordinator.kt`.
 */
class CoordinatorShutdownFanOutSpec : FunSpec({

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

    test("computeReferences degrades to a partial result instead of throwing when shutdown races the fan-out") {
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator = Coordinator(store, pool, contexts, DiagnosticsPublisher { null })

        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", schemaText)
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }
        // Closed, so that the fan-out evaluates it on its pool (`claimedConfigsOnDisk`).
        val closedConfig = write(ws, "consumer/app/build.gradle.xdl", "lib {\n  version 21\n}\n")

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
        // The fan-out reaches the closed script before the shutdown, so the request below submits its evaluation to
        // the pool.
        val before = coordinator.computeReferences(uriOf(source), Position(1, 3), includeDeclaration = true)
        before.map { it.uri }.toSet() shouldBe setOf(uriOf(source), uriOf(closedConfig))

        // The shutdown happens while the request is computed, after its wait for the writer. The fan-out then
        // submits the closed script to the shut-down pool, and the request returns a result and throws nothing.
        coordinator.answer {
            coordinator.shutdown()
            computeReferences(uriOf(source), Position(1, 3), includeDeclaration = true)
        }
    }

    test("a rebuild's follow-up run after the eval pool has shut down fails nothing on the writer") {
        // The shutdown stops the evaluation pool while the writer still runs what was queued before it, such as a
        // follow-up that dispatches the open configs again.
        val evalPool = ForkJoinPool(2)
        val pool = DocumentPool()
        val coordinator = Coordinator(
            DocumentStore(), pool, ContextSet(pool), DiagnosticsPublisher { null },
            evalPoolOverride = evalPool,
        )
        coordinator.onDidOpen(TextDocumentItem("file:///shutdown/app.xdl", "xdl", 1, "lib {\n  version 21\n}\n"))
        check(coordinator.awaitIdle()) { "coordinator did not go idle" }
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        // An exception that escapes the follow-up ends the writer's thread, and the handler records it first.
        val escaped = CopyOnWriteArrayList<Throwable>()
        var writerThread: Thread? = null
        coordinator.followUpHook = {
            coordinator.followUpHook = null
            writerThread = Thread.currentThread().apply { setUncaughtExceptionHandler { _, e -> escaped += e } }
            reached.countDown()
            release.await(20, TimeUnit.SECONDS)
        }
        try {
            // A new schema rebuilds the open config's universe, and the follow-up of the rebuild dispatches the
            // config again.
            coordinator.onDidOpen(TextDocumentItem("file:///shutdown/lib.xdls", "xdls", 1, schemaText))
            check(reached.await(20, TimeUnit.SECONDS)) { "the rebuild had no follow-up" }
            val shutdown = thread { coordinator.shutdown() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!evalPool.isShutdown) {
                check(System.nanoTime() < deadline) { "the eval pool did not shut down" }
                Thread.onSpinWait()
            }
            release.countDown()
            shutdown.join(20_000)
            checkNotNull(writerThread).join(20_000)
        } finally {
            release.countDown()
        }

        escaped.shouldBeEmpty()
    }
})
