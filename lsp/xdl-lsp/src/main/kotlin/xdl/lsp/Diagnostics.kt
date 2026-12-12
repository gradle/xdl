package xdl.lsp

import com.google.gson.JsonElement
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Range
import xdl.eval.DiagnosticData
import xdl.eval.EvalError
import xdl.eval.EvalWarning
import xdl.eval.PoisonContributor
import xdl.eval.RegistryWarning
import xdl.text.ParseError
import xdl.text.SourceMap

/**
 * The mapping from the errors and warnings of `:xdl-schema`, `:xdl-data` and `:xdl-eval` to LSP `Diagnostic`s, and the
 * readers of their `data` payloads. A range spans the producer's `(loc, endLoc)`, so that the editor underlines the
 * whole token, name or node, and not one column.
 */
internal object Diagnostics {

    const val SOURCE_XDL_PARSE = "xdl-parse"
    const val SOURCE_XDLS_PARSE = "xdls-parse"
    const val SOURCE_XDL_EVAL = "xdl-eval"

    /** The field of a `Diagnostic.data` payload that names its [PayloadKind]. */
    private const val KIND = "kind"

    /**
     * The `kind` discriminators of a `Diagnostic.data` payload, one for each [DiagnosticData] variant.
     * [dataPayload] writes them, and each reader tests for the kind it reads.
     */
    private object PayloadKind {
        const val CONFLICTING_DEFAULTS = "conflicting-defaults"
        const val SUGGESTIONS = "suggestions"
        const val MISSING_PROPERTY = "missing-property"
        const val AMBIGUOUS_BRANCHES = "ambiguous-branches"
        const val UNRESOLVED_REFERENCE = "unresolved-reference"
    }

    // region Diagnostics from the producers

    /**
     * The diagnostic of a parse error of either language, with no code, under [source], [SOURCE_XDL_PARSE] or
     * [SOURCE_XDLS_PARSE].
     */
    fun fromParseError(error: ParseError, sourceMap: SourceMap, source: String): Diagnostic =
        diagnostic(error.loc, error.endLoc, error.message, DiagnosticSeverity.Error, source, sourceMap)

    fun fromEvalError(error: EvalError, sourceMap: SourceMap): Diagnostic =
        diagnostic(error.loc, error.endLoc, error.message, DiagnosticSeverity.Error, SOURCE_XDL_EVAL, sourceMap, error.code).apply {
            error.data?.let { data = dataPayload(it) }
        }

    fun fromRegistryWarning(warning: RegistryWarning, sourceMap: SourceMap): Diagnostic =
        diagnostic(warning.loc, warning.endLoc, warning.message, DiagnosticSeverity.Warning, SOURCE_XDL_EVAL, sourceMap, warning.code)

    /**
     * The diagnostic of [warning], as [fromRegistryWarning] gives it, at [range] of a document other than the document
     * of its `(loc, endLoc)`, with [message]. A plugin's warning of a conflict or an interposition is located in the
     * plugin's descriptor. The settings document shows it at a range of its own (`pluginsBlockRange` in
     * `Coordinator.kt`). With [message], a caller names the origin of the warning when its text does not
     * (`reanchoredMessage` in `Coordinator.kt`).
     */
    fun fromRegistryWarningAt(warning: RegistryWarning, range: Range, message: String = warning.message): Diagnostic =
        Diagnostic(range, message, DiagnosticSeverity.Warning, SOURCE_XDL_EVAL).apply {
            warning.code?.let { setCode(it) }
        }

    /**
     * The diagnostic of a warning of an evaluation (`EvaluationResult.warnings`), such as
     * `W-COMPOSE-NONEMPTY-EMPTY-SEED` (`docs/specs/composable-defaults-spec.md` §4), and not of the registry build
     * ([fromRegistryWarning]).
     */
    fun fromEvalWarning(warning: EvalWarning, sourceMap: SourceMap): Diagnostic =
        diagnostic(warning.loc, warning.endLoc, warning.message, DiagnosticSeverity.Warning, SOURCE_XDL_EVAL, sourceMap, warning.code)

    /**
     * The diagnostic from [loc] to before [endLoc], with the producer's [code] ([xdl.eval.DiagnosticCodes]) when it has
     * one.
     */
    private fun diagnostic(
        loc: Int,
        endLoc: Int,
        message: String,
        severity: DiagnosticSeverity,
        source: String,
        sourceMap: SourceMap,
        code: String? = null,
    ): Diagnostic =
        Diagnostic(Positions.rangeFor(loc, endLoc, sourceMap), message, severity, source).apply {
            if (code != null) setCode(code)
        }

