package xdl.lsp.client

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldStartWith
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * The derivation of [SocketPath], and its agreement with the hook library
 * `agents/skills/xdl-lang/hooks/lib-socket-path.sh`, whose contract is in the doc comment of [SocketPath].
 */
class SocketPathSpec : FunSpec({

    // The hashing tools of the hook, in its order; see `xdl_sha256_16` in
    // `agents/skills/xdl-lang/hooks/lib-socket-path.sh`.
    val hashPipeline = when {
        hasTool("shasum") -> "shasum -a 256"
        hasTool("sha256sum") -> "sha256sum"
        else -> null
    }

    val hookLib = System.getProperty("repoRoot")
        ?.let { File(it, "agents/skills/xdl-lang/hooks/lib-socket-path.sh") }

    test("hash matches the bash `printf '%s' | <sha256 tool> | cut -c1-16` the hook uses").config(
        enabled = hashPipeline != null,
    ) {
        val keys = listOf(
            "/Users/gary/repos/xdl",
            "/tmp/some workspace/with spaces",
            "/a/b/c",
        )
        for (key in keys) {
            val bashHash = bash("printf '%s' \"$1\" | $hashPipeline | cut -c1-16", key).trim()
            SocketPath.hashOf(key) shouldBe bashHash
        }
    }

    test("the hook's lib derives the SAME socket + pid path, not just the same hash").config(
        enabled = hashPipeline != null && hookLib?.isFile == true,
    ) {
        // The hash test covers one stage of the derivation. The divergence that matters is in the path,
        // not the hash (another directory, another `.sock` or `.pid` stem, another order of the fallbacks).
        // Its consequence is in the doc comment of `SocketPath`.
        //
        // Deliberate: the paths are under a temporary directory, and are not POSIX literals such as `/ws/root`. On
        // Windows, the hook reads a path through `cygpath`, which puts a POSIX path under the installation of Git.
        // The test compares the paths as `Path`s, since the hook spells a Windows path with `/`.
        val tmp = tempdir()
        val xdg = mapOf(
            "CLAUDE_PROJECT_DIR" to File(tmp, "ws/root").path + File.separator,
            "XDG_RUNTIME_DIR" to File(tmp, "run/user/4242").path,
        )
        val homeFallback = mapOf("CLAUDE_PROJECT_DIR" to File(tmp, "ws/other").path, "HOME" to File(tmp, "home/pinned").path)

        for (env in listOf(xdg, homeFallback)) {
            val (bashKey, bashSock, bashPid) = deriveWithHookLib(hookLib!!, env)
            val key = SocketPath.workspaceKey(env.getValue("CLAUDE_PROJECT_DIR"))
            bashKey shouldBe key
            Path.of(bashSock) shouldBe SocketPath.forKey(key) { env[it] }
            Path.of(bashPid) shouldBe SocketPath.pidFileForKey(key) { env[it] }
        }
    }

    test("gitCommand hardens the client's git invocation before the subcommand") {
        // Why the flags, and why before the subcommand, is at `SocketPath.gitCommand`.
        val cmd = SocketPath.gitCommand("rev-parse", "--show-toplevel")

        cmd shouldContain "-c"
        cmd shouldContain "core.fsmonitor="
        cmd shouldContain "core.hooksPath=/dev/null"
        cmd shouldContain "--no-optional-locks"

        val subcommandAt = cmd.indexOf("rev-parse")
        cmd.indexOf("core.fsmonitor=") shouldBeLessThan subcommandAt
        cmd.indexOf("core.hooksPath=/dev/null") shouldBeLessThan subcommandAt
        cmd.indexOf("--no-optional-locks") shouldBeLessThan subcommandAt
    }

    test("workspaceKey honors --root override and strips a trailing slash") {
        SocketPath.workspaceKey("/ws/root/") { null } shouldBe "/ws/root"
        SocketPath.workspaceKey("/ws/root") { null } shouldBe "/ws/root"
    }

    test("workspaceKey falls back to CLAUDE_PROJECT_DIR when no root and not in git") {
        // TODO: Point git at no repository for this test, and assert `/from/env`. Today git finds this
        // repository, so the test asserts only the shape of the key.
        val key = SocketPath.workspaceKey(null) { name -> if (name == "CLAUDE_PROJECT_DIR") "/from/env" else null }
        File(key).isAbsolute shouldBe true
        key shouldBe key.trimEnd('/')
    }

    test("workspaceKey spells a Windows path with / and an upper-case drive letter, and a POSIX path as it is") {
        SocketPath.workspaceKey("c:\\work\\repo\\", windows = true) { null } shouldBe "C:/work/repo"
        SocketPath.workspaceKey("C:/work/repo", windows = true) { null } shouldBe "C:/work/repo"
        SocketPath.workspaceKey("/work/re\\po", windows = false) { null } shouldBe "/work/re\\po"
    }

    test("forKey composes DIR/xdl-lsp-<hash>.sock under XDG_RUNTIME_DIR") {
        val dir = File(tempdir(), "run/user/1")
        val env: (String) -> String? = { name -> if (name == "XDG_RUNTIME_DIR") dir.path else null }
        val sock = SocketPath.forKey("/ws", env)
        sock.parent shouldBe dir.toPath()
        sock.fileName.toString() shouldStartWith "xdl-lsp-"
        sock.fileName.toString() shouldEndWith ".sock"
    }
})

