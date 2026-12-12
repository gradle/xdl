package xdl.lsp.client

import org.eclipse.lsp4j.ClientCapabilities
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentDiagnosticParams
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.ServerInfo
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceFolder
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.launch.LSPLauncher
import org.eclipse.lsp4j.services.LanguageServer
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * The exit code when the client validated every file and none has a diagnostic, or printed an export, or printed the
 * answer of a structured-edit verb.
 */
private const val EXIT_CLEAN = 0

/** The exit code when the client validated every file and printed at least one diagnostic. */
private const val EXIT_DIAGNOSTICS = 1

/**
 * The exit code when the client validated, exported, edited or restored nothing, for any failure that has no code of
 * its own. Its causes include:
 *
 * - an unusable command line, or an unreadable input path;
 * - no server, or no answer;
 * - a request that the server refused;
 * - planned edits that do not give the planned text;
 * - an `undo` with no saved text.
 */
private const val EXIT_TOOLING = 2

/** The exit code of `edit` when the server refused the edit as asked. */
private const val EXIT_REFUSED = 3

/**
 * The exit code of `edit` and `undo` when the file is not the text that the request was about, and the client writes
 * nothing. Today `edit` and `model` also exit with it when the server answers that it is still applying earlier
 * changes; see the `TODO` at [Validator.exitFor].
 */
private const val EXIT_STALE = 4

/**
 * The command line, which the program prints on standard error for a usage error. A test asserts that
 * the user documentation shows it verbatim.
 */
internal const val USAGE =
    "usage:\n" +
        "  xdl-lsp-client validate     [--root <dir>] <file>...\n" +
        "  xdl-lsp-client effective    [--root <dir>] <file>\n" +
        "  xdl-lsp-client explain      [--root <dir>] <file>\n" +
        "  xdl-lsp-client catalog      [--root <dir>] <file>\n" +
        "  xdl-lsp-client list-scripts  --root <dir>\n" +
        "  xdl-lsp-client model        [--root <dir>] [--dump] [--node <id>] <file>\n" +
        "  xdl-lsp-client edit         [--root <dir>] [--dry-run] <file> [<textSha>] <ops-json | ->\n" +
        "  xdl-lsp-client undo         [--root <dir>] <file> <resultSha>"

/**
 * Runs the `xdl-lsp-client` program, whose command line is [USAGE]. The server command of each export
 * verb is in [EXECUTE_COMMANDS], and without `--root` [SocketPath.workspaceKey] derives the workspace.
 * The options may also come before the verb ([Args]). The client reads a file whose name ends in `.xdls` as a
 * schema, and any other file as a configuration.
 *
 * Reaches the server over the Unix socket of its workspace ([SocketPath]), and starts one when none is
 * listening ([Validator.connectOrBoot]). Closes each document after its exchange, and drops the
 * connection at the end.
 *
 * Deliberate: [Validator] omits `processId` and sends no `shutdown` or `exit`. The server then stays
 * warm for the next run, which is the client contract that `SocketServer` in `:xdl-lsp` serves.
 *
 * The exit codes are [EXIT_CLEAN], [EXIT_DIAGNOSTICS], [EXIT_TOOLING], [EXIT_REFUSED] and [EXIT_STALE], each with
 * the verbs that exit with it. A usage error prints [USAGE] and exits with [EXIT_TOOLING].
 *
 * The output has two channels. Standard output carries answers and nothing else: the diagnostics array of `validate`
 * ([Json.array]), the text of `model --dump`, or a payload that leads with `"format": N` ([Json.EXPORT_FORMAT]).
 * A failure, whatever its exit code, has one reason on standard error ([Validator.fail]) and nothing on standard
 * output. The failures include an unreadable path, no server, a refused request and a payload of another format. The
 * server refuses a request through `ExportFailure` in `:xdl-lsp`, the authority for the server side of the same rule.
 * Anything on standard output is therefore an answer.
 *
 * The diagnostics array carries no format marker, since it is this client's rendering of LSP
 * `Diagnostic`s, which no server version changes.
 *
 * TODO: Stop printing the answers of a server of another build with no sign of the skew. Today a run reaches a server
 * of another build that listens on the socket of the workspace ([SocketPath.forKey]). The `SessionStart` hook of the
 * plugin `xdl-lang` can start a server of another build there, since it starts the `xdl-lsp` on `PATH`. The run prints
 * each answer that passes the gates of its verb. `validate` has no gate, an export has the format gate of
 * [Validator.emitExport], and `model` and `edit` also have [Validator.failOnPlannerSkew]. A caller then takes the
 * answers of the other build for answers of this client's build.
 *
 * Four other behaviors of the command line are to change. Without `--root` and outside a git work tree,
 * an empty `CLAUDE_PROJECT_DIR` makes the workspace `/`. A blank `XDG_RUNTIME_DIR` puts the socket
 * under `$HOME/.cache/xdl`. When two runs start a server at once, the pid file can name the start
 * that lost. A server that is still applying earlier changes makes `edit` and `model` exit with [EXIT_STALE]. See
 * the `TODO`s in [SocketPath.workspaceKey], [SocketPath.socketDir], [Validator.connectOrBoot] and [Validator.exitFor].
 */
fun main(args: Array<String>) {
    val parsed = Args.parse(args) ?: run {
        System.err.println(USAGE)
        exitProcess(EXIT_TOOLING)
    }
    exitProcess(Validator().run(parsed))
}

