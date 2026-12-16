package xdl.lsp.extension

import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import xdl.annotations.StableContract
import xdl.defaults.PresetTable
import xdl.eval.EvalError
import xdl.eval.EvaluationResult
import xdl.eval.RegistryWarning
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedType
import xdl.eval.SchemaRegistry
import xdl.json.Json
import xdl.lsp.ExplainCommands
import xdl.lsp.ExportFailure
import xdl.lsp.JsonArgs
import xdl.lsp.SchemaIndex
import xdl.lsp.json.exportObj
import java.util.ServiceLoader

/**
 * A feature that the server carries only when it is on the classpath. [discover] finds it with
 * [ServiceLoader] (`META-INF/services/xdl.lsp.extension.ServerExtension`). The regular `xdl-lsp` package
 * carries one, the edit planner of `:xdl-lsp-planner`. A host adds the jars of any other feature to the classpath of
 * the server.
 *
 * An extension can do only what this interface and the views passed to it allow:
 *
 * - answer its `workspace/executeCommand` commands ([execute]);
 * - announce the custom features that it serves ([features]);
 * - read an open document for a command ([WriterView]);
 * - be told that an open configuration was evaluated again with no edit of it ([onReevaluated]);
 * - add items to a completion at a value ([completeValue]);
 * - read its initialization options and send notifications to the client ([ExtensionContext]).
 *
 * It has no reference to the coordinator.
 */
@StableContract
interface ServerExtension {

    /**
     * The `workspace/executeCommand` commands this extension answers. The server advertises them in
     * `executeCommandProvider` only while the extension is present. The server rejects a command that is a
     * built-in command of the server or a command of another extension.
     */
    val commands: List<String>

    /**
     * The custom features that this extension serves, each name mapped to its version. The server announces them in
     * its answer to `initialize` (`docs/specs/language-server.md` §7.1). A version rises only with a change that breaks
     * a client of the feature (§7.4). The server fails at its start when two extensions announce one feature at two
     * versions (§7.2).
     */
    val features: Map<String, Int> get() = emptyMap()

    /**
     * Initializes the extension with [context], at each `initialize` request and before the server answers
     * it. The warm socket server receives one `initialize` for each connection. The extension may keep
     * [context], which reads the options of this initialization and sends notifications to the client
     * connected now.
     */
    fun initialize(context: ExtensionContext) {}

    /**
     * The result of [command], one of [commands], as it is sent to the client. The server calls it on its
     * writer thread, after the writer has run every task queued before the request. Every request of the
     * server that reads its state waits in the same way. For a degraded answer, it throws through
     * [ExtensionFailure], which fails the request with that error.
     *
     * [server] reads the state of the server at the time of the call. It must not be kept after the call,
     * or used from another thread.
     */
    fun execute(command: String, arguments: List<Any?>, server: WriterView): Any?

    /**
     * Handles a new evaluation of the open configuration [uri] that no edit of [uri] caused. The new evaluation is
     * against a rebuilt universe or another universe, or with defaults recomposed after an edit of a defaults
     * host or a plugin descriptor.
     *
     * The server calls it on the thread that committed the outcome of that evaluation, after the commit. From
     * then on, [execute] reads the new state of the document. It must not block that thread.
     */
    fun onReevaluated(uri: String) {}

    /**
     * The items this extension adds to a completion at a value in a `.xdl` configuration, after the
     * server's items. The server calls it on the thread that answers the request, with the universe that
     * the server's items are read from. It must not block, and must keep nothing of [position]. At a
     * position that is not the extension's, it returns no items.
     */
    fun completeValue(position: ValueCompletion): List<CompletionItem> = emptyList()

    companion object {
        /** The extensions on [loader]'s classpath, in the order [ServiceLoader] finds them. */
        fun discover(loader: ClassLoader = ServerExtension::class.java.classLoader): List<ServerExtension> =
            ServiceLoader.load(ServerExtension::class.java, loader).toList()
    }
}

/**
 * A completion at a value in the configuration [uri]. [property] is the property whose value the cursor is
 * in, and [type] is the type at the cursor, such as the element type inside a list. The server reads both
 * against [registry] and [index], as for the items of the server ([xdl.lsp.Completions.ValueSlot]).
 *
 * [symbolRange] is the symbol literal typed so far, from its `:` to the cursor, or null outside a symbol
 * literal. Every item at the position replaces that range, as the server's items do.
 */
@StableContract
class ValueCompletion(
    val uri: String,
    val property: ResolvedProperty,
    val type: ResolvedType,
    val registry: SchemaRegistry,
    val index: SchemaIndex,
    val symbolRange: Range?,
)

/** What an extension keeps from `initialize`: its options, and the client connected now. */
interface ExtensionContext {

    /**
     * The `initializationOptions` entry [name], decoded to plain Kotlin values (maps, lists, strings, numbers
     * and booleans); null when absent.
     */
    fun option(name: String): Any?

    /** The boolean `initializationOptions` entry [name]; [default] when absent or not a boolean. */
    @StableContract
    fun booleanOption(name: String, default: Boolean = false): Boolean = option(name) as? Boolean ?: default

    /** Sends the notification [method] with [params] to the connected client; nothing when no client is connected. */
    fun notify(method: String, params: Any?)
}

