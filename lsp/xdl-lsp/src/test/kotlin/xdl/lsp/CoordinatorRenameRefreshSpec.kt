package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.services.LanguageClient
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.ForkJoinTask
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The copy of a rename's edits of closed schemas into the document pool, and the cases that skip it
 * (`refreshRenamedSchemasInRegistry` in `Coordinator.kt`).
 */
class CoordinatorRenameRefreshSpec : FunSpec({

    class RecordingClient : LanguageClient {
        val published = ConcurrentHashMap<String, CopyOnWriteArrayList<List<Diagnostic>>>()
        override fun publishDiagnostics(params: PublishDiagnosticsParams) {
            published.getOrPut(params.uri) { CopyOnWriteArrayList() }.add(params.diagnostics.toList())
        }
        override fun telemetryEvent(o: Any?) {}
        override fun logMessage(m: MessageParams?) {}
        override fun showMessage(m: MessageParams?) {}
        override fun showMessageRequest(p: ShowMessageRequestParams?): CompletableFuture<MessageActionItem> =
            CompletableFuture.completedFuture(null)
    }

    class Fixture(fanOutPool: ForkJoinPool? = null) {
        val client = RecordingClient()
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator = Coordinator(
            store, pool, contexts, DiagnosticsPublisher { client }, window = WindowClient { client },
            fanOutPoolOverride = fanOutPool,
        )
        fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }
    }

    fun uriOf(f: File): String = f.toPath().toUri().toString()
    fun write(ws: File, rel: String, text: String): File =
        File(ws, rel).apply { parentFile.mkdirs(); writeText(text) }

    val schema =
        "root Service with Component {\n  service {\n    port: Int\n  }\n}\n" +
            "trait Component { tag: String? }\n" +
            "extension Metrics for Component {\n  metrics {\n    enabled: Bool?\n  }\n}\n"
    val configText = "service {\n  port 8080\n  metrics {\n  }\n}\n"
    /**
     * On the activation `metrics` in the config. A rename from there also edits the body block name of
     * `extension Metrics` in the closed schema, which is the edit that the pool copies.
     */
    val onActivation = Position(2, 4)

    /** The schema `lib.xdls`, closed on disk, and the settings script, open at version 1. */
    fun buildFixture(fanOutPool: ForkJoinPool? = null): Triple<Fixture, File, File> {
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", schema)
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }
        val settings = write(ws, "consumer/settings.gradle.xdl", configText)

        val fx = Fixture(fanOutPool)
        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                ContextManifest(
                    id = "schemas:lib", displayName = "schemas:lib", kind = "plugin-sources",
                    selectors = listOf(FileSelector.SchemaSources(libDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    members = listOf(MemberRef(uriOf(source), readOnly = false)),
                ),
                ContextManifest(
                    id = "build:consumer", displayName = "build:consumer", kind = "buildScripts",
                    selectors = listOf(FileSelector.ConfigScripts(consumerRoot.toPath())),
                    members = listOf(MemberRef(uriOf(source), readOnly = false)),
                ),
            ),
        )
        fx.coordinator.onDidOpen(TextDocumentItem(uriOf(settings), "xdl", 1, settings.readText()))
        fx.awaitIdle()
        // The activation `metrics { }` resolves before the rename.
        fx.client.published[uriOf(settings)]!!.last() shouldBe emptyList()
        return Triple(fx, source, settings)
    }

    /**
     * A fan-out pool that runs [interleave] once, at its first `submit`, on the request thread. That is inside a rename
     * request, after it has read the schemas that its ranges are computed against (`assembleFanOut`).
     */
    fun interleavingPool(interleave: () -> Unit): ForkJoinPool {
        val armed = AtomicBoolean(true)
        return object : ForkJoinPool(1) {
            override fun <T> submit(task: ForkJoinTask<T>): ForkJoinTask<T> {
                if (armed.compareAndSet(true, false)) interleave()
                return super.submit(task)
            }
        }
    }

    /** Waits until [condition] holds, which the writer makes true later, and fails after 10 seconds. */
    fun awaitCondition(clue: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(1)
        check(condition()) { "interleave never took effect: $clue" }
    }

    fun pooledSource(fx: Fixture, uri: String): String = fx.pool.entry(uri)!!.source

    test("renaming an extension activated in an open config refreshes the CLOSED schema in the registry") {
        val (fx, source, settings) = buildFixture()

        val edit = fx.coordinator.computeRename(uriOf(settings), onActivation, "gauges").get()
        edit.changes.keys shouldBe setOf(uriOf(source), uriOf(settings))

        // The client applies the edit of the open config, and its write of the closed schema causes no watched-file
        // event here.
        fx.coordinator.onDidChange(uriOf(settings), 2, "service {\n  port 8080\n  gauges {\n  }\n}\n")
        fx.awaitIdle()

        // The renamed activation resolves against the copy of the schema in the pool.
        fx.client.published[uriOf(settings)]!!.last() shouldBe emptyList()
    }

    test("a versioned edit whose documents have not moved still mirrors into the registry") {
        val (fx, source, settings) = buildFixture()
        fx.coordinator.setVersionedRenameEdits(true)

        fx.coordinator.computeRename(uriOf(settings), onActivation, "gauges").get()
        fx.awaitIdle()

        pooledSource(fx, uriOf(source)) shouldBe schema.replace("  metrics {", "  gauges {")
    }

    test("a versioned edit the client will refuse wholesale is not mirrored into the registry") {
        // The config changes to version 2 while the rename runs, so that a client that checks versions refuses the
        // edit stamped with version 1, the edit of the closed schema included (see `refreshRenamedSchemasInRegistry`).
        val fxRef = AtomicReference<Fixture?>()
        val settingsUri = AtomicReference<String?>()
        val pool = interleavingPool {
            val fx = fxRef.get()!!
            val uri = settingsUri.get()!!
            fx.coordinator.onDidChange(uri, 2, "// touched\n$configText")
            awaitCondition("didChange v2 never applied") { fx.store.get(uri)?.version == 2 }
        }

        val (fx, source, settings) = buildFixture(pool)
        try {
            fxRef.set(fx)
            settingsUri.set(uriOf(settings))
            fx.coordinator.setVersionedRenameEdits(true)

            val edit = fx.coordinator.computeRename(uriOf(settings), onActivation, "gauges").get()
            fx.awaitIdle()

            val byUri = edit.documentChanges.shouldNotBeNull().mapNotNull { it.left }.associateBy { it.textDocument.uri }
            withClue("the rename must have produced the closed schema's edit, or nothing is being mirrored") {
                byUri.keys shouldContainExactlyInAnyOrder listOf(uriOf(source), uriOf(settings))
            }
            withClue("the interleave must have happened, or the assertions below are vacuous") {
                fx.store.get(uriOf(settings)).shouldNotBeNull().version shouldBe 2
                // The stamp of version 1, which the client refuses against its version 2.
                byUri.getValue(uriOf(settings)).textDocument.version shouldBe 1
            }

            pooledSource(fx, uriOf(source)) shouldBe schema
            // The buffer still activates `metrics`, which the registry still declares.
            fx.client.published[uriOf(settings)]!!.last() shouldBe emptyList()
        } finally {
            fx.coordinator.shutdown()   // it shuts the injected pool down too
        }
    }

    test("a pooled schema re-parsed between compute and splice is left alone, not spliced at stale offsets") {
        // The schema changes on disk while the rename runs, and the pool parses it again before the copy (see
        // `refreshRenamedSchemasInRegistry`). The new first line moves every offset of the schema.
        val movedSchema = "// moved\n$schema"
        val fxRef = AtomicReference<Fixture?>()
        val sourceRef = AtomicReference<File?>()
        val pool = interleavingPool {
            val fx = fxRef.get()!!
            val file = sourceRef.get()!!
            val before = fx.pool.parsedSchemas().single { it.uri == uriOf(file) }
            file.writeText(movedSchema)
            fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(file), FileChangeType.Changed)))
            awaitCondition("the watched-file re-parse never landed") {
                fx.pool.parsedSchemas().singleOrNull { it.uri == uriOf(file) }?.let { it !== before } == true
            }
        }

        val (fx, source, settings) = buildFixture(pool)
        try {
            fxRef.set(fx)
            sourceRef.set(source)

            val edit = fx.coordinator.computeRename(uriOf(settings), onActivation, "gauges").get()
            fx.awaitIdle()

            withClue("the rename must have produced the closed schema's edit, or nothing is being mirrored") {
                edit.changes.keys shouldContainExactlyInAnyOrder listOf(uriOf(source), uriOf(settings))
            }
            pooledSource(fx, uriOf(source)) shouldBe movedSchema
        } finally {
            fx.coordinator.shutdown()
        }
    }

    test("a schema open under another spelling of the same file is not mirrored into") {
        // The schema is open under one spelling, and its pool entry names it by another (`displayUri`), by which the
        // rename keys its edit of the schema. The test writes that pool entry. Both spellings hold the text on disk, so
        // only the names differ. The copy skips an open schema (see `refreshRenamedSchemasInRegistry`).
        val (fx, source, settings) = buildFixture()
        val plain = uriOf(source)
        val odd = source.parentFile.toPath().toUri().toString() + "./" + source.name

        fx.coordinator.onDidOpen(TextDocumentItem(plain, "xdls", 3, source.readText()))
        fx.awaitIdle()
        fx.pool.upsert(odd, source.readText())
        withClue("the two spellings must have genuinely diverged, or the test proves nothing") {
            fx.pool.entry(plain)?.displayUri shouldBe odd
            fx.store.get(odd).shouldBeNull()
            fx.store.get(plain).shouldNotBeNull().version shouldBe 3
        }

        fx.coordinator.computeRename(uriOf(settings), onActivation, "gauges").get()
        fx.awaitIdle()

        pooledSource(fx, plain) shouldBe schema
    }
})
