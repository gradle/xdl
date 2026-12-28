package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.services.LanguageClient
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The warning that a build may be out of sync, which the server shows once per manifest load when the declared
 * defaults host of a manifest-backed context changes (`warnIfSyncMayBeStale` in `Coordinator.kt`). With the option
 * of [SyncStaleness], the server sends its notification in place of the warning, and then for each such change and
 * each save of the host. This test class also checks that a manifest commit reads a closed member from disk again
 * ([Coordinator.commitManifests]).
 */
class CoordinatorSyncStalenessSpec : FunSpec({

    class RecordingClient : LanguageClient, org.eclipse.lsp4j.jsonrpc.Endpoint {
        val warnings = CopyOnWriteArrayList<String>()
        val notifications = CopyOnWriteArrayList<Pair<String, Any?>>()
        override fun request(method: String, parameter: Any?): CompletableFuture<*> =
            CompletableFuture.completedFuture(null)
        override fun notify(method: String, parameter: Any?) {
            notifications += method to parameter
        }
        override fun publishDiagnostics(params: PublishDiagnosticsParams) {}
        override fun telemetryEvent(o: Any?) {}
        override fun logMessage(m: MessageParams?) {}
        override fun showMessage(m: MessageParams?) {
            if (m?.type == MessageType.Warning) warnings += m.message
        }
        override fun showMessageRequest(p: ShowMessageRequestParams?): CompletableFuture<MessageActionItem> =
            CompletableFuture.completedFuture(null)
    }

    class Fixture {
        val client = RecordingClient()
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator =
            Coordinator(store, pool, contexts, DiagnosticsPublisher { client }, window = WindowClient { client })

        fun open(uri: String, text: String, version: Int = 1) {
            coordinator.onDidOpen(TextDocumentItem(uri, "xdl", version, text))
        }

        fun change(uri: String, text: String, version: Int) {
            coordinator.onDidChange(uri, version, text)
        }

        fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }
    }

    fun uriOf(f: File): String = f.toPath().toUri().toString()

    /** A settings host with a `[default]` slot, and a root for the build scripts of the projects. */
    val schema = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        root JavaLibrary {
          javaLib {
            name: String
          }
        }
    """.trimIndent() + "\n"

    fun buildManifest(rootDir: File, schemaFile: File) = ContextManifest(
        id = "build:root", displayName = "build:root", kind = "buildScripts",
        selectors = listOf(FileSelector.ConfigScripts(rootDir.toPath())),
        members = listOf(MemberRef(uriOf(schemaFile), readOnly = false)),
        // The settings file is the declared defaults host, the only file whose edit warns.
        defaultsHosts = listOf(DefaultsHost(rootDir.toPath(), "settings.gradle.xdl")),
    )

    /** A manifest-backed workspace with a schema and an empty settings file on disk, none of them open. */
    fun manifestFixture(): Triple<Fixture, File, File> {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val schemaFile = File(ws, "schemas/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
        val settings = File(ws, "settings.gradle.xdl").apply { writeText("") }
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
        fx.awaitIdle()
        return Triple(fx, ws, settings)
    }

    test("with the option, each edit of a declared defaults host sends the notification, and no warning") {
        val (fx, ws, settings) = manifestFixture()
        fx.coordinator.setSyncMayBeStaleNotification(true)
        fx.open(uriOf(settings), "")
        fx.awaitIdle()
        fx.client.notifications shouldHaveSize 0

        fx.change(uriOf(settings), "settings {\n  defaults [\n  ]\n}\n", 2)
        fx.awaitIdle()
        fx.change(uriOf(settings), "settings {\n  defaults [\n  ]\n}\n\n", 3)
        fx.awaitIdle()

        fx.client.warnings shouldHaveSize 0
        fx.client.notifications shouldHaveSize 2
        val (method, params) = fx.client.notifications.first()
        method shouldBe SyncStaleness.SYNC_MAY_BE_STALE
        (params as SyncMayBeStaleParams).reason shouldBe SyncStaleness.HOST_EDITED
        params.root shouldBe ws.toPath().toString()
        params.uri shouldBe uriOf(settings)
        params.plugins shouldBe null
        params.onDisk shouldBe false
        fx.client.notifications.map { (it.second as SyncMayBeStaleParams).first } shouldBe listOf(true, false)
        params.message shouldContain "changed after the last sync"
    }

    test("with the option, each save of a declared defaults host sends the notification, as on disk") {
        val (fx, _, settings) = manifestFixture()
        fx.coordinator.setSyncMayBeStaleNotification(true)
        fx.open(uriOf(settings), "")
        fx.awaitIdle()
        fx.change(uriOf(settings), "settings {\n  defaults [\n  ]\n}\n", 2)
        fx.awaitIdle()

        fx.coordinator.onDidSave(uriOf(settings))
        fx.awaitIdle()
        // A save with no edit before it, such as the first save after a manifest load.
        fx.coordinator.onDidSave(uriOf(settings))
        fx.awaitIdle()

        fx.client.notifications.map { (it.second as SyncMayBeStaleParams).onDisk } shouldBe listOf(false, true, true)
        fx.client.warnings shouldHaveSize 0
    }

    test("with the option, each disk change of a closed declared defaults host sends the notification") {
        val (fx, _, settings) = manifestFixture()
        fx.coordinator.setSyncMayBeStaleNotification(true)
        repeat(2) {
            settings.writeText("settings {\n  defaults [\n  ]\n}\n" + "\n".repeat(it))
            fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(settings), FileChangeType.Changed)))
            fx.awaitIdle()
        }

        fx.client.notifications.map { (it.second as SyncMayBeStaleParams).onDisk } shouldBe listOf(true, true)
    }

    test("without the option, a save of a declared defaults host shows no further warning") {
        val (fx, _, settings) = manifestFixture()
        fx.open(uriOf(settings), "")
        fx.awaitIdle()
        fx.change(uriOf(settings), "settings {\n  defaults [\n  ]\n}\n", 2)
        fx.awaitIdle()

        fx.coordinator.onDidSave(uriOf(settings))
        fx.awaitIdle()

        fx.client.warnings shouldHaveSize 1
    }

    test("didChange of an open declared-defaults-host warns exactly once, even after several edits") {
        val (fx, _, settings) = manifestFixture()
        fx.open(uriOf(settings), "")
        fx.awaitIdle()
        // An open with no edit does not warn.
        fx.client.warnings shouldHaveSize 0

        fx.change(uriOf(settings), "settings {\n  defaults [\n  ]\n}\n", 2)
        fx.awaitIdle()
        fx.change(uriOf(settings), "settings {\n  defaults [\n  ]\n}\n\n", 3)
        fx.awaitIdle()
        fx.change(uriOf(settings), "settings {\n  defaults [\n  ]\n}\n\n\n", 4)
        fx.awaitIdle()

        fx.client.warnings shouldHaveSize 1
        fx.client.warnings.first() shouldContain "changed after the last sync"
        fx.client.warnings.first() shouldContain "xdl-gradle-sync sync"
        fx.client.warnings.first() shouldContain settings.parentFile.toPath().toString()
    }

    test("a manifest re-commit resets the sticky flag: a further edit warns again") {
        val (fx, ws, settings) = manifestFixture()
        val schemaFile = File(ws, "schemas/s.xdls")
        fx.open(uriOf(settings), "")
        fx.awaitIdle()

        fx.change(uriOf(settings), "settings {\n  defaults [\n  ]\n}\n", 2)
        fx.awaitIdle()
        fx.client.warnings shouldHaveSize 1

        // A sync run again commits the same manifest. Every load clears the warn-once set
        // (`CoordinatorCaches.clearWarnedGenerations`).
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
        fx.awaitIdle()
        fx.client.warnings shouldHaveSize 1 // the commit itself does not warn

        fx.change(uriOf(settings), "settings {\n  defaults [\n  ]\n}\n\n", 3)
        fx.awaitIdle()

        fx.client.warnings shouldHaveSize 2
    }

    test("editing a non-host config in the same manifest-backed context never warns") {
        val (fx, ws, _) = manifestFixture()
        val sub = File(ws, "sub").apply { mkdirs() }
        val buildScript = File(sub, "build.gradle.xdl")
        fx.open(uriOf(buildScript), "javaLib {\n  name \"a\"\n}\n")
        fx.awaitIdle()

        fx.change(uriOf(buildScript), "javaLib {\n  name \"b\"\n}\n", 2)
        fx.awaitIdle()
        fx.change(uriOf(buildScript), "javaLib {\n  name \"c\"\n}\n", 3)
        fx.awaitIdle()

        fx.client.warnings shouldHaveSize 0
    }

    test("editing a declared-defaults-host-named file with no manifest (fallback context) never warns") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        // With no manifest, the settings file is in the fallback context, which has no declared defaults host.
        val settings = File(ws, "settings.gradle.xdl")
        fx.open(uriOf(settings), "")
        fx.awaitIdle()

        fx.change(uriOf(settings), "anything\n", 2)
        fx.awaitIdle()
        fx.change(uriOf(settings), "anything else\n", 3)
        fx.awaitIdle()

        fx.client.warnings shouldHaveSize 0
    }

    test("a manifest re-commit re-reads a CHANGED closed member from disk (stale-source fix)") {
        // The member is pooled only by the commit, with no folder scan, as a member of an included build outside
        // the workspace folders is. Only a manifest load reads such a member again.
        val (fx, ws, _) = manifestFixture()
        val schemaFile = File(ws, "schemas/s.xdls")
        val member = uriOf(schemaFile)
        fun registry() = fx.contexts.all().first { it.id == "build:root" }.universe.registry

        registry().resolveRoot("widget") shouldBe null
        val rev0 = fx.pool.revisionOf(member)

        // The schema changes on disk, and a sync commits the same manifest again.
        schemaFile.writeText(schema + "root Widget {\n  widget {\n    size: Int\n  }\n}\n")
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
        fx.awaitIdle()

        fx.pool.revisionOf(member) shouldBe rev0 + 1
        registry().resolveRoot("widget").shouldNotBeNull()
    }

    test("a manifest re-commit does NOT bump an UNCHANGED member's revision (no spurious rebuild)") {
        val (fx, ws, _) = manifestFixture()
        val member = uriOf(File(ws, "schemas/s.xdls"))
        val rev0 = fx.pool.revisionOf(member)

        // The same manifest again, over a schema that did not change on disk.
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, File(ws, "schemas/s.xdls"))))
        fx.awaitIdle()

        fx.pool.revisionOf(member) shouldBe rev0
    }

    test("a watched-file (disk) change of a non-open declared-defaults-host warns") {
        val (fx, _, settings) = manifestFixture()
        // The host is not open. It changes on disk, as a checkout or another editor changes it.
        settings.writeText("settings {\n  defaults [\n  ]\n}\n")

        fx.coordinator.onDidChangeWatchedFiles(
            listOf(FileEvent(uriOf(settings), FileChangeType.Changed)),
        )
        fx.awaitIdle()

        fx.client.warnings shouldHaveSize 1
        fx.client.warnings.first() shouldContain "changed after the last sync"
    }
})
