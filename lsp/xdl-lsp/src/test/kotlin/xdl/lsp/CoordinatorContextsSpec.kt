package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceFolder
import org.eclipse.lsp4j.services.LanguageClient
import xdl.lsp.internal.Uris
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The life of the manifest contexts in the [Coordinator]. A commit routes and evaluates the open configs again
 * ([Coordinator.commitManifests]), and a schema change rebuilds only the contexts that hold it. Contexts with equal
 * member sets share one universe ([UniverseCache]), and a load of the workspace folders publishes a schema's
 * diagnostics once.
 */
class CoordinatorContextsSpec : FunSpec({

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
        fun publishCount(uri: String): Int = published[uri]?.size ?: 0
        fun reset() = published.clear()
    }

    class Fixture {
        val client = RecordingClient()
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator = Coordinator(store, pool, contexts, DiagnosticsPublisher { client })

        fun openConfig(uri: String, text: String) {
            coordinator.onDidOpen(TextDocumentItem(uri, "xdl", 1, text))
        }

        fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }
    }

    fun schemaText(blockName: String, root: String) =
        "root $blockName {\n  $root {\n    version: Int\n  }\n}\n"

    fun writeSchema(dir: File, name: String, blockName: String, root: String): File =
        File(dir, name).apply { parentFile.mkdirs(); writeText(schemaText(blockName, root)) }

    fun uriOf(f: File): String = Uris.toUri(f.toPath())

    fun buildManifest(id: String, rootDir: File, schema: File) = ContextManifest(
        id = id, displayName = id, kind = "buildScripts",
        selectors = listOf(FileSelector.ConfigScripts(rootDir.toPath())),
        members = listOf(MemberRef(uriOf(schema), readOnly = false)),
    )

    test("configs evaluate against their own build's universe, not a global one") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val rootA = File(ws, "a").apply { mkdirs() }
        val rootB = File(ws, "b").apply { mkdirs() }
        val schemaA = writeSchema(ws, "schemas/a.xdls", "LibA", "liba")
        val schemaB = writeSchema(ws, "schemas/b.xdls", "LibB", "libb")

        fx.coordinator.commitManifests(
            "gradle", listOf(
                buildManifest("build:a", rootA, schemaA),
                buildManifest("build:b", rootB, schemaB),
            )
        )
        fx.awaitIdle()

        val configA = uriOf(File(rootA, "settings.gradle.xdl"))
        val configB = uriOf(File(rootB, "settings.gradle.xdl"))
        // One text, whose root only the universe of `build:a` declares.
        fx.openConfig(configA, "liba {\n  version 17\n}\n")
        fx.openConfig(configB, "liba {\n  version 17\n}\n")
        fx.awaitIdle()

        fx.client.latest(configA) shouldBe emptyList()
        val msgB: String = fx.client.latest(configB)!!.single().message.left
        msgB.contains("liba") shouldBe true
    }

    test("a plugin's src/main/xdl/<id>.xdl resolves the `plugin` root against its plugin-sources universe") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val schemasDir = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
        // A member that stands for the bootstrap schema, which declares the root of block name `plugin`.
        val bootstrap = File(ws, "schemas/bootstrap.xdls").apply {
            parentFile.mkdirs()
            writeText("root PluginDescriptor {\n  plugin {\n    displayName: String?\n  }\n}\n")
        }
        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                ContextManifest(
                    id = "schemas:build-logic", displayName = "schemas:build-logic", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    members = listOf(MemberRef(uriOf(bootstrap), readOnly = true)),
                ),
            ),
        )
        fx.awaitIdle()

        // See `claimsSourceConfig` in `ContextSet.kt` for the routing of a descriptor.
        val pluginConfig = uriOf(File(schemasDir, "com.example.lib.xdl"))
        fx.openConfig(pluginConfig, "plugin {\n  displayName \"Lib\"\n}\n")
        fx.awaitIdle()

        fx.client.latest(pluginConfig) shouldBe emptyList()
        (fx.coordinator.getEffectiveDefinition(pluginConfig) != null) shouldBe true
    }

    test("a schema edit rebuilds only its containing context and re-dispatches only that context's configs") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val rootA = File(ws, "a").apply { mkdirs() }
        val rootB = File(ws, "b").apply { mkdirs() }
        val schemaA = writeSchema(ws, "schemas/a.xdls", "LibA", "liba")
        val schemaB = writeSchema(ws, "schemas/b.xdls", "LibB", "libb")

        fx.coordinator.commitManifests(
            "gradle", listOf(
                buildManifest("build:a", rootA, schemaA),
                buildManifest("build:b", rootB, schemaB),
            )
        )
        val configA = uriOf(File(rootA, "settings.gradle.xdl"))
        val configB = uriOf(File(rootB, "settings.gradle.xdl"))
        fx.openConfig(configA, "liba {\n  version 17\n}\n")
        fx.openConfig(configB, "libb {\n  version 17\n}\n")
        fx.awaitIdle()
        fx.client.reset()

        // A change on disk that gives the config of `build:a` an error.
        schemaA.writeText("root LibA {\n  liba {\n    version: String\n  }\n}\n")
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(schemaA), FileChangeType.Changed)))
        fx.awaitIdle()

        val msgA: String = fx.client.latest(configA)!!.single().message.left
        msgA.contains("type mismatch") shouldBe true
        fx.client.publishCount(configB) shouldBe 0
    }

    test("content-identical member sets share one Universe instance") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val rootA = File(ws, "a").apply { mkdirs() }
        val rootB = File(ws, "b").apply { mkdirs() }
        val shared = writeSchema(ws, "schemas/shared.xdls", "Lib", "lib")

        fx.coordinator.commitManifests(
            "gradle", listOf(
                buildManifest("build:a", rootA, shared),
                buildManifest("build:b", rootB, shared),
            )
        )
        fx.awaitIdle()

        val homeA = fx.contexts.home(uriOf(File(rootA, "settings.gradle.xdl")))
        val homeB = fx.contexts.home(uriOf(File(rootB, "settings.gradle.xdl")))
        homeA.id shouldBe "build:a"
        homeB.id shouldBe "build:b"
        homeA.universe shouldBeSameInstanceAs homeB.universe
    }

    test("a manifest commit re-routes an already-open config and re-evaluates it (routing delta)") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val rootA = File(ws, "a").apply { mkdirs() }
        val schemaA = writeSchema(ws, "schemas/a.xdls", "LibA", "liba")
        val configA = uriOf(File(rootA, "settings.gradle.xdl"))

        // Opened before any commit, in the fallback context, which holds no schema.
        fx.openConfig(configA, "liba {\n  version 17\n}\n")
        fx.awaitIdle()
        fx.client.latest(configA)!!.isNotEmpty() shouldBe true

        fx.coordinator.commitManifests("gradle", listOf(buildManifest("build:a", rootA, schemaA)))
        fx.awaitIdle()

        // With no change to the config.
        fx.client.latest(configA) shouldBe emptyList()
    }

    test("replacing a partition evicts orphaned provider-ingested docs and re-evaluates re-homed configs") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val rootA = File(ws, "a").apply { mkdirs() }
        val schemaA = writeSchema(ws, "schemas/a.xdls", "LibA", "liba")
        val configA = uriOf(File(rootA, "settings.gradle.xdl"))

        fx.coordinator.commitManifests("gradle", listOf(buildManifest("build:a", rootA, schemaA)))
        fx.openConfig(configA, "liba {\n  version 17\n}\n")
        fx.awaitIdle()
        fx.client.latest(configA) shouldBe emptyList()
        fx.pool.contains(uriOf(schemaA)) shouldBe true

        fx.coordinator.commitManifests("gradle", emptyList())
        fx.awaitIdle()

        // The config, now in the fallback context, is evaluated again with no schema.
        fx.pool.contains(uriOf(schemaA)) shouldBe false
        fx.client.latest(configA)!!.isNotEmpty() shouldBe true
        fx.client.latest(uriOf(schemaA)) shouldBe emptyList()
    }

    test("a FOLDER-SCANNED schema declared as a member survives its context disappearing (F7)") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val schema = writeSchema(ws, "lib/lib.xdls", "Lib", "lib")
        val appRoot = File(ws, "app").apply { mkdirs() }

        fx.coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(ws), "ws")))
        fx.awaitIdle()
        check(fx.pool.contains(uriOf(schema))) { "precondition: schema must be folder-scanned" }

        // The context of a build then declares the schema a member.
        fx.coordinator.commitManifests(
            "gradle", listOf(
                ContextManifest(
                    id = "build:app", displayName = "build:app", kind = "buildScripts",
                    selectors = listOf(FileSelector.ConfigScripts(appRoot.toPath())),
                    members = listOf(MemberRef(uriOf(schema), readOnly = false)),
                ),
            )
        )
        fx.awaitIdle()

        fx.coordinator.commitManifests("gradle", emptyList())
        fx.awaitIdle()

        // See `Coordinator.commitManifests` for the documents that a commit evicts.
        fx.pool.contains(uriOf(schema)) shouldBe true
        fx.contexts.fallback.members().contains(Uris.canonicalUri(uriOf(schema))) shouldBe true
    }

    test("init builds+publishes the fallback exactly once (no redundant pre-manifest build)") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val schema = writeSchema(ws, "lib/lib.xdls", "Lib", "lib")

        fx.coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(ws), "ws")))
        fx.awaitIdle()

        fx.client.publishCount(uriOf(schema)) shouldBe 1
    }

    test("adding a workspace folder builds+publishes the fallback exactly once") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val schema = writeSchema(ws, "lib/lib.xdls", "Lib", "lib")

        fx.coordinator.onDidChangeWorkspaceFolders(listOf(WorkspaceFolder(uriOf(ws), "ws")), emptyList())
        fx.awaitIdle()

        fx.client.publishCount(uriOf(schema)) shouldBe 1
    }

    test("removing the last workspace folder rebuilds the fallback so its schemas no longer resolve") {
        // See `Coordinator.onDidChangeWorkspaceFolders` for the rebuild when no folder is left.
        val ws = tempdir().realpathed()
        val fx = Fixture()
        writeSchema(ws, "lib/lib.xdls", "Lib", "lib")
        fx.coordinator.onDidChangeWorkspaceFolders(listOf(WorkspaceFolder(uriOf(ws), "ws")), emptyList())
        fx.awaitIdle()

        val cfg = uriOf(File(ws, "settings.gradle.xdl"))
        fx.openConfig(cfg, "lib {\n  version 17\n}\n")
        fx.awaitIdle()
        fx.client.latest(cfg) shouldBe emptyList() // the fallback context holds the schema

        fx.coordinator.onDidChangeWorkspaceFolders(emptyList(), listOf(WorkspaceFolder(uriOf(ws), "ws")))
        fx.awaitIdle()

        fx.pool.contains(uriOf(File(ws, "lib/lib.xdls"))) shouldBe false
        fx.client.latest(cfg)!!.isNotEmpty() shouldBe true
    }
})