    /**
     * The `Diagnostic.data` of [data], a map that gson writes as a JSON object. It maps [KIND] to the [PayloadKind] of
     * the variant, and each field of the variant to its value, under its name in [DiagnosticData]. The quick fixes
     * read it back with the readers below, and not from the message. The `when` has no `else`, so that a new variant
     * of [DiagnosticData] is a compile error until it is mapped here.
     */
    private fun dataPayload(data: DiagnosticData): Map<String, Any> = when (data) {
        is DiagnosticData.ConflictingDefaults -> mapOf(
            KIND to PayloadKind.CONFLICTING_DEFAULTS,
            "property" to data.property,
            "candidates" to data.candidates,
            "escapes" to data.escapes,
            // The producer fills `path`, `contributors` and `detail` for an omitted property only
            // (`DiagnosticData.ConflictingDefaults.path`). The effective view reads them back to mark the property
            // (`docs/specs/effective-view.md` §3.6).
            "path" to data.path,
            "contributors" to data.contributors.map { c ->
                buildMap<String, Any> {
                    put("label", c.label)
                    c.documentName?.let { put("documentName", it) }
                    put("loc", c.loc)
                    put("endLoc", c.endLoc)
                    c.valueLiteral?.let { put("valueLiteral", it) }
                }
            },
            "detail" to data.detail,
        )
        is DiagnosticData.Suggestions -> mapOf(
            KIND to PayloadKind.SUGGESTIONS,
            "suggestions" to data.suggestions,
        )
        is DiagnosticData.MissingProperty -> mapOf(
            KIND to PayloadKind.MISSING_PROPERTY,
            "property" to data.property,
            "owner" to data.owner,
        )
        is DiagnosticData.AmbiguousBranches -> mapOf(
            KIND to PayloadKind.AMBIGUOUS_BRANCHES,
            "branches" to data.branches,
        )
        is DiagnosticData.UnresolvedReference -> buildMap {
            put(KIND, PayloadKind.UNRESOLVED_REFERENCE)
            put("name", data.name)
            // `suggestions` is written only when it is not empty. The payload of a reference with no suggestion is
            // then the payload of a server that writes no such field.
            if (data.suggestions.isNotEmpty()) put("suggestions", data.suggestions)
        }
    }

    // endregion

    // region Reading a diagnostic

    /**
     * The text of the message of [diagnostic], which LSP4J types as `Either<String, MarkupContent>`. The server writes
     * plain text, and a markup message gives its value.
     */
    fun messageText(diagnostic: Diagnostic): String {
        val msg = diagnostic.message
        return if (msg.isLeft) msg.left else msg.right.value
    }

    /**
     * The string code of [diagnostic], or null for a diagnostic with no code, such as a parse error, or with a numeric
     * code. LSP4J types the code as `Either<String, Int>`.
     */
    fun codeOf(diagnostic: Diagnostic): String? = diagnostic.code?.let { if (it.isLeft) it.left else null }

    /**
     * Whether [diag] is a diagnostic of the evaluation, under [SOURCE_XDL_EVAL], with [severity], and with one of
     * [codes] when [codes] is not empty. The quick fixes of an evaluation diagnostic test it first, so that each takes
     * a diagnostic by the same rule. With [codes], a diagnostic with no code gets no action. A fix then reads the code
     * and the payload of the diagnostic, and never its message, whose wording can change.
     */
    fun isEvalDiagnostic(
        diag: Diagnostic,
        severity: DiagnosticSeverity,
        vararg codes: String,
    ): Boolean {
        if (diag.source != SOURCE_XDL_EVAL) return false
        if (diag.severity != severity) return false
        if (codes.isEmpty()) return true
        val code = codeOf(diag) ?: return false
        return code in codes
    }

    // endregion

    // region The conflict payload

    /**
     * The payload of a `conflicting-defaults` [data], or null for a payload of another kind or with no `property`
     * string. [data] has either shape of the region "The other payloads and the field readers". A list that the
     * payload lacks reads as empty, and so does an absent `detail`.
     */
    fun readConflictDiagnosticData(data: Any?): ConflictDiagnosticInfo? {
        if (kindOf(data) != PayloadKind.CONFLICTING_DEFAULTS) return null
        val property = asString(data, "property") ?: return null
        return ConflictDiagnosticInfo(
            property = property,
            escapes = asStringList(data, "escapes"),
            candidates = asStringList(data, "candidates"),
            path = asStringList(data, "path"),
            contributors = asObjectList(data, "contributors").mapNotNull(::contributorFrom),
            detail = asString(data, "detail") ?: "",
        )
    }

