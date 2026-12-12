package xdl.lsp.client

// The installed binaries of the client and the server, the run of the client binary with its two output
// channels, and the helpers of the specs that run them.

import java.io.File
import java.util.concurrent.TimeUnit

/** The installed `xdl-lsp-client` binary, or null when the image is not built, in which case the specs skip. */
internal val clientBinary: File? =
    System.getProperty("xdlLspClientBin")?.let(::launcher)?.takeIf { it.exists() }

/** The installed `xdl-lsp` binary, or null when the image is not built, in which case the specs skip. */
internal val serverBinary: File? =
    System.getProperty("xdlLspBin")?.let(::launcher)?.takeIf { it.exists() }

private fun launcher(path: String): File = File(if (isWindows) "$path.bat" else path)

/**
 * The result of one run of the client binary.
 *
 * Deliberate: standard output and standard error are two fields, the two channels of the client; see
 * `main` in `Main.kt`. A merged stream would mix an answer with a failure.
 */
internal data class ClientRun(val code: Int, val out: String, val err: String)

private const val CLIENT_TIMEOUT_SECONDS = 90L

/**
 * The result of one run of the installed client binary with [args], under [socketDir] as the child's
 * `XDG_RUNTIME_DIR`. Only the lazy-boot test passes the directory of `xdl-lsp` as [extraPath], so that
 * a stray boot in any other test fails. On Windows, `cmd.exe` runs the `.bat` launcher of the client, and can
 * act on a `&`, `|`, `<`, `>` or `^` of [args].
 *
 * Deliberate: a read to the end of standard output before `waitFor` would make the timeout
 * unreachable. A child that hangs with its standard output open blocks the read. An undrained
 * standard error blocks a child that fills the pipe.
 *
 * Deliberate: it does not merge [ClientRun.out] and [ClientRun.err]. A spec asserts on the exact
 * standard output (`out.trim() shouldBe "[]"`), so a line of standard error must not be in it.
 *
 * Deliberate: the pump is local to this module and not a shared fixture. A pump that merges the streams
 * differs from it, and the test fixtures of `:xdl-lsp` hold no pump.
 */