/** The verb that pulls diagnostics. The export verbs are the keys of [EXECUTE_COMMANDS]. */
private const val VALIDATE = "validate"

/** The structured-edit verb that prints the edit planner's model of a file. */
private const val MODEL = "model"

/** The structured-edit verb that plans ops against a file and writes the result. */
private const val EDIT = "edit"

/** The structured-edit verb that puts back the text that an [EDIT] replaced. */
private const val UNDO = "undo"

/** The option of [MODEL] that asks for the text form of the model. */
private const val DUMP = "--dump"

/** The option of [EDIT] that plans the ops and writes nothing. */
private const val DRY_RUN = "--dry-run"

/** The export verb whose argument is a `--root` directory and not a file. */
private const val LIST_SCRIPTS = "list-scripts"

/**
 * The server command of each export verb. The names are a string contract with `ExplainCommands` in
 * `:xdl-lsp`, the authority, which this map mirrors as values; see `lsp/xdl-lsp-client/build.gradle.kts`.
 * `list-scripts` takes a `--root` and not a file ([Args.parse]); its command is in this map all the same,
 * so that the map is the contract.
 */
private val EXECUTE_COMMANDS = mapOf(
    "effective" to "xdl.effectiveJson",
    "explain" to "xdl.contributionsJson",
    "catalog" to "xdl.catalogJson",
    LIST_SCRIPTS to "xdl.listScriptsJson",
)

/** The command of `model`, a mirror of `PlannerCommands.EDITOR_MODEL` in `:xdl-lsp-planner`, the authority. */
private const val EDITOR_MODEL = "xdl.editorModel"

/** The command of `model --dump`, a mirror of `PlannerCommands.EDITOR_MODEL_DUMP` in `:xdl-lsp-planner`. */
private const val EDITOR_MODEL_DUMP = "xdl.editorModelDump"

/** The command of `edit`, a mirror of `PlannerCommands.PLAN_EDITS` in `:xdl-lsp-planner`. */
private const val PLAN_EDITS = "xdl.planEdits"

/** The `data` with which the server marks a refusal, a mirror of `ExtensionFailure.REFUSED` in `:xdl-lsp`. */
private const val REFUSED = "refused"

/**
 * The key of the announcement of the server's features in `capabilities.experimental`, a mirror of
 * `Capabilities.ANNOUNCEMENT_KEY` in `:xdl-lsp`, the authority.
 */
private const val ANNOUNCEMENT_KEY = "xdl"

/** The key of the features in the announcement, a mirror of `Capabilities.FEATURES_KEY` in `:xdl-lsp`. */
private const val FEATURES_KEY = "features"

/**
 * The feature of the edit planner, which `model` and `edit` require, a mirror of `EditorFeatures.EDIT_PLANNER` in
 * `:xdl-editor-model`, the authority.
 */
private const val EDIT_PLANNER = "editPlanner"

/**
 * The version of [EDIT_PLANNER] that this client reads, a mirror of `EditorFeatures.EDIT_PLANNER_VERSION` in
 * `:xdl-editor-model`. It is `internal` so that the tests of this module can derive their inputs from it.
 */
internal const val EDIT_PLANNER_VERSION = 1

/** A SHA-256 as the server writes it: 64 lowercase hex digits. */
private val SHA = Regex("^[0-9a-f]{64}$")

/**
 * A failure that the client reports itself: a server that answers nothing ([Validator.executeCommand]), or an
 * `edit` that it cannot write. It carries the `(summary, detail)` pair that [Validator.fail] prints, so that the
 * client reports it like a refusal of the server. [exit] is the exit code of the run, [EXIT_STALE] for a file that
 * changed while the server planned the edit.
 *
 * Deliberate: the client throws it and does not return it, so that no caller of the exchange returns a result
 * type.
 */
private class ClientFailure(val summary: String, val detail: String?, val exit: Int = EXIT_TOOLING) : RuntimeException(summary)

/**
 * The fix of a skew between this client and the server on [socket], whose answer to `initialize` gives [serverInfo].
 * [pidFile] is the process id file of the workspace ([SocketPath.pidFileForKey]), and [executable] the `xdl-lsp`
 * that this client starts ([ServerExecutable.path]).
 *
 * Deliberate: the fix takes its form from [executable], and not from whether this run started the server. After the
 * stop that the fix gives, the next run starts [executable], whichever program started the server
 * ([Validator.connectOrBoot]). When [executable] is the bare name ([ServerExecutable.bareName]), that run starts the
 * `xdl-lsp` on `PATH`, which can be of another build ([ServerExecutable]).
 *
 * Deliberate: the fix gives a command that reads [pidFile], and not the process id that the file holds. The command
 * then stops the server that listens when the user runs it, which another run can have started since.
 */
internal fun skewFix(
    socket: Path,
    pidFile: Path,
    serverInfo: ServerInfo?,
    executable: String,
    windows: Boolean = isWindows,
): String {
    val server = serverInfo?.let { listOfNotNull(it.name, it.version).joinToString(" ") }.orEmpty()
    val reached = if (server.isBlank()) "the server on $socket gives no name or version" else "the server on $socket is $server"
    val stop = if (windows) "stop it with Stop-Process -Id (Get-Content '$pidFile')" else "stop it with kill \$(cat $pidFile)"
    val next = if (executable == ServerExecutable.bareName(windows)) {
        "$stop and put an xdl-lsp of this client's build first on PATH"
    } else {
        "$stop, and this client starts $executable at its next run"
    }
    return "$reached; $next, or run the xdl-lsp-client of that server's installation"
}

