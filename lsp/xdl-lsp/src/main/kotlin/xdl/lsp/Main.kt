package xdl.lsp

import org.eclipse.lsp4j.launch.LSPLauncher
import kotlin.system.exitProcess

/**
 * Runs the `xdl-lsp` program: the language server over stdio, or, with `--socket <path>`, the socket server at that
 * path ([SocketServer]). A `--socket` with no argument after it is ignored, and the server runs over stdio. With
 * `--log-file <path>`, or else the environment variable [FileLog.ENV_VAR], both write their log to that file too
 * ([FileLog.resolvePath]).
 *
 * The exit codes:
 *
 * - the stdio server exits with 0 at an `exit` after a `shutdown`, and with 1 at an `exit` without one;
 * - the stdio server exits with 0 when the process of the client's `processId` ends ([ServerEnvironment.Stdio]);
 * - the socket server exits with 1 when it cannot bind the socket, with its reason on standard error;
 * - the socket server exits with 0 when a live server already owns the path, with a line on standard error.
 *
 * Deliberate: a socket server exits with 0 when a live server owns its path, since a server at that path is what its
 * caller asked for.
 */
fun main(args: Array<String>) {
    val fileLog = FileLog.resolvePath(args)?.let { FileLog.open(it) }
    val socketPath = args.indexOf("--socket").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    if (socketPath != null) {
        when (val outcome = SocketServer.run(socketPath, fileLog = fileLog)) {
            is SocketServer.Outcome.AlreadyRunning ->
                System.err.println("xdl-lsp: already running on $socketPath; leaving it alone")
            is SocketServer.Outcome.Failed -> {
                System.err.println("xdl-lsp: ${outcome.message}")
                exitProcess(1)
            }
            is SocketServer.Outcome.Stopped -> Unit
        }
        return
    }
    val server = XdlLanguageServer(fileLog = fileLog)
    val launcher = LSPLauncher.createServerLauncher(server, System.`in`, System.out)
    server.connect(launcher.remoteProxy)
    launcher.startListening().get()
}
