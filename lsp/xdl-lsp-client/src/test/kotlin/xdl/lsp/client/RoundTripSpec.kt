package xdl.lsp.client

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.lsp.support.WebAppFixture
import xdl.lsp.support.shortSocketDir
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The installed `xdl-lsp-client` against the installed `xdl-lsp` in socket mode, end to end. A case
 * skips when a binary is not installed, which the install-image inputs of the test task prevent; see
 * `lsp/xdl-lsp-client/build.gradle.kts`.
 */
class RoundTripSpec : FunSpec({

    val serverBin = serverBinary
    val clientBin = clientBinary

    // Every temporary workspace and socket directory, which `afterSpec` deletes; without it each CI run
    // leaves `/tmp/xl-*` and `xdl-rt-*` directories behind, some with live socket files.
    val scratch = mutableListOf<File>()

    afterSpec {
        scratch.forEach { dir -> dir.walkBottomUp().forEach { runCatching { it.delete() } } }
    }

    fun newSocketDir(): File = shortSocketDir().also { scratch += it }

    fun workspace(): File = WebAppFixture.writeWorkspace(createTempDirectory().also { scratch += it })

    /** Runs [body] with the real server listening on [ws]'s socket under a new socket directory. */
    fun withServer(ws: File, body: (socketDir: File, socket: java.nio.file.Path) -> Unit) {
        val socketDir = newSocketDir()
        val socket = SocketPath.forKey(keyOf(ws), socketEnv(socketDir))
        val serverLog = File(socketDir, "server.log")
        val server = ProcessBuilder(serverBin!!.absolutePath, "--socket", socket.toString())
            .redirectOutput(ProcessBuilder.Redirect.appendTo(serverLog))
            .redirectError(ProcessBuilder.Redirect.appendTo(serverLog))
            .start()
        try {
            awaitSocket(socket.toFile(), serverLog = serverLog)
            body(socketDir, socket)
        } finally {
            destroyTree(server)
            server.waitFor(10, TimeUnit.SECONDS)
        }
    }

    fun runVerb(ws: File, socketDir: File, verb: String, file: String, extraPath: String? = null): ClientRun =
        runClientBinary(listOf(verb, "--root", ws.absolutePath, File(ws, file).absolutePath), socketDir, extraPath)

    fun runClient(ws: File, socketDir: File, file: String, extraPath: String? = null): ClientRun =
        runVerb(ws, socketDir, "validate", file, extraPath)

    test("pre-booted server: good.xdl → exit 0 []; bad.xdl → exit 1 with type mismatch").config(
        enabled = serverBin != null && clientBin != null,
    ) {
        val ws = workspace()
        withServer(ws) { socketDir, _ ->
            val (goodCode, goodOut) = runClient(ws, socketDir, "good.xdl")
            goodCode shouldBe 0
            goodOut.trim() shouldBe "[]"

            val (badCode, badOut) = runClient(ws, socketDir, "bad.xdl")
            badCode shouldBe 1
            badOut shouldContain "type mismatch"
            badOut shouldContain "\"severity\": \"error\""
        }
    }

    test(".xdls: broken schema → exit 1 with the diagnostic; clean schema → exit 0 []").config(
        enabled = serverBin != null && clientBin != null,
    ) {
        // The test runs a real schema error through the real binaries, where the client and a workspace
        // scan spell a `file:` URI differently. See `Coordinator.mergedSchemaDiagnosticsFor` in `:xdl-lsp`.
        val ws = workspace()
        File(ws, "broken.xdls").writeText(WebAppFixture.brokenSchema)
        withServer(ws) { socketDir, _ ->
            val (badCode, badOut) = runClient(ws, socketDir, "broken.xdls")
            badCode shouldBe 1
            badOut shouldContain "unresolved reference"
            badOut shouldContain "\"severity\": \"error\""
            badOut shouldContain "broken.xdls"

            // The server does not report the broken schema's diagnostics for the healthy one of the same
            // universe.
            val (goodCode, goodOut) = runClient(ws, socketDir, "schema.xdls")
            goodCode shouldBe 0
            goodOut.trim() shouldBe "[]"
        }
    }

    test("effective + catalog: JSON exports resolve a .xdl against a sibling .xdls").config(
        enabled = serverBin != null && clientBin != null,
    ) {
        val ws = workspace()
        withServer(ws) { socketDir, _ ->
            // The client issues the command right after `didOpen`, and in socket mode `didOpen` dispatches
            // no evaluation (`ServerEnvironment.Socket.pullOwnsEvaluation` in `:xdl-lsp`). A tree from the
            // cache would be missing, so the real tree proves the server evaluates on its writer
            // (`Coordinator.effectiveForExport`).
            val (effCode, effOut) = runVerb(ws, socketDir, "effective", "good.xdl")
            effCode shouldBe 0
            effOut shouldContain "\"blockName\": \"webApp\""
            effOut shouldContain "\"name\": \"port\""
            effOut shouldContain "\"kind\": \"schemaDefault\"" // the schema's default for `port`
            effOut shouldContain "\"value\": 8080"
            effOut shouldContain "\"blockName\": \"hotReload\"" // the activated extension

            // The catalog is the schema universe the script resolves against.
            val (catCode, catOut) = runVerb(ws, socketDir, "catalog", "good.xdl")
            catCode shouldBe 0
            catOut shouldContain "\"name\": \"webApp\"" // the WebApp root's block name
            catOut shouldContain "\"name\": \"hotReload\"" // the HotReload extension's block name
            catOut shouldContain "\"targetTraits\""
        }
    }

    test("effective on a doc with no effective definition → exit 2, message on stderr, no stdout").config(
        enabled = serverBin != null && clientBin != null,
    ) {
        // The server fails the command (`ExportFailure.noEffectiveDefinition` in `:xdl-lsp`).
        // `ExportFormatGateSpec` stubs one side; this case runs the two halves together.
        val ws = workspace()
        // With an unknown root the evaluator picks no top-level root, so there is no definition.
        File(ws, "nodef.xdl").writeText("notARoot {\n}\n")
        withServer(ws) { socketDir, _ ->
            val run = runVerb(ws, socketDir, "effective", "nodef.xdl")
            run.code shouldBe 2
            run.err shouldContain "no effective definition for this document"
            run.out.isBlank() shouldBe true
        }
    }

    test("unreadable input path → exit 2 on stderr, nothing validated or booted").config(
        enabled = clientBin != null,
    ) {
        // The client reads the files before it contacts the server; see `Validator.run` in `Main.kt`.
        val ws = workspace()
        val socketDir = newSocketDir()
        val run = runClientBinary(
            listOf(
                "validate", "--root", ws.absolutePath,
                File(ws, "good.xdl").absolutePath, File(ws, "missing.xdl").absolutePath,
            ),
            socketDir,
        )
        run.code shouldBe 2
        run.err shouldContain "cannot read file"
        run.err shouldContain "missing.xdl"
        run.out.isBlank() shouldBe true
        SocketPath.forKey(keyOf(ws), socketEnv(socketDir)).toFile().exists() shouldBe false
    }

    test("lazy-boot: no server running, client boots xdl-lsp from PATH and validates").config(
        enabled = serverBin != null && clientBin != null,
    ) {
        val ws = workspace()
        val socketDir = newSocketDir()
        val env = socketEnv(socketDir)
        val socket = SocketPath.forKey(keyOf(ws), env)
        // `xdl-lsp` is not on the test `PATH`. The test prepends the server binary's directory, so that the
        // client finds the server by its bare name (`ServerExecutable.bareName`).
        val serverBinDir = serverBin!!.parentFile.absolutePath
        try {
            val (code, out) = runClient(ws, socketDir, "bad.xdl", extraPath = serverBinDir)
            code shouldBe 1
            out shouldContain "type mismatch"
        } finally {
            killServersFor(socket.toString(), keyOf(ws), env)
        }
    }
})