/**
 * A parsed command line. [positionals] are the arguments after the file of `edit` (the ops, and a `textSha`) and of
 * `undo` (the `resultSha`). Options may come before the verb, since agents write them there.
 */
internal data class Args(
    val command: String,
    val files: List<String>,
    val root: String?,
    val positionals: List<String> = emptyList(),
    val flags: Set<String> = emptySet(),
    val node: String? = null,
) {
    companion object {
        private val COMMANDS = setOf(VALIDATE, MODEL, EDIT, UNDO) + EXECUTE_COMMANDS.keys

        /**
         * The parsed [args], or null for a usage error. A usage error is a missing or unknown verb, a `--root` or
         * `--node` with no value, an option that the verb does not take, a `list-scripts` with no `--root`, or a
         * wrong number of arguments.
         */
        fun parse(args: Array<String>): Args? {
            var root: String? = null
            var node: String? = null
            val flags = mutableSetOf<String>()
            val words = mutableListOf<String>()
            var i = 0
            while (i < args.size) {
                when (val arg = args[i]) {
                    "--root" -> { root = args.getOrNull(i + 1) ?: return null; i += 2 }
                    "--node" -> { node = args.getOrNull(i + 1) ?: return null; i += 2 }
                    DUMP, DRY_RUN -> { flags += arg; i += 1 }
                    else -> { words += arg; i += 1 }
                }
            }
            val command = words.firstOrNull()?.takeIf { it in COMMANDS } ?: return null
            val rest = words.drop(1)
            val allowedFlags = when (command) {
                MODEL -> setOf(DUMP)
                EDIT -> setOf(DRY_RUN)
                else -> emptySet()
            }
            if (!allowedFlags.containsAll(flags) || (node != null && command != MODEL)) return null
            return when (command) {
                VALIDATE -> if (rest.isEmpty()) null else Args(command, rest, root)
                LIST_SCRIPTS -> if (rest.isNotEmpty() || root == null) null else Args(command, rest, root)
                EDIT -> if (rest.size !in 2..3) null else Args(command, rest.take(1), root, rest.drop(1), flags)
                UNDO -> if (rest.size != 2) null else Args(command, rest.take(1), root, rest.drop(1))
                MODEL -> if (rest.size != 1) null else Args(command, rest, root, flags = flags, node = node)
                else -> if (rest.size != 1) null else Args(command, rest, root)
            }
        }
    }
}

/**
 * One run of `xdl-lsp-client` against the server, from the reading of the input files to the result on
 * the two channels of [main]. [env] is the environment lookup [SocketPath] reads.
 */
private class Validator(private val env: (String) -> String? = System::getenv) {

    /**
     * The fix of a skew with the server of this run ([skewFix]). [run] sets it from the answer to `initialize`, before
     * a gate or [executeCommand] reads it.
     */
    private lateinit var fix: String

