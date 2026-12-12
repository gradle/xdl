package xdl.lsp

import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode

/**
 * The names and the arguments of the `workspace/executeCommand` commands that explain the values of a configuration:
 * two that give a text, and the four JSON exports. The arguments are flat primitives, as for [InlayHintCommands],
 * and [JsonArgs] reads them.
 */
internal object ExplainCommands {

    /** `xdl.explainValue`, the text that explains the value of the property at a position and the defaults it reads. */
    const val EXPLAIN_VALUE = "xdl.explainValue"

    /** `xdl.showEffectiveDefinition`, the effective view of a document (`docs/specs/effective-view.md`). */
    const val SHOW_EFFECTIVE_DEFINITION = "xdl.showEffectiveDefinition"

    // region JSON exports
    // Each export takes one string, the URI of a document, or the path of a build's root for `LIST_SCRIPTS_JSON`. It
    // returns its payload as JSON text, for a program to read, where the commands above give a text for a person.

    /** `xdl.effectiveJson`, the effective definition of a document ([xdl.lsp.json.EffectiveDefinitionJson]). */
    const val EFFECTIVE_JSON = "xdl.effectiveJson"

    /**
     * `xdl.contributionsJson`, the contributions of the defaults to the properties of a document
     * ([xdl.lsp.json.ContributionsJson]).
     */
    const val CONTRIBUTIONS_JSON = "xdl.contributionsJson"

    /** `xdl.catalogJson`, the declarations of the universe of a document ([xdl.lsp.json.CatalogJson]). */
    const val CATALOG_JSON = "xdl.catalogJson"

    /** `xdl.listScriptsJson`, the `.gradle.xdl` scripts of the root build, the settings script first. */
    const val LIST_SCRIPTS_JSON = "xdl.listScriptsJson"

    /**
     * The version of the shape of the JSON exports, which each payload carries as its first field, `"format": N`
     * ([xdl.lsp.json.exportObj]). It is a version of compatibility for a reader of the payloads, and not a count of
     * their changes. It changes when a field is removed, renamed or given another type or meaning. It also changes
     * when the grammar of a key or of a value changes so that a reading of the payload breaks. It does not change for
     * a new field or a new entry, which a reader skips. The first version is 1.
     *
     * A reader accepts only this version, and reports any other as a skew. With a version that changes only at a
     * break, a refusal is always a real incompatibility. A reader stays valid across the releases that add fields.
     * The authority is this constant, and `Json.EXPORT_FORMAT` in `:xdl-lsp-client` mirrors it as a value.
     *
     * Deliberate: the rule is not that of `xdl.lsp.manifest.FORMAT_VERSION`, which changes at any change of shape.
     * The reader of a universe document decodes a typed model, where an unknown field has no place. A change of
     * shape changes the content address of the document anyway. A reader of these payloads reads them as JSON, where
     * an unknown key costs nothing.
     *
     * It is beside the names of the commands, so that a change to an export and the change of version it requires
     * are made at one place.
     */
    const val EXPORT_FORMAT = 3

    /**
     * Every JSON export, which [Capabilities.BUILT_IN_COMMANDS] advertises. A new export joins this list, and its
     * constant is named `*_JSON`, as the others are.
     */
    val JSON_EXPORTS = listOf(EFFECTIVE_JSON, CONTRIBUTIONS_JSON, CATALOG_JSON, LIST_SCRIPTS_JSON)

    // endregion

    /**
     * The string of an argument list of one string, as [SHOW_EFFECTIVE_DEFINITION] and every JSON export take, or
     * null for any other list.
     */
    fun parseSingleString(arguments: List<Any?>?): String? {
        if (arguments == null || arguments.size != 1) return null
        return JsonArgs.readString(arguments[0])
    }

    /** The arguments of [EXPLAIN_VALUE]. */
    data class ExplainValueArgs(val uri: String, val position: Position)

    /** The arguments of [EXPLAIN_VALUE] at [position] in [uri]: `[uri, line, character]`. */
    fun explainValueArgs(uri: String, position: Position): List<Any> =
        listOf(uri, position.line, position.character)

    fun parseExplainValueArgs(arguments: List<Any?>?): ExplainValueArgs? {
        if (arguments == null || arguments.size != 3) return null
        val uri = JsonArgs.readString(arguments[0]) ?: return null
        val line = JsonArgs.readInt(arguments[1]) ?: return null
        val character = JsonArgs.readInt(arguments[2]) ?: return null
        return ExplainValueArgs(uri, Position(line, character))
    }

    /** The arguments of [SHOW_EFFECTIVE_DEFINITION] for [uri], which [parseSingleString] reads. */
    fun showEffectiveDefinitionArgs(uri: String): List<Any> = listOf(uri)
}

/**
 * The failures of a JSON export ([ExplainCommands.JSON_EXPORTS]). The request completes exceptionally with a
 * [ResponseErrorException], and every export fails through this object, so that all fail alike.
 *
 * Deliberate: an export that has no answer fails the request, and gives no payload that holds an error. The success
 * of a request then carries only a payload with its version ([ExplainCommands.EXPORT_FORMAT]). A reader that got a
 * payload got an answer, with no test of its keys. A client gets an error with a code.
 *
 * The message of a failure is part of the contract, since a reader may branch on its text. `reasonFor` in the
 * `Main.kt` of `:xdl-lsp-client` prints it unchanged.
 *
 * Deliberate: the error has no `data`. LSP4J's handler of an unexpected failure puts a stack trace there. A `data`
 * then marks a failure that nobody planned for, and a client prints no stack trace for a refusal.
 */
internal object ExportFailure {

    /**
     * Fails with `InvalidParams`, the code of JSON-RPC for a request with no usable argument. [what] names the missing
     * argument, such as `"document uri"`.
     *
     * @throws ResponseErrorException at every call.
     */
    fun missingArgument(what: String): Nothing =
        fail(ResponseErrorCode.InvalidParams, "missing $what argument")

    /**
     * Fails with `RequestFailed`, the code of LSP 3.17 for a valid request that the server cannot answer, which
     * [Rename] refuses with too. The document is unknown, is not a `.xdl`, or has no effective definition, such as
     * after a parse error or with no root for its top-level body.
     *
     * @throws ResponseErrorException at every call.
     */
    fun noEffectiveDefinition(): Nothing =
        fail(ResponseErrorCode.RequestFailed, "no effective definition for this document")

    private fun fail(code: ResponseErrorCode, message: String): Nothing =
        throw ResponseErrorException(ResponseError(code, message, null))
}