internal fun runClientBinary(
    args: List<String>,
    socketDir: File,
    extraPath: String? = null,
): ClientRun {
    val command = listOf(clientBinary!!.absolutePath) + if (isWindows) args.map(::windowsQuoted) else args
    val pb = ProcessBuilder(command).redirectErrorStream(false)
    pb.environment()["XDG_RUNTIME_DIR"] = socketDir.absolutePath
    if (extraPath != null) {
        pb.environment().putVariable("PATH", "$extraPath${File.pathSeparator}${System.getenv("PATH")}")
    }
    val proc = pb.start()
    // Deliberate: a `StringBuffer`, not a `StringBuilder`. On the timeout path, this function reads what a
    // pump captured while that pump may still append. The buffer must then publish the appends across threads.
    val out = StringBuffer()
    val err = StringBuffer()
    val pumps = listOf(proc.inputStream to out, proc.errorStream to err).map { (stream, sink) ->
        Thread({ runCatching { stream.bufferedReader().forEachLine { sink.append(it).append('\n') } } })
            .apply { isDaemon = true; start() }
    }
    val finished = proc.waitFor(CLIENT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    if (!finished) {
        proc.destroyForcibly()
        proc.waitFor(10, TimeUnit.SECONDS) // so that the pumps reach the end of their streams
    }
    pumps.forEach { it.join(10_000) }
    check(finished) {
        "client timed out after ${CLIENT_TIMEOUT_SECONDS}s: ${args.joinToString(" ")}\n" +
            "--- stdout ---\n$out\n--- stderr ---\n$err"
    }
    return ClientRun(proc.exitValue(), out.toString(), err.toString())
}

/**
 * Sets the variable [name] to [value] in this map of `ProcessBuilder.environment()`.
 *
 * Deliberate: on Windows, it removes every name equal to [name] ignoring case before the put, and is not only a put.
 * There, the map is case-sensitive, while Windows reads the names of an environment case-insensitively. Where the
 * environment of the test JVM names the variable `Path`, a put of `PATH` with no removal leaves both names in the
 * child's environment. A probe on a Windows runner of GitHub Actions renamed the variable to `Path`, then put `PATH`
 * with a new directory before the old value. The child's environment held both names. The `command -v` of the bash
 * of Git for Windows did not find a program in the new directory. After the removal and the same put, the child's
 * environment held only `PATH`. The `command -v` then found the program.
 */
internal fun MutableMap<String, String>.putVariable(name: String, value: String) {
    if (isWindows) keys.removeIf { it.equals(name, ignoreCase = true) }
    this[name] = value
}

/**
 * The environment lookup [SocketPath] reads, with `XDG_RUNTIME_DIR` at [socketDir], the directory
 * [runClientBinary] gives the client, so that the spec and the client derive one socket.
 */
internal fun socketEnv(socketDir: File): (String) -> String? =
    { if (it == "XDG_RUNTIME_DIR") socketDir.absolutePath else null }

/** The key of the workspace [ws], as the client derives it from `--root`. On Windows, it is not the path of [ws]. */
internal fun keyOf(ws: File): String = SocketPath.workspaceKey(ws.absolutePath)

/**
 * The bash that runs the hooks and the scripts of the specs.
 *
 * Deliberate: on Windows, it is not `bash` with no path when [gitBash] finds the bash of Git for Windows, in which
 * Claude Code runs the hooks. Windows searches `C:\Windows\System32` before `PATH` for a program named without a
 * path. On a machine with the Windows Subsystem for Linux, `System32\bash.exe` is the launcher of that subsystem.
 */
internal val bashExecutable: String by lazy { if (isWindows) gitBash() ?: "bash" else "bash" }

/**
 * The wrapper `bin/bash.exe` of the Git for Windows installation that holds the `git` on `PATH`.
 *
 * Deliberate: it is not the `usr/bin/bash.exe` that the wrapper runs. The wrapper puts the installation's
 * `mingw64/bin` and `usr/bin` before `PATH`. The hooks run programs of `usr/bin`, such as `sha256sum` and `cut`.
 * Started directly, `usr/bin/bash.exe` puts no `usr/bin` on `PATH`. Claude Code's documentation also gives the
 * wrapper as the value of `CLAUDE_CODE_GIT_BASH_PATH`.
 */
private fun gitBash(): String? = runCatching {
    val proc = ProcessBuilder("git", "--exec-path").redirectErrorStream(true).start()
    // `--exec-path` prints one short line, well under the pipe buffer, so git exits before the read.
    if (!proc.waitFor(30, TimeUnit.SECONDS) || proc.exitValue() != 0) return@runCatching null
    val out = proc.inputStream.bufferedReader().readText().trim()
    generateSequence(File(out)) { it.parentFile }
        .firstOrNull { File(it, "usr/bin/bash.exe").isFile }
        ?.let { File(it, "bin/bash.exe") }
        ?.takeIf { it.isFile }
        ?.path
}.getOrNull()

/**
 * Stops [process] and its descendants. On Windows, [process] can be the `cmd.exe` of a `.bat` launcher, and stopping
 * `cmd.exe` leaves the JVM under it running.
 */
internal fun destroyTree(process: Process) {
    process.descendants().forEach { it.destroy() }
    process.destroy()
}

/**
 * [arg] as written on a Windows command line, for a program that splits its command line by the rules of the
 * Microsoft C runtime. `CommandLineToArgvW` of Windows reads the result back as [arg] too.
 *
 * On Windows, Java's `ProcessBuilder` puts an argument with a space in quotes, but does not escape a `"` inside it.
 * `ProcessBuilder` leaves an argument that starts and ends with `"` as it is.
 */
internal fun windowsQuoted(arg: String): String {
    if (arg.isNotEmpty() && arg.none { it == ' ' || it == '\t' || it == '\n' || it == '\u000B' || it == '"' }) return arg
    val quoted = StringBuilder("\"")
    var i = 0
    while (true) {
        var backslashes = 0
        while (i < arg.length && arg[i] == '\\') {
            backslashes++
            i++
        }
        if (i == arg.length) {
            quoted.append("\\".repeat(backslashes * 2))
            break
        }
        if (arg[i] == '"') {
            quoted.append("\\".repeat(backslashes * 2 + 1)).append('"')
        } else {
            quoted.append("\\".repeat(backslashes)).append(arg[i])
        }
        i++
    }
    return quoted.append('"').toString()
}
