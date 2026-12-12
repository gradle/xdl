package xdl.lsp.client

import com.google.gson.JsonParser
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.ServerInfo
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.launch.LSPLauncher
import org.eclipse.lsp4j.services.LanguageServer
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService
import xdl.lsp.support.shortSocketDir
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Path
import java.util.concurrent.CompletableFuture

/**
 * The gates and the failure channel of the client (see `main` in `Main.kt`), and the fix of a skew ([skewFix]). The
 * gates are the format gate of a payload and the gate of `model` and `edit` on the edit planner that the server
 * announces. The test of the fix calls [skewFix], and every other test runs the installed binary with real argument
 * paths. A payload of another format, or an announcement of another planner, cannot come from the real server. The
 * server here is a [StubServer] on the Unix socket the client derives. The argument parse, the reading of the input
 * files, the connection, `didOpen`, `executeCommand` and the exit code are the shipped code. `RoundTripSpec` runs the
 * matching-format case against the real server, which is what fails when the formats of the real pair differ.
 * `StructuredEditSpec` runs the case of the matching planner.
 */
class ExportFormatGateSpec : FunSpec({

    val scratch = mutableListOf<File>()
    afterSpec { scratch.forEach { dir -> dir.walkBottomUp().forEach { runCatching { it.delete() } } } }

    fun newSocketDir(): File = shortSocketDir().also { scratch += it }

    fun workspace(): File = File.createTempFile("xdl-skew-", "").let { it.delete(); it.mkdirs(); it }
        .also { scratch += it; File(it, "a.xdl").writeText("javaLib {\n  name \"app\"\n}\n") }

    fun withStubServer(socket: Path, payload: String, experimental: Any? = null, body: () -> Unit) {
        val listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
            .bind(UnixDomainSocketAddress.of(socket))
        val accepting = Thread({
            runCatching {
                while (true) {
                    val channel = listener.accept()
                    LSPLauncher.createServerLauncher(
                        StubServer(payload, experimental), ChannelStreams.input(channel), ChannelStreams.output(channel),
                    ).startListening()
                }
            }
        }).apply { isDaemon = true; start() }
        try {
            body()
        } finally {
            runCatching { listener.close() }
            accepting.interrupt()
            runCatching { socket.toFile().delete() }
        }
    }

    fun runAgainstStubOn(verb: List<String>, payload: String, experimental: Any? = null): Pair<String, ClientRun> {
        val ws = workspace()
        val socketDir = newSocketDir()
        val socket = SocketPath.forKey(keyOf(ws), socketEnv(socketDir))
        var result: ClientRun? = null
        withStubServer(socket, payload, experimental) {
            result = runClientBinary(verb.map { it.replace(WS, ws.absolutePath) }, socketDir)
        }
        // The install image of this module holds no `xdl-lsp` beside the client (`ServerExecutable`).
        val fix = skewFix(socket, SocketPath.pidFileForKey(keyOf(ws), socketEnv(socketDir)), STUB_INFO, ServerExecutable.bareName())
        return fix to result!!
    }

    fun runAgainstStub(verb: List<String>, payload: String, experimental: Any? = null): ClientRun =
        runAgainstStubOn(verb, payload, experimental).second

    val exportVerb = listOf("effective", "--root", WS, "$WS/a.xdl")
    val listScriptsVerb = listOf("list-scripts", "--root", WS)

    test("a NEWER server's payload is refused: exit 2, direction hint, payload withheld").config(
        enabled = clientBinary != null,
    ) {
        val (fix, run) = runAgainstStubOn(
            exportVerb,
            "{\n  \"format\": 99,\n  \"blockName\": \"fromTheFuture\"\n}\n",
        )

        run.code shouldBe 2
        run.err shouldContain "format"
        run.err shouldContain "newer"
        run.err shouldContain fix
        // See `main` in `Main.kt`.
        run.out shouldNotContain "fromTheFuture"
        run.out.isBlank() shouldBe true
    }

    test("an OLDER server's unmarked payload is refused: exit 2, direction hint").config(
        enabled = clientBinary != null,
    ) {
        val run = runAgainstStub(exportVerb, "{\n  \"blockName\": \"fromThePast\"\n}\n")

        run.code shouldBe 2
        run.err shouldContain "older"
        run.out.isBlank() shouldBe true
    }

    test("an OLDER server's marked payload is refused with the older-server hint").config(
        enabled = clientBinary != null,
    ) {
        val older = Json.EXPORT_FORMAT - 1
        val run = runAgainstStub(exportVerb, "{\n  \"format\": $older,\n  \"blockName\": \"fromThePast\"\n}\n")

        run.code shouldBe 2
        run.err shouldContain "older than this client (it sent format $older)"
        run.out shouldNotContain "fromThePast"
        run.out.isBlank() shouldBe true
    }

    test("the list-scripts branch is gated too").config(enabled = clientBinary != null) {
        // `list-scripts` reaches standard output through a separate branch in `Validator.run` (it takes
        // a `--root`, not a file). A gate on only one branch would leave a verb that a maintainer adds to
        // the other branch ungated.
        val run = runAgainstStub(listScriptsVerb, "[\"settings.gradle.xdl\"]\n")

        run.code shouldBe 2
        run.err shouldContain "older"
        run.out.isBlank() shouldBe true
    }

    test("a server that doesn't implement the command is reported as skew, not as an empty answer").config(
        enabled = clientBinary != null,
    ) {
        // See `Validator.executeCommand` in `Main.kt`.
        val (fix, run) = runAgainstStubOn(exportVerb, NO_RESULT)

        run.code shouldBe 2
        run.err shouldContain "xdl-lsp returned no result"
        run.err shouldContain fix
        run.out.isBlank() shouldBe true
    }

    test("a ResponseError is rendered as its message alone: no wrapper, no stack trace").config(
        enabled = clientBinary != null,
    ) {
        // A degraded export is a failed request; see `Validator.reasonFor` in `Main.kt`.
        val run = runAgainstStub(exportVerb, RESPONSE_ERROR)

        run.code shouldBe 2
        run.err shouldContain "no effective definition for this document"
        run.err shouldNotContain "ResponseErrorException"
        run.err shouldNotContain "ExecutionException"
        run.err shouldNotContain STACK_TRACE_MARKER
        run.out.isBlank() shouldBe true
    }

    val modelVerb = listOf("model", "--root", WS, "$WS/a.xdl")
    // A model in the format of this client, which passes the format gate.
    val model = "{\n  \"format\": ${Json.EXPORT_FORMAT},\n  \"state\": \"NO_DEFINITION\"\n}\n"

    fun planner(version: Int) = mapOf("xdl" to mapOf("features" to mapOf("editPlanner" to version)))

    test("a server that announces no edit planner fails model").config(enabled = clientBinary != null) {
        val (fix, run) = runAgainstStubOn(modelVerb, model, experimental = mapOf("xdl" to mapOf("features" to emptyMap<String, Int>())))

        run.code shouldBe 2
        run.err shouldContain "xdl-lsp-client: xdl-lsp has no edit planner"
        run.err shouldContain fix
        run.out.isBlank() shouldBe true
    }

    test("a server with no announcement at all fails edit as one with no edit planner").config(enabled = clientBinary != null) {
        val run = runAgainstStub(listOf("edit", "--root", WS, "$WS/a.xdl", "[]"), model)

        run.code shouldBe 2
        run.err shouldContain "xdl-lsp-client: xdl-lsp has no edit planner"
        run.out.isBlank() shouldBe true
    }

    test("a server whose edit planner has another version fails model, with the direction").config(enabled = clientBinary != null) {
        val (fix, newer) = runAgainstStubOn(modelVerb, model, experimental = planner(EDIT_PLANNER_VERSION + 1))
        newer.code shouldBe 2
        newer.err shouldContain "xdl-lsp-client: xdl-lsp edit planner version mismatch"
        newer.err shouldContain "newer than this client (it serves editPlanner version ${EDIT_PLANNER_VERSION + 1})"
        newer.err shouldContain fix
        newer.out.isBlank() shouldBe true

        val older = runAgainstStub(modelVerb, model, experimental = planner(EDIT_PLANNER_VERSION - 1))
        older.code shouldBe 2
        older.err shouldContain "older than this client (it serves editPlanner version ${EDIT_PLANNER_VERSION - 1})"
    }

    test("a server that announces the edit planner of this client answers model").config(enabled = clientBinary != null) {
        val run = runAgainstStub(modelVerb, model, experimental = planner(EDIT_PLANNER_VERSION))

        run.code shouldBe 0
        run.out shouldContain "NO_DEFINITION"
    }

    test("a server that announces the edit planner at no integer version fails model, and names the value as sent").config(
        enabled = clientBinary != null,
    ) {
        // A fraction, a number outside the range of `Int` whose low 32 bits are the version that this client reads, a
        // string and a boolean.
        val values = listOf("$EDIT_PLANNER_VERSION.5", "${EDIT_PLANNER_VERSION + (1L shl 32)}", "\"$EDIT_PLANNER_VERSION\"", "true")
        for (value in values) {
            val experimental = JsonParser.parseString("""{"xdl": {"features": {"editPlanner": $value}}}""")
            val run = runAgainstStub(modelVerb, model, experimental = experimental)

            run.code shouldBe 2
            run.err shouldContain "xdl-lsp-client: xdl-lsp edit planner version mismatch"
            run.err shouldContain "announces editPlanner as $value, which is not a version that this client reads"
            run.err shouldNotContain "it serves editPlanner version"
            run.out.isBlank() shouldBe true
        }
    }

    test("the fix of a skew names the server on the socket, its pid file, and the xdl-lsp that this client starts") {
        val socket = Path.of("/run/x/xdl-lsp-0123456789abcdef.sock")
        val pidFile = Path.of("/run/x/xdl-lsp-0123456789abcdef.pid")

        skewFix(socket, pidFile, ServerInfo("xdl-lsp", "9.8.7"), "/g/tools/bin/xdl-lsp", windows = false) shouldBe
            "the server on $socket is xdl-lsp 9.8.7; stop it with kill \$(cat $pidFile), and this client starts " +
            "/g/tools/bin/xdl-lsp at its next run, or run the xdl-lsp-client of that server's installation"
        skewFix(socket, pidFile, null, "xdl-lsp", windows = false) shouldBe
            "the server on $socket gives no name or version; stop it with kill \$(cat $pidFile) and put an xdl-lsp " +
            "of this client's build first on PATH, or run the xdl-lsp-client of that server's installation"
    }

    test("on Windows, the fix of a skew stops the server with PowerShell, and the xdl-lsp on PATH is its batch file") {
        val socket = Path.of("/run/x/xdl-lsp-0123456789abcdef.sock")
        val pidFile = Path.of("/run/x/xdl-lsp-0123456789abcdef.pid")

        skewFix(socket, pidFile, ServerInfo("xdl-lsp", "9.8.7"), "xdl-lsp.bat", windows = true) shouldBe
            "the server on $socket is xdl-lsp 9.8.7; stop it with Stop-Process -Id (Get-Content '$pidFile') and " +
            "put an xdl-lsp of this client's build first on PATH, or run the xdl-lsp-client of that server's " +
            "installation"
    }
})

