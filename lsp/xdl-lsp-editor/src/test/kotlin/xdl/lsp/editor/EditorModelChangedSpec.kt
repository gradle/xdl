package xdl.lsp.editor

import com.google.gson.JsonObject
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceFolder
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification
import xdl.lsp.planner.PlannerCommands
import xdl.lsp.support.ExtensionFixture
import xdl.lsp.support.ExtensionFixture.Companion.uriOf
import xdl.lsp.support.InProcessClient
import xdl.lsp.support.ServerFixture
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * The notification [EditorCommands.EDITOR_MODEL_CHANGED] (`docs/specs/visual-editor-model.md` §12). The tests assert
 * when the server sends it and to which client, and that a model the client asks for in response is the new one. They
 * also assert the feature that the extension announces (`docs/specs/language-server.md` §7.3). [fixture] runs the
 * extension in the coordinator, in process, and [ServerFixture] runs it in the server over LSP.
 */
class EditorModelChangedSpec : FunSpec({

    val schema = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        root App {
          app {
            port: Int = 8080
          }
        }
    """.trimIndent() + "\n"

    /** [schema] with one property more on `app`. */
    val widened = schema.replace("port: Int = 8080\n", "port: Int = 8080\n    name: String = \"x\"\n")

    fun notifyingFixture(
        enabled: Boolean = true,
        onNotification: ((String, Any?) -> Unit)? = null,
    ): Pair<ExtensionFixture, File> {
        val (fx, ws) = fixture(schema, onNotification = onNotification)
        fx.initialize(mapOf(EditorCommands.EDITOR_MODEL_CHANGED_OPTION to enabled))
        return fx to ws
    }

    test("an edit to a schema notifies the open configs of its universe, once their model is the new one") {
        lateinit var fx: ExtensionFixture
        // The property names of the model that the test fetches in response to each notification, as a client does.
        // The fetch runs on the thread that sends the notification.
        val modelsAfter = CopyOnWriteArrayList<List<String>>()
        val (f, ws) = notifyingFixture { _, params ->
            modelsAfter += fx.editorModel((params as EditorModelChangedParams).uri).root!!.children.map { it.name }
        }
        fx = f
        val app = uriOf(File(ws, "app.gradle.xdl"))
        val other = uriOf(File(ws, "other.gradle.xdl"))
        val schemaUri = uriOf(File(ws, "schemas/s.xdls"))
        fx.open(app, "app {\n}\n")
        fx.open(other, "app {\n  port 1\n}\n")
        fx.openSchema(schemaUri, schema)
        fx.awaitIdle()
        fx.notifications.clear()
        modelsAfter.clear()

        fx.change(schemaUri, widened, version = 2)
        fx.awaitIdle()

        fx.editorModelChanges().toSet() shouldBe setOf(app, other)
        withClue("each notification was sent once the model was built from the new schema") {
            modelsAfter.forEach { it shouldContain "name" }
        }
        fx.editorModel(app).root!!.children.map { it.name } shouldContain "name"
    }

    test("a manifest commit that changes the universe of a config notifies it") {
        val (fx, ws) = notifyingFixture()
        val app = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(app, "app {\n}\n")
        fx.awaitIdle()
        fx.notifications.clear()

        val widenedFile = File(ws, "other/s.xdls").apply { parentFile.mkdirs(); writeText(widened) }
        fx.commitBuildManifest(ws, widenedFile)

        fx.editorModelChanges() shouldContain app
        fx.editorModel(app).root!!.children.map { it.name } shouldContain "name"
    }

    test("a client that did not ask for it is not notified") {
        val (fx, ws) = notifyingFixture(enabled = false)
        val app = uriOf(File(ws, "app.gradle.xdl"))
        val schemaUri = uriOf(File(ws, "schemas/s.xdls"))
        fx.open(app, "app {\n}\n")
        fx.openSchema(schemaUri, schema)
        fx.awaitIdle()

        fx.change(schemaUri, widened, version = 2)
        fx.awaitIdle()

        fx.editorModelChanges().shouldBeEmpty()
    }

    test("a config's own edit notifies nothing: the client sees that edit") {
        val (fx, ws) = notifyingFixture()
        val app = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(app, "app {\n}\n")
        fx.awaitIdle()

        fx.change(app, "app {\n  port 1\n}\n", version = 2)
        fx.awaitIdle()

        fx.editorModelChanges().shouldBeEmpty()
    }

    test("an edit to a defaults host notifies the configs it reaches, not the host") {
        val (fx, ws) = notifyingFixture()
        val settings = uriOf(File(ws, "settings.gradle.xdl"))
        val app = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settings, "settings {\n}\n")
        fx.open(app, "app {\n}\n")
        fx.awaitIdle()
        fx.notifications.clear()

        fx.change(settings, "settings {\n  defaults [\n    app { port 7070 }\n  ]\n}\n", version = 2)
        fx.awaitIdle()

        fx.editorModelChanges() shouldContain app
        fx.editorModelChanges() shouldNotContain settings
        fx.editorModel(app).root!!.children.single { it.name == "port" }.value shouldBe "7070"
    }

    test("the extension announces its notification, alone and beside the planner, which a client reads over LSP") {
        val alone = autoClose(ExtensionFixture.withSchema(tempdir(), schema, listOf(EditorServerExtension())).first)
        alone.features shouldBe mapOf("editorModelChanged" to 1)

        // By default, the fixture runs the extensions on the classpath, the planner's and this module's.
        val server = autoClose(ServerFixture())
        val result = server.serverProxy.initialize(InitializeParams()).get(10, TimeUnit.SECONDS)
        val features = (result.capabilities.experimental as JsonObject).getAsJsonObject("xdl").getAsJsonObject("features")
        features.entrySet().associate { (name, version) -> name to version.asInt } shouldBe
            mapOf("editPlanner" to 1, "editorModelChanged" to 1)
    }

    test("the extension is found on the classpath, reads its option, and its notification reaches the client over LSP") {
        val client = EditorClient()
        // By default, the fixture runs the extensions on the classpath, this module's among them through its service
        // file.
        val server = autoClose(ServerFixture(client = client))
        val ws = tempdir().toPath().toRealPath().toFile()
        val schemaFile = File(ws, "s.xdls").apply { writeText(schema) }
        val app = uriOf(File(ws, "app.gradle.xdl"))
        val result = server.serverProxy.initialize(
            InitializeParams().apply {
                initializationOptions = mapOf(EditorCommands.EDITOR_MODEL_CHANGED_OPTION to true)
                workspaceFolders = listOf(WorkspaceFolder(uriOf(ws), "ws"))
            },
        ).get(10, TimeUnit.SECONDS)
        result.capabilities.executeCommandProvider.commands shouldContain PlannerCommands.EDITOR_MODEL
        result.capabilities.executeCommandProvider.commands shouldContain PlannerCommands.PLAN_EDIT
        server.serverProxy.initialized(InitializedParams())
        server.serverProxy.textDocumentService.didOpen(DidOpenTextDocumentParams(TextDocumentItem(app, "xdl", 1, "app {\n}\n")))
        server.serverProxy.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uriOf(schemaFile), "xdls", 1, schema)),
        )
        server.awaitIdle()

        server.serverProxy.textDocumentService.didChange(
            DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier(uriOf(schemaFile), 2),
                listOf(TextDocumentContentChangeEvent(widened)),
            ),
        )
        server.awaitIdle()

        val deadline = System.currentTimeMillis() + 5_000
        while (app !in client.editorModelChanges && System.currentTimeMillis() < deadline) Thread.sleep(10)
        client.editorModelChanges shouldContain app
    }
}) {
    /**
     * A client that handles [EditorCommands.EDITOR_MODEL_CHANGED], as `docs/specs/visual-editor-model.md` §12 requires
     * of a client that sets the option.
     */
    class EditorClient : InProcessClient() {
        val editorModelChanges = CopyOnWriteArrayList<String>()

        @JsonNotification(EditorCommands.EDITOR_MODEL_CHANGED)
        fun editorModelChanged(params: EditorModelChangedParams) {
            editorModelChanges += params.uri
        }
    }
}
