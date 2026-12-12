package xdl.lsp.client

import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.security.MessageDigest

/**
 * The Unix socket and the process id (pid) file of a workspace's `xdl-lsp` server, which this object
 * derives from the workspace.
 *
 * The derivation is a byte-exact contract. A program that starts the server for a workspace derives
 * the paths by it too, apart from the client, with no file or environment handshake. When two
 * derivations differ, one program boots a server and the client connects to another, absent one. The
 * contract has four parts:
 *
 * - The key is `git rev-parse --show-toplevel`, else `$CLAUDE_PROJECT_DIR` when set and not empty,
 *   else the working directory ([workspaceKey]). On Windows, the key is spelled with `/` and an upper-case
 *   drive letter, such as `C:/work/repo` ([windowsSpelling]). The key loses a trailing `/`, and has no
 *   trailing newline.
 * - The hash is the first 16 lowercase hex digits of the SHA-256 of the key's UTF-8 bytes ([hashOf]).
 * - The directory is `$XDG_RUNTIME_DIR` when set and not empty, else `$HOME/.cache/xdl` ([socketDir]).
 * - The files are `<dir>/xdl-lsp-<hash>.sock` and `<dir>/xdl-lsp-<hash>.pid` ([forKey],
 *   [pidFileForKey]).
 *
 * The client does not meet the contract today for an empty `CLAUDE_PROJECT_DIR` or a blank
 * `XDG_RUNTIME_DIR` (the `TODO`s in [workspaceKey] and [socketDir]).
 */
object SocketPath {

    /** The key of the workspace, from [rootOverride] if not null, else as the contract says; see [SocketPath]. */
    fun workspaceKey(rootOverride: String?, windows: Boolean = isWindows, env: (String) -> String? = System::getenv): String {
        val base = rootOverride
            ?: gitToplevel()
            // TODO: Read an empty `CLAUDE_PROJECT_DIR` as unset, as the hook's `${CLAUDE_PROJECT_DIR:-…}` does.
            // Today the key of an empty one is `/`, where the hook's is the working directory.
            ?: env("CLAUDE_PROJECT_DIR")
            ?: System.getProperty("user.dir")
            ?: "/"
        val spelled = if (windows) windowsSpelling(base) else base
        val trimmed = spelled.trimEnd('/')
        return trimmed.ifEmpty { "/" }
    }

    /**
     * [path] with `/` for each `\` and an upper-case drive letter, the spelling that `git rev-parse --show-toplevel`
     * prints on Windows. The other sources of the key, such as `user.dir`, can spell the same directory otherwise.
     */
    internal fun windowsSpelling(path: String): String {
        val slashed = path.replace('\\', '/')
        return if (slashed.length >= 2 && slashed[1] == ':') slashed[0].uppercaseChar() + slashed.substring(1) else slashed
    }

    /**
     * The hash of [key]; see [SocketPath]. Public and pure, so that a test compares it with the hash a
     * shell computes for the key. `toHexString` is lowercase, as `shasum` and `sha256sum` print.
     */
    fun hashOf(key: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(StandardCharsets.UTF_8))
            .toHexString()
            .take(HASH_LENGTH)

    /**
     * The directory of the socket and the process id file; see [SocketPath].
     *
     * Deliberate: not `$TMPDIR`, which on macOS is a per-session path, so two programs that derive the
     * paths could read two different ones.
     */
    fun socketDir(env: (String) -> String? = System::getenv): Path {
        // TODO: Read a blank `XDG_RUNTIME_DIR` as a value, as the hook's `${XDG_RUNTIME_DIR:-…}` does. Today
        // this function drops one, and takes the directory under `$HOME`.
        val xdg = env("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }
        val home = env("HOME") ?: System.getProperty("user.home")
        return Path.of(xdg ?: "$home/.cache/xdl")
    }

    fun forKey(key: String, env: (String) -> String? = System::getenv): Path = fileForKey(key, env, ".sock")

    /**
     * The process id file of the workspace [key]. Whoever started the server writes it (`connectOrBoot`
     * in `Main.kt`, or another program that starts it), and a program that stops the server reads it.
     *
     * It holds the process id of the server's JVM, and not that of a launcher that runs the JVM as a child. On
     * Windows, stopping a process leaves its children running.
     */
    fun pidFileForKey(key: String, env: (String) -> String? = System::getenv): Path = fileForKey(key, env, ".pid")

    private fun fileForKey(key: String, env: (String) -> String?, extension: String): Path =
        socketDir(env).resolve("xdl-lsp-${hashOf(key)}$extension")

    /**
     * The argument list of a hardened `git <args>` in the current working directory, which may be
     * untrusted. Pure and internal, so that a test checks the flags without running git.
     *
     * The server's discovery uses these flags among others (`SchemaSources` in `:xdl-lsp`). A repository's
     * `.git/config` can make git run a command, as `core.fsmonitor` or as a hook under `core.hooksPath`.
     * `rev-parse` does not walk the worktree and so runs no fsmonitor; the flags are defense in depth.
     * For a benign repository the flags change nothing. They precede the subcommand, where git reads its
     * top-level options.
     *
     * Deliberate: the client does not drop `GIT_*` from the child's environment. The key of the contract
     * is what `git rev-parse --show-toplevel` prints in the environment as it is; see [SocketPath].
     */
    internal fun gitCommand(vararg args: String): List<String> = listOf(
        "git",
        "-c", "core.fsmonitor=",
        "-c", "core.hooksPath=/dev/null",
        "--no-optional-locks",
        *args,
    )

    /**
     * The top-level directory of the git work tree of the working directory, or null when git fails,
     * prints nothing, or has not finished within [GIT_TIMEOUT_SECONDS].
     *
     * Deliberate: [GIT_TIMEOUT_SECONDS] bounds the subprocess, since a broken or locked `.git` can make
     * `git rev-parse` hang. The client would then block with no exit-2 fallback.
     */
    private fun gitToplevel(): String? = runCatching {
        val proc = ProcessBuilder(gitCommand("rev-parse", "--show-toplevel"))
            .redirectErrorStream(false)
            .start()
        // `--show-toplevel` prints one short line, well under the pipe buffer, so git exits before the read.
        if (!proc.waitFor(GIT_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)) {
            proc.destroyForcibly()
            return@runCatching null
        }
        if (proc.exitValue() != 0) return@runCatching null
        proc.inputStream.bufferedReader().readText().trim().ifEmpty { null }
    }.getOrNull()

    /** The hash length that the contract of [SocketPath] fixes. */
    private const val HASH_LENGTH = 16

    private const val GIT_TIMEOUT_SECONDS = 5L
}