    /**
     * The exit code of the run of [args]: [EXIT_CLEAN], [EXIT_DIAGNOSTICS], [EXIT_TOOLING], [EXIT_REFUSED] or
     * [EXIT_STALE].
     */
    fun run(args: Args): Int {
        // Deliberate: a path the client cannot read is a failure, `cannot read file`, and the run
        // validates no file. It is not a diagnostic of the file; in the diagnostics array, a wrong path
        // would read as a problem of the file's content.
        val sources = LinkedHashMap<String, String>()
        for (file in args.files) {
            val text = runCatching { File(file).absoluteFile.readText() }.getOrElse {
                return fail("cannot read file", "$file: ${it.message ?: it.javaClass.simpleName}")
            }
            sources[file] = text
        }
        // `undo` puts back a text that this client kept, and runs with no server.
        if (args.command == UNDO) return undo(args.files.single(), sources.getValue(args.files.single()), args.positionals.single())
        val edit = if (args.command == EDIT) editRequest(args) ?: return fail("usage", USAGE) else null

        val key = SocketPath.workspaceKey(args.root, env = env)
        val socket = SocketPath.forKey(key, env)
        val channel = try {
            connectOrBoot(socket, key)
        } catch (e: Exception) {
            return fail("xdl-lsp server not available", e.message)
        }

        return channel.use { ch ->
            val client = NoopClient()
            val launcher = LSPLauncher.createClientLauncher(
                // Deliberate: LSP4J reads the `Content-Length` header one `read()` at a time, and each
                // unbuffered read on the channel is a system call. With the buffer on the channel
                // adapter, a header costs one read instead of one for each byte, about 25.
                client, BufferedInputStream(ChannelStreams.input(ch)), ChannelStreams.output(ch),
            )
            val server = launcher.remoteProxy
            val listening = launcher.startListening()
            try {
                val init = InitializeParams().apply {
                    // This block leaves out `processId`; see `main`. The workspace folder is the key
                    // directory, so that a `.xdl` resolves against the `.xdls` files the server scans
                    // from it.
                    workspaceFolders = listOf(WorkspaceFolder(File(key).toURI().toString(), "xdl"))
                    capabilities = ClientCapabilities()
                }
                val initialized = server.initialize(init).get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                fix = skewFix(socket, SocketPath.pidFileForKey(key, env), initialized?.serverInfo, ServerExecutable.path())
                val capabilities = initialized?.capabilities
                server.initialized(InitializedParams())
                if (args.command == MODEL || args.command == EDIT) {
                    failOnPlannerSkew(capabilities?.experimental)?.let { return@use it }
                }

                when (args.command) {
                    VALIDATE -> {
                        val out = mutableListOf<String>()
                        for (file in args.files) {
                            out += validateOne(server, file, sources.getValue(file))
                        }
                        println(Json.array(out))
                        if (out.isEmpty()) EXIT_CLEAN else EXIT_DIAGNOSTICS
                    }
                    LIST_SCRIPTS -> {
                        // The server reads the multiverse manifest, which it loads from `initialized` on its
                        // writer. The server answers a command only after the work queued before it has run.
                        // The client therefore sends it to a cold server with no warm-up.
                        val rootDir = File(args.root!!).absolutePath
                        emitExport(executeCommand(server, EXECUTE_COMMANDS.getValue(args.command), rootDir))
                    }
                    MODEL -> {
                        val file = args.files.single()
                        model(server, args, file, sources.getValue(file))
                    }
                    EDIT -> {
                        val file = args.files.single()
                        edit(server, file, sources.getValue(file), edit!!)
                    }
                    else -> {
                        val command = EXECUTE_COMMANDS.getValue(args.command)
                        val file = args.files.single()
                        emitExport(exportOne(server, command, file, sources.getValue(file)))
                    }
                }
            } catch (t: Throwable) {
                // This handler reports a failure during the exchange, such as a timeout, a refused request or a
                // dropped connection, with the exit code that `exitFor` gives. Uncaught, it would end the JVM with
                // status 1, `EXIT_DIAGNOSTICS`, which a caller with no JSON on standard output would read as "has
                // diagnostics".
                if (t is InterruptedException) Thread.currentThread().interrupt()
                val (summary, detail) = reasonFor(t)
                failWith(exitFor(args.command, t), summary, detail)
            } finally {
                // No `shutdown` or `exit`; see `main`.
                listening.cancel(true)
            }
        }
    }

    // region Output channels
    /**
     * The exit code of the export payload [result]. Prints the payload on standard output when it passes the gate
     * below. Every result of a `workspace/executeCommand` passes the gate before it reaches standard output, here or
     * through [failOnSkew] for `model --dump` and `edit`. [result] is never a refusal of the server, since
     * [executeCommand] throws for a refusal and [run] reports it ([reasonFor]).
     *
     * The gate is that a payload leads with `"format": N` ([Json.formatOf]) and N is
     * [Json.EXPORT_FORMAT]; else the run fails with [EXIT_TOOLING]. A user can install the client apart
     * from the server, and the client then starts whatever `xdl-lsp` is on `PATH` ([ServerExecutable]).
     * An older server can therefore answer a newer caller's question. The client would then print wrong output with
     * [EXIT_CLEAN], a failure a machine consumer cannot detect. The match is exact; an older, newer or
     * absent N is a skew to report, the policy of `MultiverseRead` in `:xdl-lsp-manifest`
     * (`docs/specs/multiverse-manifest.md` §6).
     *
     * It withholds a payload of another format. A payload that fails the gate must not be
     * on standard output for a caller to parse.
     *
     * Deliberate: the client names `InitializeResult.serverInfo` only in the detail of a skew ([skewFix]), and does
     * not use it as a second gate. It is a name and a version with no agreed meaning, and the server sends it once per
     * connection. The server may still answer one command in an older shape. The marker is part of the
     * payload it describes, and `serverInfo` would be a second source of truth about the shape of the
     * payload. The other gate of `model` and `edit`, [failOnPlannerSkew], answers another question: the
     * version of the planner's commands and of its model, which the marker does not describe.
     */
    private fun emitExport(result: String): Int {
        failOnSkew(result)?.let { return it }
        println(result)
        return EXIT_CLEAN
    }

    /**
     * The exit code of the skew failure when [result] fails the format gate of [emitExport], or null when it passes.
     * Prints the failure.
     */
    private fun failOnSkew(result: String): Int? {
        val format = Json.formatOf(result)
        return if (format == Json.EXPORT_FORMAT) null else fail("xdl-lsp export format mismatch", skewDetail(format))
    }

    /**
     * The exit code of the failure of `model` and `edit` when the server does not announce [EDIT_PLANNER] at
     * [EDIT_PLANNER_VERSION], or null when it does. Prints the failure. [experimental] is the
     * `capabilities.experimental` of the answer to `initialize`, and the rule of the versions is
     * `docs/specs/language-server.md` §7.4.
     *
     * Deliberate: the client gates before it sends a command, and not on the empty answer of a server with no planner
     * ([executeCommand]). A planner of another version answers the command, and only the announcement gives its
     * version.
     */
    private fun failOnPlannerSkew(experimental: Any?): Int? {
        val announced = announcedEntry(experimental, EDIT_PLANNER)
        val version = announced?.let(::integerVersion)
        return when {
            announced == null -> fail(
                "xdl-lsp has no edit planner",
                "the xdl-lsp server does not announce the feature $EDIT_PLANNER — $fix",
            )
            version == EDIT_PLANNER_VERSION -> null
            version == null -> fail(
                "xdl-lsp edit planner version mismatch",
                "the xdl-lsp server announces $EDIT_PLANNER as $announced, which is not a version that this client " +
                    "reads; this client reads version $EDIT_PLANNER_VERSION — $fix",
            )
            else -> {
                val side = if (version < EDIT_PLANNER_VERSION) "older" else "newer"
                fail(
                    "xdl-lsp edit planner version mismatch",
                    "the xdl-lsp server is $side than this client (it serves $EDIT_PLANNER version $version); " +
                        "this client reads version $EDIT_PLANNER_VERSION — $fix",
                )
            }
        }
    }