/** The state of the server as a command reads it on the writer, valid only during [ServerExtension.execute]. */
@StableContract
interface WriterView {

    /**
     * The open `.xdl` configuration [uri] as the server holds it now, with the client's latest text; null
     * for any other document, a closed configuration included.
     */
    fun config(uri: String): ConfigDocument?
}

/** A configuration document as the server holds it now. */
interface ConfigDocument {
    val uri: String
    val text: String

    /** The SHA-256 of [text]'s UTF-8 bytes, as lowercase hex. */
    val textSha: String

    val parse: xdl.data.ParseResult

    /**
     * The inputs that the document is evaluated with now: its universe, the defaults that reach it and the
     * presets it may use. They are gathered as for the server's evaluation of the document.
     */
    fun prepare(): PreparedConfig
}

/** What a configuration is evaluated with, gathered by [ConfigDocument.prepare]. */
interface PreparedConfig {
    val registry: SchemaRegistry
    val index: SchemaIndex

    /** The presets the document may use, from the defaults hosts that reach it. */
    val presets: PresetTable

    /**
     * The contributions of the other documents that [presets] was composed from, where the server keeps them. An
     * extension reads in their rules which preset an inherited value invokes where it is defined. The rules of the
     * document are not among them, since its text holds them.
     */
    val presetSources: List<xdl.defaults.Contribution> get() = emptyList()

    /** The errors of the defaults composition that are located in the rules written in this document. */
    val defaultsErrors: List<EvalError>

    /** The W-class warnings of the defaults composition that are located in the rules written in this document. */
    val defaultsWarnings: List<RegistryWarning>

    /** The evaluation of the document's text, as the server evaluates it; null when the text does not parse. */
    fun evaluate(): EvaluationResult?

    /** The evaluation of [file], a text that is not the document's, with the inputs of [evaluate]. */
    fun evaluateText(file: xdl.data.ast.ConfigFile, sourceMap: xdl.text.SourceMap): EvaluationResult
}

/**
 * The failures of an extension's command. Each function throws, and the request fails with its error, as the JSON
 * exports of the server fail ([ExportFailure]). The `data` of the error is empty, except for [refused].
 */
object ExtensionFailure {

    /**
     * Fails with `InvalidParams` and the message "missing [what] argument", when no argument is usable.
     *
     * @throws ResponseErrorException at every call.
     */
    fun missingArgument(what: String): Nothing = ExportFailure.missingArgument(what)

    /**
     * Fails with `RequestFailed`, when the document is unknown, not a `.xdl`, or has no effective definition.
     *
     * @throws ResponseErrorException at every call.
     */
    fun noEffectiveDefinition(): Nothing = ExportFailure.noEffectiveDefinition()

    /**
     * Fails with `InvalidParams` and [message], when an argument is present but not usable.
     *
     * @throws ResponseErrorException at every call.
     */
    fun invalidArgument(message: String): Nothing = fail(ResponseErrorCode.InvalidParams, message)

    /**
     * Fails with `ContentModified` and [message], when the request is about a text the server no longer holds.
     *
     * @throws ResponseErrorException at every call.
     */
    fun contentModified(message: String): Nothing = fail(ResponseErrorCode.ContentModified, message)

    /**
     * Fails with `RequestFailed`, [message] and the `data` [REFUSED], when the command is valid and the extension
     * refuses it. That `data` marks a refusal among the failures for a client, since `RequestFailed` is also the code
     * of [noEffectiveDefinition].
     *
     * @throws ResponseErrorException at every call.
     */
    fun refused(message: String): Nothing = fail(ResponseErrorCode.RequestFailed, message, REFUSED)

    /**
     * The `data` of the error with which [refused] fails. The authority is this constant, and `REFUSED` in `Main.kt` of
     * `:xdl-lsp-client` mirrors it as a value.
     */
    const val REFUSED = "refused"

    private fun fail(code: ResponseErrorCode, message: String, data: Any? = null): Nothing =
        throw ResponseErrorException(ResponseError(code, message, data))
}

/** The server's conventions for an extension's command arguments and results. */
object ExtensionPayloads {

    /** The format marker every JSON payload of the server leads with (`"format": N`). */
    const val EXPORT_FORMAT: Int = ExplainCommands.EXPORT_FORMAT

    /** A JSON payload: `"format"` first, then [fields] (a null value is left out), rendered. */
    fun export(vararg fields: Pair<String, Json?>): String = exportObj(*fields).render()

    /**
     * [argument] as a string, from a string passed in process or a gson string `JsonPrimitive` sent over the wire,
     * or null for any other argument.
     */
    fun string(argument: Any?): String? = JsonArgs.readString(argument)

    /**
     * [argument] as JSON text, or null for an argument of another kind. A string is taken as it is. A gson
     * element that is not a primitive, as sent over the wire, and a `Map`, as passed in process, are
     * serialized.
     */
    fun jsonText(argument: Any?): String? = when (argument) {
        is com.google.gson.JsonElement -> if (argument.isJsonPrimitive) JsonArgs.readString(argument) else argument.toString()
        is Map<*, *> -> com.google.gson.Gson().toJson(argument)
        else -> JsonArgs.readString(argument)
    }
}