    /**
     * The [PoisonContributor] of one item of `contributors`, in either shape, or null when it has no `label`. An
     * absent field takes the value that the producer gives it when absent.
     */
    private fun contributorFrom(item: Any?): PoisonContributor? {
        val label = asString(item, "label") ?: return null
        fun int(key: String): Int? = when (item) {
            is Map<*, *> -> (item[key] as? Number)?.toInt()
            is JsonElement -> item.takeIf { it.isJsonObject }?.asJsonObject?.get(key)
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
            else -> null
        }
        return PoisonContributor(
            label = label,
            documentName = asString(item, "documentName"),
            loc = int("loc") ?: -1,
            endLoc = int("endLoc") ?: -1,
            valueLiteral = asString(item, "valueLiteral"),
        )
    }

    // endregion

    // region The other payloads and the field readers
    // Each reader of a field takes two shapes of a payload. A quick fix gets the `Map` of `dataPayload` from a client
    // in the same process, and a gson `JsonElement` from the wire. The other payloads are flat, a `kind`
    // and one or two fields.

    private fun kindOf(data: Any?): String? = asString(data, KIND)

    private fun asString(data: Any?, key: String): String? = when (data) {
        is Map<*, *> -> data[key] as? String
        is JsonElement -> data.takeIf { it.isJsonObject }?.asJsonObject?.get(key)
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        else -> null
    }

    private fun asStringList(data: Any?, key: String): List<String> = when (data) {
        is Map<*, *> -> (data[key] as? List<Any?>)?.mapNotNull { it as? String } ?: emptyList()
        is JsonElement -> data.takeIf { it.isJsonObject }?.asJsonObject?.get(key)
            ?.takeIf { it.isJsonArray }?.asJsonArray
            ?.mapNotNull { item -> item.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString }
            ?: emptyList()
        else -> emptyList()
    }

    /** The items of the list [key] of [data], each in its shape, for [contributorFrom] to read. */
    private fun asObjectList(data: Any?, key: String): List<Any> = when (data) {
        is Map<*, *> -> (data[key] as? List<Any?>)?.filterNotNull() ?: emptyList()
        is JsonElement -> data.takeIf { it.isJsonObject }?.asJsonObject?.get(key)
            ?.takeIf { it.isJsonArray }?.asJsonArray?.toList() ?: emptyList()
        else -> emptyList()
    }

    /** The suggestions of a [DiagnosticData.Suggestions] payload, or null for a payload of another kind. */
    fun readSuggestions(data: Any?): List<String>? =
        if (kindOf(data) == PayloadKind.SUGGESTIONS) asStringList(data, "suggestions") else null

    /**
     * The property and the owner of a [DiagnosticData.MissingProperty] payload, or null for a payload of another kind
     * or with no `property` string. An absent `owner` reads as empty.
     */
    fun readMissingProperty(data: Any?): MissingPropertyInfo? {
        if (kindOf(data) != PayloadKind.MISSING_PROPERTY) return null
        val property = asString(data, "property") ?: return null
        val owner = asString(data, "owner") ?: ""
        return MissingPropertyInfo(property, owner)
    }

    /** The tied branches of a [DiagnosticData.AmbiguousBranches] payload, or null for a payload of another kind. */
    fun readAmbiguousBranches(data: Any?): List<String>? =
        if (kindOf(data) == PayloadKind.AMBIGUOUS_BRANCHES) asStringList(data, "branches") else null

    /**
     * The name of a [DiagnosticData.UnresolvedReference] payload, or null for a payload of another kind or with no
     * `name` string. It reads no `suggestions`, which [readUnresolvedReferenceSuggestions] reads, since the import of
     * the name and its replacement are two fixes of one diagnostic.
     */
    fun readUnresolvedReference(data: Any?): String? =
        if (kindOf(data) == PayloadKind.UNRESOLVED_REFERENCE) asString(data, "name") else null

    /**
     * The suggestions of a [DiagnosticData.UnresolvedReference] payload, or null for a payload of another kind. They
     * are empty for a payload with no `suggestions`, so that empty is a reference with no suggestion, and null is
     * another kind.
     */
    fun readUnresolvedReferenceSuggestions(data: Any?): List<String>? =
        if (kindOf(data) == PayloadKind.UNRESOLVED_REFERENCE) asStringList(data, "suggestions") else null

    // endregion
}

/**
 * The payload of a `conflicting-defaults` diagnostic, as [Diagnostics.readConflictDiagnosticData] reads it back. Its
 * fields are those of [DiagnosticData.ConflictingDefaults].
 */
internal data class ConflictDiagnosticInfo(
    val property: String,
    val escapes: List<String>,
    val candidates: List<String> = emptyList(),
    val path: List<String> = emptyList(),
    val contributors: List<PoisonContributor> = emptyList(),
    val detail: String = "",
)

/**
 * The payload of a `missing-property` diagnostic, as [Diagnostics.readMissingProperty] reads it back
 * ([DiagnosticData.MissingProperty]).
 */
internal data class MissingPropertyInfo(
    val property: String,
    val owner: String,
)
