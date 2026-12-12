package xdl.lsp

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import com.google.gson.JsonParser
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification
import xdl.json.Json
import xdl.lsp.extension.ExtensionContext
import xdl.lsp.extension.ExtensionFailure
import xdl.lsp.extension.ExtensionPayloads
import xdl.lsp.extension.ServerExtension
import xdl.lsp.extension.ValueCompletion
import xdl.lsp.extension.WriterView
import xdl.lsp.support.InProcessClient
import xdl.lsp.support.ServerFixture
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * The extension point of the server ([ServerExtension]), with test extensions that the spec drives through the
 * coordinator fixture (`fixtureWithSchema`) and through [ServerFixture]. It checks that:
 *
 * - an extension's commands are advertised only while it is present, and are answered on the writer after
 *   the queued work;
 * - an extension reads documents through [WriterView], and is told of re-evaluations;
 * - an extension adds its items to a completion at a value position;
 * - an extension reads its options and sends its notifications through [ExtensionContext];
 * - the server announces the features of its extensions, and fails at its start on two versions of one feature
 *   (`docs/specs/language-server.md` §7).
 */
class ServerExtensionSpec : FunSpec({

    /**
     * A test extension. It answers `test.echo <uri>` with the document's text as the server holds it, and
     * records the threads of its calls, its re-evaluations and its context.
     */
    class EchoExtension : ServerExtension {
        override val commands = listOf(ECHO)
        val threads = CopyOnWriteArrayList<String>()
        val reevaluated = CopyOnWriteArrayList<String>()
        @Volatile var context: ExtensionContext? = null

        override fun initialize(context: ExtensionContext) {
            this.context = context
        }

        override fun execute(command: String, arguments: List<Any?>, server: WriterView): Any? {
            threads += Thread.currentThread().name
            val uri = ExtensionPayloads.string(arguments.singleOrNull()) ?: ExtensionFailure.missingArgument("document uri")
            val doc = server.config(uri) ?: ExtensionFailure.noEffectiveDefinition()
            val evaluation = doc.prepare().evaluate()
            return ExtensionPayloads.export(
                "text" to Json.Str(doc.text),
                "sha" to Json.Str(doc.textSha),
                "root" to evaluation?.definition?.blockName?.let { Json.Str(it) },
            )
        }

        override fun onReevaluated(uri: String) {
            reevaluated += uri
            context?.takeIf { it.booleanOption("echoNotifications") }?.notify(PING, mapOf("uri" to uri))
        }
    }

    val schema = """
        root App {
          app {
            port: Int = 8080
          }
        }
    """.trimIndent() + "\n"
    val widened = schema.replace("port: Int = 8080\n", "port: Int = 8080\n    name: String = \"x\"\n")

    test("no server extension is on :xdl-lsp's own classpath") {
        ServerExtension.discover().shouldBeEmpty()
    }

    test("an extension's command is advertised while it is present, and only then") {
        fun advertised(extensions: List<ServerExtension>): List<String> {
            val server = XdlLanguageServer(onExit = {}, extensions = extensions)
            try {
                return server.initialize(InitializeParams()).get(10, TimeUnit.SECONDS).capabilities.executeCommandProvider.commands
            } finally {
                server.shutdownExecutors()
            }
        }
        advertised(emptyList()) shouldNotContain ECHO
        advertised(listOf(EchoExtension())) shouldContainAll Capabilities.BUILT_IN_COMMANDS + ECHO
    }

    fun announced(extensions: List<ServerExtension>): Any? {
        val server = XdlLanguageServer(onExit = {}, extensions = extensions)
        try {
            return server.initialize(InitializeParams()).get(10, TimeUnit.SECONDS).capabilities.experimental
        } finally {
            server.shutdownExecutors()
        }
    }

    test("a server with no extension announces no feature") {
        announced(emptyList()) shouldBe JsonParser.parseString("""{"xdl": {"features": {}}}""")
    }

    test("the server announces the features of its extensions, each once, with its version") {
        val planner = Announcing(mapOf("editPlanner" to 1))
        val both = OtherAnnouncing(mapOf("classRef" to 2, "editPlanner" to 1))
        announced(listOf(planner)) shouldBe JsonParser.parseString("""{"xdl": {"features": {"editPlanner": 1}}}""")
        announced(listOf(planner, both)) shouldBe
            JsonParser.parseString("""{"xdl": {"features": {"classRef": 2, "editPlanner": 1}}}""")
    }

    test("two extensions that announce one feature at two versions fail the start of the server, naming both") {
        val error = shouldThrow<IllegalArgumentException> {
            XdlLanguageServer(onExit = {}, extensions = listOf(Announcing(mapOf("editPlanner" to 1)), OtherAnnouncing(mapOf("editPlanner" to 2))))
        }
        error.message shouldContain Announcing::class.java.name
        error.message shouldContain OtherAnnouncing::class.java.name
        error.message shouldContain "'editPlanner' at versions 1 and 2"
    }

    test("the announcement reaches a client over LSP as the object under experimental") {
        val server = autoClose(ServerFixture(extensions = listOf(Announcing(mapOf("editPlanner" to 1)))))
        val result = server.serverProxy.initialize(InitializeParams()).get(10, TimeUnit.SECONDS)
        result.capabilities.experimental shouldBe JsonParser.parseString("""{"xdl": {"features": {"editPlanner": 1}}}""")
    }

    test("a command is answered on the writer, from the text sent before it") {
        val extension = EchoExtension()
        val (fx, ws) = fixtureWithSchema(schema, withDefaultsHost = false, extensions = listOf(extension))
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "app {\n}\n")
        // No wait between the open and the command, so the answer shows that the command waits for the open.
        val answer = XdlWorkspaceService(fx.coordinator).executeCommand(ExecuteCommandParams(ECHO, listOf(uri))).get() as String

        val json = Json.parse(answer) as Json.Obj
        json["format"]?.intOrNull() shouldBe ExplainCommands.EXPORT_FORMAT
        json["text"]?.stringOrNull() shouldBe "app {\n}\n"
        json["sha"]?.stringOrNull() shouldBe EffectiveViewSidecarCodec.sha256("app {\n}\n")
        json["root"]?.stringOrNull() shouldBe "app"
        extension.threads shouldBe listOf("xdl-lsp-writer")
    }

    test("an extension's failure fails the request with its error") {
        val (fx, ws) = fixtureWithSchema(schema, withDefaultsHost = false, extensions = listOf(EchoExtension()))
        val service = XdlWorkspaceService(fx.coordinator)
        val missing = shouldThrow<ExecutionException> { service.executeCommand(ExecuteCommandParams(ECHO, emptyList())).get() }
        (missing.cause as ResponseErrorException).responseError.code shouldBe ResponseErrorCode.InvalidParams.value
        val schemaUri = uriOf(File(ws, "schemas/s.xdls"))
        val notConfig = shouldThrow<ExecutionException> { service.executeCommand(ExecuteCommandParams(ECHO, listOf(schemaUri))).get() }
        (notConfig.cause as ResponseErrorException).responseError.code shouldBe ResponseErrorCode.RequestFailed.value
    }

    test("an extension hears that an open config was evaluated again, and not of the config's own edit") {
        val extension = EchoExtension()
        val (fx, ws) = fixtureWithSchema(schema, withDefaultsHost = false, extensions = listOf(extension))
        val app = uriOf(File(ws, "app.gradle.xdl"))
        val schemaUri = uriOf(File(ws, "schemas/s.xdls"))
        fx.open(app, "app {\n}\n")
        fx.openSchema(schemaUri, schema)
        fx.awaitIdle()
        extension.reevaluated.clear()

        fx.change(app, "app {\n  port 1\n}\n", version = 2)
        fx.awaitIdle()
        extension.reevaluated.shouldBeEmpty()

        fx.change(schemaUri, widened, version = 2)
        fx.awaitIdle()
        extension.reevaluated shouldContain app
    }

    test("an extension adds its own items at a value position, read off the slot the server reads") {
        val seen = CopyOnWriteArrayList<ValueCompletion>()
        val completing = object : ServerExtension {
            override val commands = emptyList<String>()
            override fun execute(command: String, arguments: List<Any?>, server: WriterView): Any? = null
            override fun completeValue(position: ValueCompletion): List<CompletionItem> {
                seen += position
                return listOf(CompletionItem("from-extension"))
            }
        }
        val tagged = schema.replace("port: Int = 8080\n", "port: Int = 8080\n    tags: [Symbol]?\n")
        val (fx, ws) = fixtureWithSchema(tagged, withDefaultsHost = false, extensions = listOf(completing))
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        val text = "app {\n  tags [:a.b, :c.d]\n  port \n}\n"
        fx.open(uri, text)
        val service = XdlTextDocumentService(fx.coordinator)
        fun labelsAt(line: Int, character: Int): List<String> =
            service.completion(CompletionParams(TextDocumentIdentifier(uri), Position(line, character))).get().left.map { it.label }

        labelsAt(2, 7) shouldContain "from-extension"
        seen.single().let {
            it.uri shouldBe uri
            it.property.name shouldBe "port"
            it.type.toString() shouldContain "Int"
            it.symbolRange shouldBe null
        }
        seen.clear()

        // A cursor inside a symbol literal of a list. The extension is given the element type and the literal
        // typed so far.
        labelsAt(1, 17) shouldContain "from-extension"
        seen.single().let {
            it.property.name shouldBe "tags"
            it.type.toString() shouldContain "Symbol"
            it.symbolRange shouldBe Range(Position(1, 14), Position(1, 17))
        }
        seen.clear()

        // A cursor at a property name, which is not a value position. The extension is not asked.
        labelsAt(2, 2) shouldNotContain "from-extension"
        seen.shouldBeEmpty()
    }

    test("without an extension a ClassRef slot completes as any symbol: the plain server knows no class names") {
        // A `ClassRef` slot on the plain server, which carries no extension. No item at the slot carries
        // `data`.
        val bootstrap = "type ClassRef = Symbol\n\nclosed root PluginDescriptor {\n  plugin {\n    implementationClass: ClassRef?\n  }\n}\n"
        ServerExtension.discover().shouldBeEmpty()
        val (fx, ws) = fixtureWithSchema(schema, withDefaultsHost = false, bootstrap = bootstrap)
        val uri = uriOf(File(ws, "p.gradle.xdl"))
        fx.open(uri, "plugin {\n  implementationClass :a.\n}\n")
        val items = XdlTextDocumentService(fx.coordinator)
            .completion(CompletionParams(TextDocumentIdentifier(uri), Position(1, 25))).get().left
        items.filter { it.data != null }.shouldBeEmpty()
    }

    test("two extensions may not declare one command, nor a command of the server's own") {
        shouldThrow<IllegalArgumentException> { ServerExtensions(listOf(EchoExtension(), EchoExtension())) }
            .message shouldContain ECHO
        val clash = object : ServerExtension {
            override val commands = listOf(ExplainCommands.EFFECTIVE_JSON)
            override fun execute(command: String, arguments: List<Any?>, server: WriterView): Any? = null
        }
        shouldThrow<IllegalArgumentException> { ServerExtensions(listOf(clash)) }.message shouldContain "server's own"
    }

    test("an extension reads its initialization options, and its notification reaches the client over LSP") {
        val extension = EchoExtension()
        val client = PingClient()
        val server = autoClose(ServerFixture(client = client, extensions = listOf(extension)))
        val ws = kotlin.io.path.createTempDirectory("server-extension").toFile().realpathed()
        val schemaFile = File(ws, "s.xdls").apply { writeText(schema) }
        val app = uriOf(File(ws, "app.gradle.xdl"))
        server.serverProxy.initialize(
            InitializeParams().apply {
                initializationOptions = mapOf("echoNotifications" to true, "nested" to mapOf("n" to 2))
                workspaceFolders = listOf(org.eclipse.lsp4j.WorkspaceFolder(uriOf(ws), "ws"))
            },
        ).get(10, TimeUnit.SECONDS)
        server.serverProxy.initialized(InitializedParams())
        // The options are sent over the wire as gson objects, and the extension reads plain values.
        extension.context!!.option("nested") shouldBe mapOf("n" to 2L)
        extension.context!!.option("absent") shouldBe null
        server.serverProxy.textDocumentService.didOpen(DidOpenTextDocumentParams(TextDocumentItem(app, "xdl", 1, "app {\n}\n")))
        server.serverProxy.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uriOf(schemaFile), "xdls", 1, schema)),
        )
        server.awaitIdle()

        server.serverProxy.textDocumentService.didChange(
            org.eclipse.lsp4j.DidChangeTextDocumentParams(
                org.eclipse.lsp4j.VersionedTextDocumentIdentifier(uriOf(schemaFile), 2),
                listOf(org.eclipse.lsp4j.TextDocumentContentChangeEvent(widened)),
            ),
        )
        server.awaitIdle()

        val deadline = System.currentTimeMillis() + 5_000
        while (app !in client.pings && System.currentTimeMillis() < deadline) Thread.sleep(10)
        client.pings shouldContain app
    }
}) {
    /** A client that records the `test/ping` notification of `EchoExtension`. */
    class PingClient : InProcessClient() {
        val pings = CopyOnWriteArrayList<String>()

        @JsonNotification(PING)
        fun ping(params: com.google.gson.JsonObject) {
            pings += params.get("uri").asString
        }
    }

    class Announcing(override val features: Map<String, Int>) : ServerExtension {
        override val commands = emptyList<String>()
        override fun execute(command: String, arguments: List<Any?>, server: WriterView): Any? = null
    }

    /**
     * A second [Announcing], of a class of its own, since the failure on two versions of one feature names each
     * extension by its class ([ServerExtensions.features]).
     */
    class OtherAnnouncing(override val features: Map<String, Int>) : ServerExtension {
        override val commands = emptyList<String>()
        override fun execute(command: String, arguments: List<Any?>, server: WriterView): Any? = null
    }

    private companion object {
        const val ECHO = "test.echo"
        const val PING = "test/ping"
    }
}