    /**
     * The entry of [feature] in the announcement in [experimental] (`docs/specs/language-server.md` §7.1), as the
     * server sent it, or null when the announcement has none.
     */
    private fun announcedEntry(experimental: Any?, feature: String): JsonElement? {
        val announcement = (experimental as? JsonObject)?.get(ANNOUNCEMENT_KEY) as? JsonObject ?: return null
        val features = announcement.get(FEATURES_KEY) as? JsonObject ?: return null
        return features.get(feature)
    }

    /**
     * The version that the announced [entry] gives, by the rule of `docs/specs/language-server.md` §7.4, or null when
     * it gives none: a fraction, a number outside the range of `Int`, or an entry that is not a number.
     */
    private fun integerVersion(entry: JsonElement): Int? {
        val number = (entry as? JsonPrimitive)?.takeIf { it.isNumber } ?: return null
        return try {
            number.asBigDecimal.intValueExact()
        } catch (_: ArithmeticException) {
            null
        } catch (_: NumberFormatException) {
            null
        }
    }

    /**
     * The exit code of a failure, [EXIT_TOOLING]. Prints the failure on standard error as
     * `xdl-lsp-client: <summary>`, and leaves standard output untouched. [detail] (a path and its read
     * error, a skew direction, an exception's message, the usage text) follows, its first line indented. With
     * [failWith], it is the only code of the client that writes to standard error, apart from the usage text of [main]
     * and the loss note of [edit].
     *
     * The summary is part of the output contract of the program, and a caller may branch on it.
     * `cannot read file` is a wrong path, and `xdl-lsp export format mismatch` a skew of the two
     * installs. A maintainer who changes a summary changes that contract.
     */
    private fun fail(summary: String, detail: String? = null): Int = failWith(EXIT_TOOLING, summary, detail)

    /** [fail] with the exit code [exit], such as [EXIT_REFUSED] or [EXIT_STALE]. */
    private fun failWith(exit: Int, summary: String, detail: String? = null): Int {
        System.err.println("$PROGRAM: $summary")
        if (!detail.isNullOrBlank()) System.err.println("  $detail")
        return exit
    }

    /**
     * The exit code of the failure [t] of [command]. A [ClientFailure] gives its code. Of the errors of the server,
     * `edit` exits with [EXIT_REFUSED] for a refusal, and `edit` and `model` with [EXIT_STALE] for a
     * `ContentModified`. Every other failure is [EXIT_TOOLING].
     *
     * TODO: Exit with a code other than [EXIT_STALE] when the server answers that it is still applying earlier
     * changes. Today every `ContentModified` of `edit` and `model` exits with [EXIT_STALE], which says that the file
     * changed. The caller then reads the file again and rebuilds its ops for a file that did not change.
     */
    private fun exitFor(command: String, t: Throwable): Int {
        for (c in causesOf(t)) {
            when (c) {
                is ClientFailure -> return c.exit
                is ResponseErrorException -> {
                    if (command != EDIT && command != MODEL) return EXIT_TOOLING
                    val error = c.responseError
                    return when {
                        error.code == ResponseErrorCode.ContentModified.value -> EXIT_STALE
                        command == EDIT && error.code == ResponseErrorCode.RequestFailed.value && isRefused(error.data) -> EXIT_REFUSED
                        else -> EXIT_TOOLING
                    }
                }
            }
        }
        return EXIT_TOOLING
    }

    /** Whether [data], the `data` of a `ResponseError`, is [REFUSED], as a string or as a gson primitive. */
    private fun isRefused(data: Any?): Boolean = when (data) {
        is String -> data == REFUSED
        is JsonPrimitive -> data.isString && data.asString == REFUSED
        else -> false
    }

    /**
     * The `(summary, detail)` [fail] prints for the failure [t].
     *
     * A [ResponseErrorException] is a refusal of the server (`ExportFailure` in `:xdl-lsp`). Its message
     * is the sentence for the user, so the summary is that message, unchanged. It arrives inside the
     * `ExecutionException` of `CompletableFuture.get`. A [ClientFailure] gives its pair. Any other
     * exception is an infrastructure failure (a timeout, a dropped connection, a bug). It gets a generic
     * summary, and the exception's message or, when it has none, its class name, as the detail.
     *
     * Deliberate: the pair holds no `ResponseError.data`. LSP4J's default handler stores a stack trace
     * there for a failure nobody planned for, and a refusal leaves it empty (`ExportFailure`) or holds
     * [REFUSED] (`ExtensionFailure.refused`).
     *
     * Deliberate: the pair holds no code of the `ResponseError`. [exitFor] reads the code, for the exit code.
     */
    private fun reasonFor(t: Throwable): Pair<String, String?> {
        for (c in causesOf(t)) {
            when (c) {
                is ResponseErrorException -> return c.responseError.message to null
                is ClientFailure -> return c.summary to c.detail
            }
        }
        return "xdl-lsp request failed" to (t.message ?: t.javaClass.simpleName)
    }

