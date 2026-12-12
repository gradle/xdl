package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.services.LanguageClient
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import xdl.lsp.internal.Uris

/**
 * The eager pass, which publishes the diagnostics of the closed configs that a rebuilt context claims
 * (`eagerDiagnostics` and `evaluateClosedConfigsOf` in `Coordinator.kt`), and the withdrawal of those diagnostics
 * when a config is deleted, no longer claimed or published under another spelling. The pass is off unless
 * [Coordinator.setEagerDiagnostics] turns it on.
 */
class CoordinatorEagerDiagnosticsSpec : FunSpec({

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
        fun latest(uri: String): List<Diagnostic>? = published[uri]?.lastOrNull()
    }

    class Fixture(eager: Boolean = true) {
        val client = RecordingClient()
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator = Coordinator(store, pool, contexts, DiagnosticsPublisher { client })

        init {
            coordinator.setEagerDiagnostics(eager)
        }

        fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }
    }

    fun uriOf(f: File): String = Uris.toUri(f.toPath())

    fun writeSchema(ws: File): File = File(ws, "schemas/a.xdls").apply {
        parentFile.mkdirs(); writeText("root LibA {\n  liba {\n    version: Int\n  }\n}\n")
    }

    fun buildManifest(id: String, rootDir: File, schema: File) = ContextManifest(
        id = id, displayName = id, kind = "buildScripts",
        selectors = listOf(FileSelector.ConfigScripts(rootDir.toPath())),
        members = listOf(MemberRef(uriOf(schema), readOnly = false)),
    )

    test("eager: a closed config with an error is evaluated and its diagnostics published") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val root = File(ws, "a").apply { mkdirs() }
        val schema = writeSchema(ws)
        val cfg = File(root, "settings.gradle.xdl").apply { writeText("nope {\n  version 17\n}\n") }

        fx.coordinator.commitManifests("gradle", listOf(buildManifest("build:a", root, schema)))
        fx.awaitIdle()

        fx.client.latest(uriOf(cfg))!!.isNotEmpty() shouldBe true
    }

    test("eager: a clean closed config publishes empty diagnostics") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val root = File(ws, "a").apply { mkdirs() }
        val schema = writeSchema(ws)
        val cfg = File(root, "settings.gradle.xdl").apply { writeText("liba {\n  version 17\n}\n") }

        fx.coordinator.commitManifests("gradle", listOf(buildManifest("build:a", root, schema)))
        fx.awaitIdle()

        fx.client.latest(uriOf(cfg)) shouldBe emptyList()
    }

    test("eager: a closed config eval does not populate the effective cache (don't-cache-closed)") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val root = File(ws, "a").apply { mkdirs() }
        val schema = writeSchema(ws)
        val cfg = File(root, "settings.gradle.xdl").apply { writeText("liba {\n  version 17\n}\n") }

        fx.coordinator.commitManifests("gradle", listOf(buildManifest("build:a", root, schema)))
        fx.awaitIdle()

        fx.coordinator.getEffectiveDefinition(uriOf(cfg)) shouldBe null
    }

    test("eager OFF (default): closed configs are not evaluated") {
        val ws = tempdir().realpathed()
        val fx = Fixture(eager = false)
        val root = File(ws, "a").apply { mkdirs() }
        val schema = writeSchema(ws)
        val cfg = File(root, "settings.gradle.xdl").apply { writeText("nope {\n  version 17\n}\n") }

        fx.coordinator.commitManifests("gradle", listOf(buildManifest("build:a", root, schema)))
        fx.awaitIdle()

        fx.client.latest(uriOf(cfg)) shouldBe null
    }

    test("eager: precise configScriptPaths drive the eval, reaching configs the glob walk excludes") {
        // The config is under `build/`, which the glob walk of `ContextSet.claimedConfigsOnDisk` skips. Only the
        // paths that the manifest lists reach it.
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val root = File(ws, "a").apply { mkdirs() }
        val schema = writeSchema(ws)
        val cfg = File(root, "build/x.gradle.xdl").apply { parentFile.mkdirs(); writeText("nope {\n  version 17\n}\n") }
        val manifest = buildManifest("build:a", root, schema).copy(configScriptPaths = listOf(cfg.toPath()))

        fx.coordinator.commitManifests("gradle", listOf(manifest))
        fx.awaitIdle()

        fx.client.latest(uriOf(cfg))!!.isNotEmpty() shouldBe true
    }

    test("eager: closing a covered config re-publishes its on-disk diagnostics") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val root = File(ws, "a").apply { mkdirs() }
        val schema = writeSchema(ws)
        val cfg = File(root, "settings.gradle.xdl").apply { writeText("nope {\n  version 17\n}\n") }

        fx.coordinator.commitManifests("gradle", listOf(buildManifest("build:a", root, schema)))
        fx.awaitIdle()
        fx.client.latest(uriOf(cfg))!!.isNotEmpty() shouldBe true

        // The config is opened and closed with no edit. Its errors on disk stay published, with no wait for the
        // next rebuild.
        fx.coordinator.onDidOpen(TextDocumentItem(uriOf(cfg), "xdl", 1, cfg.readText()))
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(cfg))
        fx.awaitIdle()

        fx.client.latest(uriOf(cfg))!!.isNotEmpty() shouldBe true
    }

    test("eager: a config de-claimed by a manifest commit (file still on disk) has its diagnostics withdrawn") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val root = File(ws, "a").apply { mkdirs() }
        val schema = writeSchema(ws)
        val cfg = File(root, "settings.gradle.xdl").apply { writeText("nope {\n  version 17\n}\n") }

        fx.coordinator.commitManifests("gradle", listOf(buildManifest("build:a", root, schema)))
        fx.awaitIdle()
        fx.client.latest(uriOf(cfg))!!.isNotEmpty() shouldBe true

        // The next commit drops the build, as when an `includeBuild` is removed. The config stays on disk, so no
        // `Deleted` event comes, and the commit withdraws the diagnostics.
        fx.coordinator.commitManifests("gradle", emptyList())
        fx.awaitIdle()

        fx.client.latest(uriOf(cfg)) shouldBe emptyList()
    }

    test("removing the last file-scheme folder still rebuilds when only a non-file folder remains") {
        val ws = tempdir().realpathed()
        val fx = Fixture(eager = false)
        writeSchema(ws)
        val cfg = File(ws, "settings.gradle.xdl").apply { writeText("liba {\n  version 17\n}\n") }

        fx.coordinator.initializeWorkspaces(listOf(org.eclipse.lsp4j.WorkspaceFolder(uriOf(ws), "ws")))
        fx.awaitIdle()
        fx.coordinator.onDidOpen(TextDocumentItem(uriOf(cfg), "xdl", 1, cfg.readText()))
        fx.awaitIdle()
        fx.client.latest(uriOf(cfg)) shouldBe emptyList() // valid against the schema of the scan

        // The new folder has a URI with no local path, so no manifest can be loaded. The schemas of the removed
        // folder leave the pool, and the fallback context is rebuilt all the same.
        fx.coordinator.onDidChangeWorkspaceFolders(
            listOf(org.eclipse.lsp4j.WorkspaceFolder("vscode-vfs://remote/x", "virtual")),
            listOf(org.eclipse.lsp4j.WorkspaceFolder(uriOf(ws), "ws")),
        )
        fx.awaitIdle()

        fx.client.latest(uriOf(cfg))!!.isNotEmpty() shouldBe true // the root no longer resolves
    }

    test("eager: republishing a covered config under a different URI spelling withdraws the earlier spelling") {
        // The first publish is under the canonical spelling, from the rebuild. The close publishes again under the
        // spelling the client opened the config with. See `CoordinatorCaches.recordEagerPublished`.
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val root = File(ws, "a").apply { mkdirs() }
        val schema = writeSchema(ws)
        val cfg = File(root, "settings.gradle.xdl").apply { writeText("nope {\n  version 17\n}\n") }

        fx.coordinator.commitManifests("gradle", listOf(buildManifest("build:a", root, schema)))
        fx.awaitIdle()
        val canonicalUri = uriOf(cfg)
        fx.client.latest(canonicalUri)!!.isNotEmpty() shouldBe true

        // Another spelling of the same file, with a `.` segment.
        val altUri = canonicalUri.replace("/settings.gradle.xdl", "/./settings.gradle.xdl")
        altUri shouldNotBe canonicalUri

        fx.coordinator.onDidOpen(TextDocumentItem(altUri, "xdl", 1, cfg.readText()))
        fx.awaitIdle()
        fx.coordinator.onDidClose(altUri)
        fx.awaitIdle()

        // The canonical spelling is withdrawn, and `altUri` holds the diagnostics.
        fx.client.latest(canonicalUri) shouldBe emptyList()
        fx.client.latest(altUri)!!.isNotEmpty() shouldBe true
    }

    test("eager: deleting a closed config withdraws its diagnostics") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val root = File(ws, "a").apply { mkdirs() }
        val schema = writeSchema(ws)
        val cfg = File(root, "settings.gradle.xdl").apply { writeText("nope {\n  version 17\n}\n") }

        fx.coordinator.commitManifests("gradle", listOf(buildManifest("build:a", root, schema)))
        fx.awaitIdle()
        fx.client.latest(uriOf(cfg))!!.isNotEmpty() shouldBe true

        cfg.delete()
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(cfg), FileChangeType.Deleted)))
        fx.awaitIdle()

        fx.client.latest(uriOf(cfg)) shouldBe emptyList()
    }
})
