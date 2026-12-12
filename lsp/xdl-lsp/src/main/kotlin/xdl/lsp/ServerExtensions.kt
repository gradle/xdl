package xdl.lsp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import xdl.lsp.extension.ExtensionContext
import xdl.lsp.extension.ServerExtension

/**
 * The [ServerExtension]s that this server carries, and the server's side of their contract: which extension
 * answers which command, the context that each is initialized with, and the re-evaluation hook. Any thread
 * reads it with no coordination, since it is fixed at construction.
 */
internal class ServerExtensions(val all: List<ServerExtension>) {

    /**
     * Each extension command, mapped to the extension that answers it. A command that is built in, or that two
     * extensions declare, is rejected.
     */
    private val byCommand: Map<String, ServerExtension> = buildMap {
        for (extension in all) {
            for (command in extension.commands) {
                require(command !in Capabilities.BUILT_IN_COMMANDS) {
                    "server extension ${extension.javaClass.name} declares '$command', a command of the server's own"
                }
                val previous = put(command, extension)
                require(previous == null) {
                    "server extensions ${previous!!.javaClass.name} and ${extension.javaClass.name} both declare '$command'"
                }
            }
        }
    }

    /** Every extension command, in the order the extensions declare them; advertised beside the server's own. */
    val commands: List<String> = all.flatMap { it.commands }

    /**
     * Every feature of the extensions, mapped to its version; see [ServerExtension.features].
     *
     * Deliberate: two extensions that announce one feature at two versions fail the construction, and neither version
     * wins. See `docs/specs/language-server.md` §7.2.
     */
    val features: Map<String, Int> = buildMap {
        val announcedBy = mutableMapOf<String, ServerExtension>()
        for (extension in all) {
            for ((feature, version) in extension.features) {
                val previous = put(feature, version)
                require(previous == null || previous == version) {
                    "server extensions ${announcedBy.getValue(feature).javaClass.name} and ${extension.javaClass.name} " +
                        "announce the feature '$feature' at versions $previous and $version"
                }
                announcedBy.putIfAbsent(feature, extension)
            }
        }
    }

    /** The extension answering [command]; null for any command that is not an extension's. */
    fun extensionFor(command: String?): ServerExtension? = command?.let { byCommand[it] }

    /** Initializes every extension with [initializationOptions] and with [window], the client connected now. */
    fun initialize(initializationOptions: Any?, window: WindowClient) {
        if (all.isEmpty()) return
        val context = Context(initializationOptions, window)
        all.forEach { it.initialize(context) }
    }

    /** Calls [ServerExtension.onReevaluated] of every extension for the open configuration [uri]. */
    fun reevaluated(uri: String) {
        all.forEach { it.onReevaluated(uri) }
    }

    /** The items of every extension for the completion [position], in the order of [all]. */
    fun completeValue(position: xdl.lsp.extension.ValueCompletion): List<org.eclipse.lsp4j.CompletionItem> =
        if (all.isEmpty()) emptyList() else all.flatMap { it.completeValue(position) }

    /** The class names of the extensions, for the `init:` log line. */
    fun names(): List<String> = all.map { it.javaClass.name }

    /** The context of one `initialize`, over its options and the client connected now. */
    private class Context(private val options: Any?, private val window: WindowClient) : ExtensionContext {
        override fun option(name: String): Any? = when (options) {
            is JsonObject -> options.get(name)?.let(::plain)
            is Map<*, *> -> options[name]
            else -> null
        }

        override fun notify(method: String, params: Any?) = window.notify(method, params)

        /**
         * [element] as plain Kotlin values, as an in-process client sends them. A whole number in the range of
         * `Long` is a `Long`, and any other number is a `Double`.
         */
        private fun plain(element: JsonElement): Any? = when (element) {
            is JsonObject -> element.entrySet().associate { (k, v) -> k to plain(v) }
            is JsonArray -> element.map(::plain)
            is JsonPrimitive -> when {
                element.isBoolean -> element.asBoolean
                element.isString -> element.asString
                else -> element.asNumber.let { n ->
                    val d = n.toDouble()
                    if (d.isWholeInLongRange()) d.toLong() else d
                }
            }
            else -> null
        }

        private fun Double.isWholeInLongRange(): Boolean =
            this == Math.rint(this) && !isInfinite() && this >= Long.MIN_VALUE && this <= Long.MAX_VALUE
    }

    companion object {
        val NONE = ServerExtensions(emptyList())
    }
}