/** The placeholder of the workspace directory in a verb's arguments. */
private const val WS = "<ws>"

/** The `serverInfo` of the answer of [StubServer] to `initialize`, which the fix of a skew names ([skewFix]). */
private val STUB_INFO = ServerInfo("xdl-lsp", "0.0.0-stub")

/**
 * The sentinel for which [StubServer] answers `executeCommand` with null, as for an unknown command. A
 * NUL lead byte keeps it distinct from any real payload.
 *
 * Deliberate: the literal spells the NUL as an escape, since a raw NUL would make this source file binary
 * to git.
 */
private const val NO_RESULT = "\u0000no-result"

/** The sentinel for which [StubServer] fails the request with the [ResponseError] of a degraded export. */
private const val RESPONSE_ERROR = "\u0000response-error"

/**
 * What the stub puts in the `data` of the [ResponseError], in place of the stack trace LSP4J's default
 * handler stores there. It must never reach the client's output.
 */
private const val STACK_TRACE_MARKER = "at.some.internal.Frame(Internals.kt:1)"

/**
 * A minimal LSP server that answers `initialize` with [experimental] as its `capabilities.experimental`, and every
 * command as [payload] says.
 */
private class StubServer(private val payload: String, private val experimental: Any? = null) :
    LanguageServer, TextDocumentService, WorkspaceService {
    override fun initialize(params: InitializeParams): CompletableFuture<InitializeResult> =
        CompletableFuture.completedFuture(
            InitializeResult(ServerCapabilities().also { it.experimental = experimental }, STUB_INFO),
        )

    override fun shutdown(): CompletableFuture<Any> = CompletableFuture.completedFuture(Any())
    override fun exit() {}
    override fun getTextDocumentService(): TextDocumentService = this
    override fun getWorkspaceService(): WorkspaceService = this

    override fun didOpen(params: DidOpenTextDocumentParams) {}
    override fun didChange(params: DidChangeTextDocumentParams) {}
    override fun didClose(params: DidCloseTextDocumentParams) {}
    override fun didSave(params: DidSaveTextDocumentParams) {}
    override fun didChangeConfiguration(params: DidChangeConfigurationParams) {}
    override fun didChangeWatchedFiles(params: DidChangeWatchedFilesParams) {}

    override fun executeCommand(params: ExecuteCommandParams): CompletableFuture<Any> = when (payload) {
        NO_RESULT -> CompletableFuture.completedFuture<Any>(null)
        RESPONSE_ERROR -> CompletableFuture.failedFuture<Any>(
            ResponseErrorException(
                ResponseError(
                    ResponseErrorCode.RequestFailed,
                    "no effective definition for this document",
                    STACK_TRACE_MARKER,
                ),
            ),
        )
        else -> CompletableFuture.completedFuture(payload)
    }
}