/**
 * Whether [name] is on `PATH`, by the `command -v` probe the hook's library uses. It is also the gate
 * on bash, since with no bash no comparison runs.
 *
 * Deliberate: the test probes the tool, and the build does not compute the gate (`ToolVersion` in `buildSrc`). On
 * Windows, the probe searches the `PATH` of the bash of Git for Windows, which differs from the `PATH` of the build;
 * see [bashExecutable].
 */
private fun hasTool(name: String): Boolean = runCatching {
    bash("command -v \"$1\" >/dev/null 2>&1", name)
}.isSuccess

/**
 * The output of [script], which bash runs from a file with [args] as its positional parameters and with [env] over
 * the environment of the test JVM.
 *
 * Deliberate: bash reads [script] from a file, and not from the argument of `bash -c`. On Windows, bash would read
 * the script with its `"` dropped; see [windowsQuoted].
 */
private fun bash(script: String, vararg args: String, env: Map<String, String> = emptyMap()): String {
    val file = Files.createTempFile("socket-path-spec", ".sh").toFile()
    try {
        file.writeText(script)
        val pb = ProcessBuilder(listOf(bashExecutable, file.absolutePath) + args).redirectErrorStream(true)
        pb.environment().apply {
            remove("XDG_RUNTIME_DIR")
            putAll(env)
        }
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader().readText()
        check(proc.waitFor() == 0) { "bash failed:\n$script\n$out" }
        return out
    } finally {
        file.delete()
    }
}

/**
 * The `(XDL_KEY, XDL_SOCK, XDL_PID)` of the hook library [lib], which it sources with [env]. They are
 * what a hook reads, since sourcing the library is the hook's preamble.
 *
 * Points `GIT_DIR` at a nonexistent path, so that the library's `git rev-parse --show-toplevel` fails
 * wherever the test JVM runs. Its working directory is inside this repository, which would otherwise
 * be the key; with git failing, `CLAUDE_PROJECT_DIR` is the key source. Clears `XDG_RUNTIME_DIR`, so
 * that only [env] decides whether the directory falls back.
 */
private fun deriveWithHookLib(lib: File, env: Map<String, String>): Triple<String, String, String> {
    val print = ". \"\$1\"; printf '%s\\n%s\\n%s\\n' \"\$XDL_KEY\" \"\$XDL_SOCK\" \"\$XDL_PID\""
    val out = bash(print, lib.absolutePath, env = mapOf("GIT_DIR" to "/nonexistent") + env)
    val lines = out.trim().lines()
    check(lines.size == 3) { "expected KEY/SOCK/PID from ${lib.name}, got:\n$out" }
    return Triple(lines[0], lines[1], lines[2])
}
