package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceEdit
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
 * The versions that a rename stamps on its edits, as `documentChanges`, for a client that advertises them
 * (`versionedRenameEdits` in `Coordinator.kt`, and [DocumentVersions]).
 */
class CoordinatorRenameVersionedEditsSpec : FunSpec({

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

    val schema = "root Service {\n  service {\n    port: Int\n  }\n}\n"
    val configText = "service {\n  port 8080\n}\n"

    /** A position on the block name `service`. */
    val onServiceRoot = Position(1, 2)

    /**
     * The schema `lib.xdls`, closed on disk, and the config, open at version 1. A rename of the block name `service`
     * edits both, and an open document and a closed one take different versions (see `versionedRenameEdit`).
     */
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
        return Triple(fx, source, settings)
    }

    /**
     * The edits of [edit] by file name, each list sorted by position. With file names as keys, the edits of two
     * fixtures in two temporary directories compare equal. It reads both forms of a `WorkspaceEdit`.
     */
    fun changesByFilename(edit: WorkspaceEdit): Map<String, List<Pair<Range, String>>> {
        val raw: Map<String, List<Pair<Range, String>>> = edit.changes
            ?.mapValues { (_, edits) -> edits.map { it.range to it.newText } }
            ?: edit.documentChanges.orEmpty().mapNotNull { it.left }.associate { tde ->
                tde.textDocument.uri to tde.edits.mapNotNull { e -> e.left }.map { it.range to it.newText }
            }
        return raw.mapKeys { (uri, _) -> uri.substringAfterLast('/') }
            .mapValues { (_, v) -> v.sortedBy { it.first.start.line * 10_000 + it.first.start.character } }
    }

    test("capability off (default): rename edit stays the plain changes map") {
        val (fx, source, settings) = buildFixture()

        val edit = fx.coordinator.computeRename(uriOf(source), onServiceRoot, "svc").get()

        edit.documentChanges.shouldBeNull()
        edit.changes.keys shouldContainExactlyInAnyOrder listOf(uriOf(source), uriOf(settings))
    }

    test("capability on: open doc gets its version, closed disk doc gets null, same content as capability off") {
        val (offFx, offSource, _) = buildFixture()
        val offEdit = offFx.coordinator.computeRename(uriOf(offSource), onServiceRoot, "svc").get()

        val (onFx, onSource, onSettings) = buildFixture()
        onFx.coordinator.setVersionedRenameEdits(true)
        val onEdit = onFx.coordinator.computeRename(uriOf(onSource), onServiceRoot, "svc").get()

        onEdit.changes.shouldBeNull()
        val byUri = onEdit.documentChanges.shouldNotBeNull().mapNotNull { it.left }.associateBy { it.textDocument.uri }
        byUri.keys shouldContainExactlyInAnyOrder listOf(uriOf(onSource), uriOf(onSettings))
        byUri.getValue(uriOf(onSettings)).textDocument.version shouldBe 1 // the open config, at its version
        byUri.getValue(uriOf(onSource)).textDocument.version.shouldBeNull() // the closed schema, unversioned

        // The same edits in either form.
        changesByFilename(onEdit) shouldBe changesByFilename(offEdit)
    }

    test("an edit keyed by another spelling of an open document stamps that document's version") {
        // The schema is open under one spelling, and its pool entry names it by another (`displayUri`), by which a
        // rename keys its edit of the schema (see `DocumentVersions.versionOf`). The test writes that pool entry.
        // Both spellings hold the text on disk, so only the names differ.
        val (fx, source, settings) = buildFixture()
        val plain = uriOf(source)
        val odd = source.parentFile.toPath().toUri().toString() + "./" + source.name

        fx.coordinator.onDidOpen(TextDocumentItem(plain, "xdls", 3, source.readText()))
        fx.awaitIdle()
        // The pool is re-spelled to `odd` while the client keeps editing the file as `plain`.
        fx.pool.upsert(odd, source.readText())

        withClue("the two spellings must have genuinely diverged, or the test proves nothing") {
            fx.pool.entry(plain)?.displayUri shouldBe odd
            fx.store.get(odd).shouldBeNull()
            fx.store.get(plain).shouldNotBeNull().version shouldBe 3
        }

        fx.coordinator.setVersionedRenameEdits(true)
        // A rename from the config, whose edit of the schema is keyed by the spelling of the pool entry.
        val edit = fx.coordinator.computeRename(uriOf(settings), Position(0, 2), "svc").get()

        val byUri = edit.documentChanges.shouldNotBeNull().mapNotNull { it.left }.associateBy { it.textDocument.uri }
        byUri.keys shouldContainExactlyInAnyOrder listOf(odd, uriOf(settings))
        byUri.getValue(odd).textDocument.version shouldBe 3        // open as `plain`, edited as `odd`
        byUri.getValue(uriOf(settings)).textDocument.version shouldBe 1
    }

    test("a didChange landing mid-request stamps the snapshot's version, not the newer one") {
        // A change of the config to version 2 while the rename runs, after it has read the texts and their versions
        // (see `DocumentVersions`). The `submit` of the injected fan-out pool sends the change and waits until the
        // writer has applied it. `assembleFanOut` submits its tasks after it reads the open configs.
        val fxRef = AtomicReference<Fixture?>()
        val settingsUri = AtomicReference<String?>()
        val armed = AtomicBoolean(false)
        val fanOutPool = object : ForkJoinPool(1) {
            override fun <T> submit(task: ForkJoinTask<T>): ForkJoinTask<T> {
                if (armed.compareAndSet(true, false)) {
                    val fx = fxRef.get()!!
                    val uri = settingsUri.get()!!
                    fx.coordinator.onDidChange(uri, 2, "// touched\n$configText")
                    val deadline = System.currentTimeMillis() + 10_000
                    while (fx.store.get(uri)?.version != 2 && System.currentTimeMillis() < deadline) Thread.sleep(1)
                }
                return super.submit(task)
            }
        }

        val (fx, source, settings) = buildFixture(fanOutPool)
        try {
            fxRef.set(fx)
            settingsUri.set(uriOf(settings))
            fx.coordinator.setVersionedRenameEdits(true)
            armed.set(true)

            val edit = fx.coordinator.computeRename(uriOf(source), onServiceRoot, "svc").get()

            withClue("the interleave must have happened, or the assertion below is vacuous") {
                armed.get() shouldBe false
                fx.store.get(uriOf(settings)).shouldNotBeNull().version shouldBe 2
            }
            val byUri = edit.documentChanges.shouldNotBeNull().mapNotNull { it.left }.associateBy { it.textDocument.uri }
            byUri.getValue(uriOf(settings)).textDocument.version shouldBe 1
        } finally {
            fx.coordinator.shutdown()   // it shuts the injected pool down too
        }
    }
})
