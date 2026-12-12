package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentDiagnosticParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceFolder
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.RecordingClient
import xdl.lsp.support.WebAppFixture
import xdl.lsp.support.buildManifest
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The work of a connection to a warm socket server ([ServerEnvironment.Socket]). Each connection runs `initialize`
 * again, which scans the workspace, reads each schema and commits the manifest again. The server registers no file
 * watcher, so this is how an edit on disk between two connections reaches it. With nothing changed, a connection
 * rebuilds no universe, publishes no diagnostics of a schema, and evaluates its document once, in the pull
 * ([ServerEnvironment.pullOwnsEvaluation]).
 *
 * The tests read the counters of [XdlLanguageServer] and the publishes of a [RecordingClient], not times. The tests
 * of a change on disk between two connections check what a server that skipped the work of a connection would not
 * read.
 */
class SocketWarmReconnectSpec : FunSpec({

    fun uri(file: File): String = file.toPath().toUri().toString()

    /**
     * One connection to the warm server ([XdlLanguageServer.openConnection]), in process, in the order of a validation
     * client: `initialize`, then `didOpen` and a pull per document, then `didClose`. In process, the assertions read
     * the work done and not the time. [SocketServerConnectionScopeSpec] checks a connection over a socket.
     */
    class Session(private val server: XdlLanguageServer, workspace: File) : AutoCloseable {
        private val connection = server.openConnection()
        private val opened = mutableListOf<String>()

        init {
            connection.initialize(
                InitializeParams().apply {
                    // No `processId`, as a validation client sends none (see `SocketServer`).
                    workspaceFolders = listOf(WorkspaceFolder(workspace.toPath().toUri().toString(), "ws"))
                }
            ).get()
            connection.initialized(InitializedParams())
        }

        /** The diagnostics of [file] after its `didOpen`, by a pull. The document stays open until [close]. */
        fun validate(file: File): List<Diagnostic> {
            val docUri = file.toPath().toUri().toString()
            val languageId = if (file.name.endsWith(".xdls")) "xdls" else "xdl"
            connection.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(docUri, languageId, 1, file.readText()))
            )
            opened += docUri
            return connection.textDocumentService
                .diagnostic(DocumentDiagnosticParams(TextDocumentIdentifier(docUri)))
                .get()
                .relatedFullDocumentDiagnosticReport.items
        }

        override fun close() {
            opened.forEach {
                connection.textDocumentService.didClose(DidCloseTextDocumentParams(TextDocumentIdentifier(it)))
            }
            connection.closeOpenDocuments()
            check(server.awaitIdle()) { "server did not settle after the connection ended" }
        }
    }

    fun warmServer(client: RecordingClient): XdlLanguageServer =
        XdlLanguageServer(environment = ServerEnvironment.Socket).also { it.connect(client) }

    test("a steady-state reconnect rebuilds nothing, publishes nothing, and evaluates once") {
        val ws = WebAppFixture.writeWorkspace(tempdir())
        val config = File(ws, "good.xdl")
        val client = RecordingClient()
        val server = warmServer(client)
        try {
            // The first connection scans, builds and publishes.
            Session(server, ws).use { it.validate(config).shouldBeEmpty() }

            val rebuilds = server.rebuildBatchCount()
            val evaluations = server.xdlEvalCount()
            client.published.clear()

            // The second connection, with the same workspace and the same document.
            Session(server, ws).use { session ->
                session.validate(config).shouldBeEmpty()
                // The evaluation of the pull fills the cache that the other requests of the connection read.
                server.cachedEffectiveDefinitionFor(uri(config)).shouldNotBeNull()
            }

            server.rebuildBatchCount() shouldBe rebuilds       // no change, so no rebuild
            server.xdlEvalCount() shouldBe evaluations + 1     // the pull's evaluation, and no push evaluation

            // The only publish of the connection is the clear at the configuration's `didClose`.
            client.published.keys.filter { it.endsWith(".xdls") }.shouldBeEmpty()
            client.published.values.sumOf { it.size } shouldBe 1
            client.published.getValue(uri(config)).single().shouldBeEmpty()
        } finally {
            server.shutdownExecutors()
        }
    }

    test("a schema edited on disk BETWEEN connections is seen by the next validation") {
        val ws = WebAppFixture.writeWorkspace(tempdir())
        val schema = File(ws, "schema.xdls")
        val config = File(ws, "good.xdl")
        val client = RecordingClient()
        val server = warmServer(client)
        try {
            Session(server, ws).use { it.validate(config).shouldBeEmpty() }

            val rebuilds = server.rebuildBatchCount()
            // An edit on disk between two connections, which no watcher, open buffer or sync reports to the server.
            schema.writeText(WebAppFixture.schema.replace("javaVersion: Int", "javaVersion: String"))

            Session(server, ws).use { session ->
                val items = session.validate(config)
                items.shouldNotBeEmpty()
                items.joinToString("\n") { it.message.left ?: "" } shouldContain "type mismatch"
            }
            // One rebuild batch for the change.
            server.rebuildBatchCount() shouldBe rebuilds + 1
        } finally {
            server.shutdownExecutors()
        }
    }

    context("a schema gone from disk BETWEEN connections is gone for the next validation") {
        // Only the scan of the next connection reads the change.
        val declaring = "root Moved {\n  moved {\n    n: Int?\n  }\n}\n"

        fun workspace(): Pair<File, File> {
            val ws = tempdir().realpathed()
            File(ws, "old.xdls").writeText(declaring)
            return ws to File(ws, "app.xdl").apply { writeText("moved {\n}\n") }
        }

        test("deleted") {
            val (ws, config) = workspace()
            val server = warmServer(RecordingClient())
            try {
                Session(server, ws).use { it.validate(config).shouldBeEmpty() }

                File(ws, "old.xdls").delete() shouldBe true

                Session(server, ws).use { session ->
                    session.validate(config).joinToString("\n") { it.message.left ?: "" } shouldContain "'moved' is not a valid root"
                }
            } finally {
                server.shutdownExecutors()
            }
        }

        test("its declaration moved to another file") {
            val (ws, config) = workspace()
            val server = warmServer(RecordingClient())
            try {
                Session(server, ws).use { it.validate(config).shouldBeEmpty() }

                File(ws, "new.xdls").writeText(declaring)
                File(ws, "old.xdls").delete() shouldBe true

                Session(server, ws).use { it.validate(config).shouldBeEmpty() }
            } finally {
                server.shutdownExecutors()
            }
        }
    }

    test("a schema a manifest declares, deleted on disk, leaves the pool at the next load") {
        // A member outside every workspace folder, as in an included build, which no scan covers. Only the next
        // commit of the manifest reads that it is gone.
        val ws = tempdir().realpathed()
        val fx = autoClose(CoordinatorFixture())
        val schemaFile = File(tempdir().realpathed(), "schemas/s.xdls").apply {
            parentFile.mkdirs()
            writeText("root T {\n  t {\n    x: Int?\n  }\n}\n")
        }
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
        fx.awaitIdle()
        fx.pool.contains(uriOf(schemaFile)) shouldBe true

        schemaFile.delete() shouldBe true
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
        fx.awaitIdle()

        fx.pool.contains(uriOf(schemaFile)) shouldBe false
    }

    test("re-committing an identical manifest rebuilds nothing, but a moved member still does") {
        // Each connection reads the manifest and commits it again; see `Coordinator.commitManifests`.
        val ws = tempdir().realpathed()
        val fx = CoordinatorFixture()
        val schemaFile = File(ws, "schemas/s.xdls").apply {
            parentFile.mkdirs()
            writeText("root T {\n  t {\n    x: Int\n  }\n}\n")
        }
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
        fx.awaitIdle()
        val rebuilds = fx.coordinator.rebuildBatchCount

        // A new manifest list, equal to the first, as a connection reads it again from disk.
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
        fx.awaitIdle()
        fx.coordinator.rebuildBatchCount shouldBe rebuilds

        // A change of the member on disk, under an equal manifest.
        schemaFile.writeText("root T {\n  t {\n    x: Int\n    y: Int\n  }\n}\n")
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
        fx.awaitIdle()
        fx.coordinator.rebuildBatchCount shouldBe rebuilds + 1

        val configUri = uriOf(File(ws, "build.gradle.xdl"))
        fx.open(configUri, "t {\n  x 1\n  y 2\n}\n")
        fx.awaitIdle()
        // Only the schema read again declares `y`.
        fx.client.latestDiagnostics(configUri).shouldBeEmpty()

        fx.coordinator.shutdown()
    }
})
