package xdl.lsp.client

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.lsp.support.WebAppFixture
import xdl.lsp.support.shortSocketDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * The start and the stop of the server of a workspace by the hooks in `agents/skills/xdl-lang/hooks/`, with the
 * installed server and client. The hooks and the client derive one socket and one process id file by the contract of
 * [SocketPath].
 */
class HooksSpec : FunSpec({

    val hooks = System.getProperty("repoRoot")?.let { File(it, "agents/skills/xdl-lang/hooks") }
    // Deliberate: the test probes the hashing tools, and the build does not compute the gate; see `hasTool` in
    // `SocketPathSpec.kt`.
    val hashTool = runCatching {
        ProcessBuilder(bashExecutable, "-c", "command -v shasum >/dev/null || command -v sha256sum >/dev/null")
            .start().waitFor() == 0
    }.getOrDefault(false)

    val scratch = mutableListOf<File>()

    afterSpec {
        scratch.forEach { dir -> dir.walkBottomUp().forEach { runCatching { it.delete() } } }
    }

    test("the SessionStart hook boots the server that the client reaches, and the SessionEnd hook stops it").config(
        enabled = serverBinary != null && clientBinary != null && hooks?.isDirectory == true && hashTool,
    ) {
        val ws = WebAppFixture.writeWorkspace(createTempDirectory().also { scratch += it })
        val socketDir = shortSocketDir().also { scratch += it }
        val key = keyOf(ws)
        val socket = SocketPath.forKey(key, socketEnv(socketDir))
        val pidFile = SocketPath.pidFileForKey(key, socketEnv(socketDir))
        val serverLog = File(socketDir, "server.log")
        val bootLog = File(socketDir, "boot.log")
        val env = mapOf(
            "CLAUDE_PROJECT_DIR" to ws.absolutePath,
            "XDG_RUNTIME_DIR" to socketDir.absolutePath,
            "PATH" to "${serverBinary!!.parentFile.absolutePath}${File.pathSeparator}${System.getenv("PATH")}",
            "XDL_LSP_LOG_FILE" to serverLog.absolutePath,
            // The hooks run under `set -u`, and bash 3.2, the `/bin/bash` of macOS, has no `EPOCHREALTIME`.
            "PS4" to "+ \${EPOCHREALTIME:-} ",
        )
        try {
            runHook(File(hooks!!, "boot-lsp.sh"), ws, env, bootLog) shouldBe 0
            try {
                // The boot hook waits about as long for the process id of the server on Windows.
                awaitSocket(socket.toFile(), timeoutMs = 60_000, serverLog = serverLog)
            } catch (e: IllegalStateException) {
                throw AssertionError("${e.message}\nbash: $bashExecutable\nboot hook trace:\n${bootLog.readText()}", e)
            }
            val server = ProcessHandle.of(awaitPid(pidFile)).orElseThrow()

            val run = runClientBinary(listOf("validate", "--root", ws.absolutePath, File(ws, "good.xdl").absolutePath), socketDir)
            run.code shouldBe 0

            runHook(File(hooks, "teardown-lsp.sh"), ws, env, File(socketDir, "teardown.log")) shouldBe 0
            server.onExit().get(30, TimeUnit.SECONDS)
            socket.toFile().exists() shouldBe false
            pidFile.toFile().exists() shouldBe false
        } finally {
            runCatching { pidFile.toFile().readText().trim().toLong() }.getOrNull()
                ?.let { pid -> ProcessHandle.of(pid).ifPresent { it.destroyForcibly() } }
        }
    }
})

private fun runHook(script: File, dir: File, env: Map<String, String>, log: File): Int {
    val pb = ProcessBuilder(bashExecutable, "-x", script.absolutePath)
        .directory(dir)
        // Deliberate: `Redirect.to`, not `Redirect.appendTo`. On a Windows runner of GitHub Actions, Java ran the
        // `bin/bash.exe` and `usr/bin/bash.exe` of Git for Windows with `-x -c`, their output and error merged.
        // With `appendTo`, each exited 0 and left the file empty. With `to`, the file held the trace and the output.
        .redirectOutput(ProcessBuilder.Redirect.to(log))
        .redirectErrorStream(true)
    env.forEach { (name, value) -> pb.environment().putVariable(name, value) }
    val proc = pb.start()
    proc.outputStream.close()
    check(proc.waitFor(60, TimeUnit.SECONDS)) { "${script.name} did not finish:\n${log.readText()}" }
    return proc.exitValue()
}

private fun awaitPid(pidFile: Path, timeoutMs: Long = 60_000): Long {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        runCatching { pidFile.toFile().readText().trim().toLong() }.getOrNull()?.let { return it }
        Thread.sleep(100)
    }
    error("no pid in $pidFile")
}