    /**
     * [t] and its causes, the first [CAUSE_DEPTH] of them.
     *
     * Deliberate: the walk is bounded, since a cause chain can refer to itself. A client that
     * hangs while wording a failure is worse than a generic wording.
     */
    private fun causesOf(t: Throwable): Sequence<Throwable> =
        generateSequence(t) { c -> c.cause.takeIf { it !== c } }.take(CAUSE_DEPTH)

    /**
     * The detail of the skew failure: which side is older, and the [fix]. A payload with no marker is
     * from a server older than this client, since the versioning starts at format 1. `MultiverseRead`
     * in `:xdl-lsp-manifest` reads an absent `formatVersion` as a skew too, with no direction
     * (`docs/specs/multiverse-manifest.md` §6).
     */
    private fun skewDetail(actual: Int?): String {
        val side = when {
            actual == null -> "the xdl-lsp server predates export versioning, so it is older than this client"
            actual < Json.EXPORT_FORMAT -> "the xdl-lsp server is older than this client (it sent format $actual)"
            else -> "the xdl-lsp server is newer than this client (it sent format $actual)"
        }
        return "$side; this client expects format ${Json.EXPORT_FORMAT} — $fix"
    }
    // endregion

    // region Document exchange
    /**
     * The result of [body] for the document [file], which is open with the text [text] while [body]
     * runs. Every verb that opens a document opens it here.
     *
     * The close is an optimization. The server closes the documents of a connection when it ends
     * (`SocketServer` in `:xdl-lsp`). The close here returns the document to disk at once instead of at
     * disconnect. Ignores a failure of the close, so that it does not hide what [body] threw.
     *
     * [text] is the content [run] read; nothing here reads the disk.
     */
    private fun <T> withOpenDocument(
        server: LanguageServer,
        file: File,
        text: String,
        body: (uri: String) -> T,
    ): T {
        val uri = file.toURI().toString()
        val languageId = if (file.path.endsWith(".xdls")) "xdls" else "xdl"
        server.textDocumentService.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, languageId, 1, text)))
        return try {
            body(uri)
        } finally {
            runCatching { server.textDocumentService.didClose(DidCloseTextDocumentParams(TextDocumentIdentifier(uri))) }
        }
    }

    /** The diagnostics of [file], as [toJson] renders them. */
    private fun validateOne(server: LanguageServer, file: String, text: String): List<String> {
        val path = File(file).absoluteFile
        return withOpenDocument(server, path, text) { uri ->
            val report = server.textDocumentService
                .diagnostic(DocumentDiagnosticParams(TextDocumentIdentifier(uri)))
                .get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            val items = report?.relatedFullDocumentDiagnosticReport?.items ?: emptyList()
            items.map { toJson(path.path, it) }
        }
    }

    /**
     * The result of the export [command] on [file].
     *
     * Deliberate: it pulls no diagnostic first. For `effective` and `explain`, the server evaluates the
     * document on its writer when it answers the command, from no evaluation cache
     * (`Coordinator.effectiveForExport` in `:xdl-lsp`). For `catalog`, the server evaluates nothing
     * (`Coordinator.handleCatalogJson`). A pull would cost an evaluation whose result nothing reads.
     *
     * It still sends the `didOpen`, since `effective` and `explain` read the text of the open buffer.
     */
    private fun exportOne(server: LanguageServer, command: String, file: String, text: String): String =
        withOpenDocument(server, File(file).absoluteFile, text) { uri -> executeCommand(server, command, uri) }

    /** The JSON string that the `workspace/executeCommand` [command] returns for the argument [arg]. */
    private fun executeCommand(server: LanguageServer, command: String, arg: String): String =
        executeCommand(server, command, listOf(arg))

    /**
     * The JSON string the `workspace/executeCommand` [command] returns for [arguments].
     *
     * @throws ClientFailure when the server returns no result, which is what `xdl-lsp` returns for a
     *   command it does not implement (`Coordinator.executeQueuedCommand` in `:xdl-lsp`). It is a skew
     *   that never reaches the format gate, since the command name is newer than the server. Its detail
     *   ends with the [fix].
     */
    private fun executeCommand(server: LanguageServer, command: String, arguments: List<Any>): String {
        val result = server.workspaceService
            .executeCommand(ExecuteCommandParams(command, arguments))
            .get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        return when (result) {
            is String -> result
            null -> throw ClientFailure(
                "xdl-lsp returned no result",
                "the xdl-lsp server answered $command with nothing, which is what a server that " +
                    "does not implement the command does — $fix",
            )
            else -> result.toString()
        }
    }
    // endregion

    // region Structured-edit verbs
    /** What `edit` sends: the ops as JSON text, the `textSha` that the caller gives or null, and whether to write. */
    private class EditRequest(val ops: String, val textSha: String?, val dryRun: Boolean)

    /**
     * The ops and the optional `textSha` of the `edit` [args], or null for a usage error. Reads the ops from standard
     * input when they are `-`. This function takes the argument of the shape [SHA] as the `textSha`, before or after
     * the ops, since agents write both orders.
     */
    private fun editRequest(args: Args): EditRequest? {
        val shas = args.positionals.filter { SHA.matches(it) }
        val others = args.positionals - shas.toSet()
        if (shas.size > 1 || others.size != 1) return null
        val ops = others.single().let { if (it == "-") System.`in`.bufferedReader().readText() else it }
        return EditRequest(ops, shas.singleOrNull(), DRY_RUN in args.flags)
    }

    /**
     * The exit code of `model` on [file]. Prints the model that the planner answers, or the subtree that `--node`
     * names. With `--dump`, it prints the text form after a `textSha <hash>` line, else the JSON payload.
     */
    private fun model(server: LanguageServer, args: Args, file: String, text: String): Int {
        val dump = DUMP in args.flags
        val result = withOpenDocument(server, File(file).absoluteFile, text) { uri ->
            executeCommand(server, if (dump) EDITOR_MODEL_DUMP else EDITOR_MODEL, listOfNotNull(uri, args.node))
        }
        if (!dump) return emitExport(result)
        failOnSkew(result)?.let { return it }
        val answer = JsonParser.parseString(result).asJsonObject
        print("textSha ${answer["textSha"].asString}\n${answer["dump"].asString}")
        return EXIT_CLEAN
    }

    /**
     * The exit code of `edit` on [file]. Has the server plan the ops of [request], and writes the result unless the
     * request is a dry run. Writes the file only while it still has the text that the server planned against, and
     * keeps the old text for `undo` when it can save it. Prints the answer of the server, without its `edits` and its
     * `textSha` when it writes the file. Names each loss on standard error too, with the `undo` that puts the file
     * back.
     */
    private fun edit(server: LanguageServer, file: String, text: String, request: EditRequest): Int {
        val path = File(file).absoluteFile
        val result = withOpenDocument(server, path, text) { uri ->
            executeCommand(server, PLAN_EDITS, listOf(uri, request.textSha ?: "", request.ops, request.dryRun))
        }
        failOnSkew(result)?.let { return it }
        val answer = JsonParser.parseString(result).asJsonObject
        if (request.dryRun) {
            println(GSON.toJson(answer))
            return EXIT_CLEAN
        }
        val textSha = answer["textSha"].asString
        val resultSha = answer["resultSha"].asString
        val disk = path.readText()
        if (sha256(disk) != textSha) {
            throw ClientFailure(
                "the document changed since its editor model was built",
                "$file changed while the edit was planned; nothing was written",
                EXIT_STALE,
            )
        }
        val edited = applyEdits(disk, answer.getAsJsonArray("edits"))
        if (sha256(edited) != resultSha) throw ClientFailure("the planned edits do not give the planned text", file)
        path.writeText(edited)
        runCatching { saveUndo(resultSha, disk) }
        answer.remove("edits")
        answer.remove("textSha")
        println(GSON.toJson(answer))
        val lost = answer.getAsJsonArray("lost")?.map { it.asString }.orEmpty()
        if (lost.isNotEmpty()) {
            System.err.println(
                "$PROGRAM: this change removed ${lost.joinToString("; ")}. If the user did not ask for that, tell them, " +
                    "and offer to restore the file: $PROGRAM undo $file $resultSha",
            )
        }
        return EXIT_CLEAN
    }

    /**
     * The exit code of `undo` on [file]. Puts [file] back as it was before the `edit` that wrote [resultSha], only
     * while [text], the text of the file now, is the result of that edit.
     */
    private fun undo(file: String, text: String, resultSha: String): Int {
        if (sha256(text) != resultSha) return failWith(EXIT_STALE, "the file changed after that edit; nothing restored", file)
        val saved = undoPath(resultSha)
        if (!Files.isRegularFile(saved)) return fail("no edit wrote this text; nothing to restore", file)
        val old = Files.readString(saved)
        File(file).absoluteFile.writeText(old)
        println(Json.obj("format" to Json.EXPORT_FORMAT.toString(), "restored" to "true", "textSha" to Json.string(sha256(old))))
        return EXIT_CLEAN
    }

    /** Where `undo` finds the text that the `edit` that wrote [resultSha] replaced, beside the client's sockets. */
    private fun undoPath(resultSha: String): Path = SocketPath.socketDir(env).resolve("undo").resolve(resultSha)

    private fun saveUndo(resultSha: String, old: String) {
        val path = undoPath(resultSha)
        Files.createDirectories(path.parent)
        Files.writeString(path, old)
    }

    /** [text] with [edits], `{range: [start, end], newText}` in UTF-16 offsets of [text], applied from the last. */
    private fun applyEdits(text: String, edits: JsonArray): String =
        edits.map { it.asJsonObject }
            .sortedByDescending { it.getAsJsonArray("range")[0].asInt }
            .fold(text) { acc, edit ->
                val range = edit.getAsJsonArray("range")
                acc.substring(0, range[0].asInt) + edit["newText"].asString + acc.substring(range[1].asInt)
            }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    // endregion

    // region Diagnostics as JSON
    /** The JSON object of the diagnostic [d] in the `validate` array. */
    private fun toJson(file: String, d: Diagnostic): String {
        val start = d.range.start
        val end = d.range.end
        val range = Json.obj(
            "line" to oneBased(start.line),
            "col" to oneBased(start.character),
            "endLine" to oneBased(end.line),
            "endCol" to oneBased(end.character),
        )
        return Json.obj(
            "file" to Json.string(file),
            "severity" to Json.string(severityName(d.severity)),
            "range" to range,
            "message" to Json.string(messageOf(d)),
            "source" to d.source?.let { Json.string(it) },
            "code" to codeOf(d)?.let { Json.string(it) },
        )
    }

    /** A 0-based LSP line or character as the 1-based number of the `file:line:col` convention. */
    private fun oneBased(position: Int): String = (position + 1).toString()

    private fun messageOf(d: Diagnostic): String {
        val m = d.message ?: return ""
        return if (m.isLeft) m.left else m.right?.value ?: ""
    }

    private fun codeOf(d: Diagnostic): String? {
        val c = d.code ?: return null
        return when {
            c.isLeft -> c.left
            c.isRight -> c.right?.toString()
            else -> null
        }
    }

    private fun severityName(s: DiagnosticSeverity?): String = when (s) {
        DiagnosticSeverity.Error -> "error"
        DiagnosticSeverity.Warning -> "warning"
        DiagnosticSeverity.Information -> "info"
        DiagnosticSeverity.Hint -> "hint"
        null -> "error"
    }
    // endregion

    // region Connection
    /**
     * A connection to the workspace socket [socket]. Starts the `xdl-lsp` of [ServerExecutable] with
     * `--socket` when nothing is listening, and records the process id (pid) of its JVM for a program that
     * stops the server ([SocketPath.pidFileForKey]).
     *
     * @throws IOException when it cannot create the socket directory or start the server
     *   (`ProcessBuilder.start`). Examples are a launcher beside the client that cannot be executed, and
     *   no `xdl-lsp` on `PATH` when none is beside the client. It also throws one when the started server
     *   exits before it listens, or when the server does not listen within [BOOT_TIMEOUT_MS].
     */
    private fun connectOrBoot(socket: Path, key: String): SocketChannel {
        val address = UnixDomainSocketAddress.of(socket)
        tryConnect(address)?.let { return it }

        // Two racing starts are safe, since the server binds first and deletes a socket file only when nothing
        // answers on it (`SocketServer` in `:xdl-lsp`).
        socket.parent?.let { Files.createDirectories(it) }
        val proc = ProcessBuilder(ServerExecutable.path(), "--socket", socket.toString())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        // An `xdl-lsp` that ignores `--socket` runs its server over standard input and output, and would
        // wait on an open standard input for the boot window. At the end of its input it exits at once, and
        // this function throws the skew failure with `SKEW_HINT` then, instead of after `BOOT_TIMEOUT_MS`.
        //
        // Deliberate: the client closes the pipe, and does not redirect standard input from `/dev/null`,
        // which Windows does not have.
        proc.outputStream.close()

        val deadline = System.currentTimeMillis() + BOOT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            tryConnect(address)?.let { channel ->
                // Deliberate: this loop records the process id (pid) only while this child is alive. A
                // connect also succeeds when another start won the bind race, with that start's pid in
                // the file already. The losing child exits, and its pid would orphan the winner at
                // teardown. The pid file is a convenience for the teardown, not a correctness input,
                // so the write is best effort.
                //
                // TODO: Record the pid only when this child is the server. A losing child that has
                // not exited yet passes `proc.isAlive` and writes its pid over the winner's.
                if (proc.isAlive) {
                    runCatching { Files.writeString(SocketPath.pidFileForKey(key, env), serverPid(proc).toString()) }
                }
                return channel
            }
            if (!proc.isAlive) {
                throw IOException("xdl-lsp exited before opening its socket at $socket — $SKEW_HINT")
            }
            Thread.sleep(BOOT_POLL_MS)
        }
        throw IOException("timed out waiting for xdl-lsp socket at $socket — $SKEW_HINT")
    }

    /**
     * The process id of the server's JVM ([SocketPath.pidFileForKey]). On Windows, [proc] is the `cmd.exe` that
     * runs `xdl-lsp.bat`, and the JVM is its child. Elsewhere the launcher script runs `java` with `exec`, and [proc]
     * is the JVM.
     */
    private fun serverPid(proc: Process): Long =
        proc.children()
            .filter { child -> child.info().command().map { File(it).name.startsWith("java", ignoreCase = true) }.orElse(false) }
            .findFirst()
            .map { it.pid() }
            .orElse(proc.pid())

    private fun tryConnect(address: UnixDomainSocketAddress): SocketChannel? = runCatching {
        SocketChannel.open(StandardProtocolFamily.UNIX).also { it.connect(address) }
    }.getOrNull()
    // endregion

    private companion object {
        /** The program name of the failure lines, the `applicationName` of the launcher script. */
        const val PROGRAM = "xdl-lsp-client"

        const val CAUSE_DEPTH = 8

        /** The writer of the answer of `edit`, in the server's layout: two-space indents, no HTML escapes. */
        val GSON = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

        const val BOOT_TIMEOUT_MS = 60_000L

        const val BOOT_POLL_MS = 150L

        const val REQUEST_TIMEOUT_SECONDS = 60L

        /**
         * The hint that [connectOrBoot] appends when a started server does not listen. Why such a server
         * is a skew is at [connectOrBoot].
         */
        const val SKEW_HINT = "check that xdl-lsp is new enough to support --socket"
    }
}