internal fun createTempDirectory(): File =
    File.createTempFile("xdl-rt-", "").let { it.delete(); it.mkdirs(); it }

/**
 * Destroys every server process the lazy-boot test may have left behind, found by the process id (pid)
 * file and by [socketPath] in its command line. The pid file can be missing after a failed write, or
 * name another process (see `connectOrBoot` in `Main.kt`). Both searches are best effort; no JVM may
 * survive the test.
 */
private fun killServersFor(socketPath: String, workspaceKey: String, env: (String) -> String?) {
    runCatching {
        SocketPath.pidFileForKey(workspaceKey, env).toFile().takeIf { it.exists() }?.let { pidFile ->
            pidFile.readText().trim().toLongOrNull()?.let { pid ->
                ProcessHandle.of(pid).ifPresent { it.destroy() }
            }
        }
    }
    runCatching {
        ProcessHandle.allProcesses()
            .filter { it.info().commandLine().orElse("").contains(socketPath) }
            .forEach { it.destroy() }
    }
}

internal fun awaitSocket(socket: File, timeoutMs: Long = 30_000, serverLog: File? = null) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (socket.exists()) return
        Thread.sleep(100)
    }
    val log = serverLog?.takeIf { it.exists() }?.readText().orEmpty()
    error("socket $socket never appeared. server log:\n$log")
}
