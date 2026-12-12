package xdl.eval

import xdl.annotations.StableContract
import xdl.eval.internal.CONFIG_DOCUMENT_NAME
import xdl.text.SourceLocation
import xdl.text.locationPrefix
import xdl.text.SourceMap as DataSourceMap
import xdl.text.SourceMap as SchemaSourceMap

/**
 * The text form of located diagnostics, a `file:line:column:message` line for each, where `file` is the document name
 * of the diagnostic. It sorts the lines by line, by column and by message, and ends each with a newline. The text is
 * empty when there is no diagnostic.
 */
object EvalErrorFormatter {
    /**
     * The text of the [errors] of an evaluation. It locates an error in the configuration ([configSourceMap]) when its
     * document is [CONFIG_DOCUMENT_NAME], and otherwise in the schema that its document names.
     *
     * @throws IllegalStateException when [schemaSourceMaps] has no source map for the schema of an error.
     * @throws IllegalArgumentException when the offset of an error is outside the source of its document.
     */
    fun format(
        errors: List<EvalError>,
        configSourceMap: DataSourceMap,
        schemaSourceMaps: Map<String, SchemaSourceMap> = emptyMap(),
    ): String = formatLocated(errors, EvalError::loc, EvalError::documentName, EvalError::message, configOrSchema(configSourceMap, schemaSourceMaps))

    /**
     * The text of the [errors] of a registry build. The caller passes no source map of a configuration, since a
     * registry build reads no configuration.
     *
     * @throws IllegalStateException when [schemaSourceMaps] has no source map for the document of an error.
     * @throws IllegalArgumentException when the offset of an error is outside the source of its document.
     */
    @StableContract
    fun formatSchemaErrors(
        errors: List<EvalError>,
        schemaSourceMaps: Map<String, SchemaSourceMap>,
    ): String = formatLocated(errors, EvalError::loc, EvalError::documentName, EvalError::message) { doc, loc ->
        val sm = schemaSourceMaps[doc] ?: error("no source map registered for documentName '$doc'")
        sm.resolve(loc)
    }

    /**
     * The text of [warnings].
     *
     * @throws IllegalStateException when [schemaSourceMaps] has no source map for the document of a warning.
     * @throws IllegalArgumentException when the offset of a warning is outside the source of its document.
     */
    fun formatWarnings(
        warnings: List<RegistryWarning>,
        schemaSourceMaps: Map<String, SchemaSourceMap>,
    ): String = formatLocated(warnings, RegistryWarning::loc, RegistryWarning::documentName, RegistryWarning::message) { doc, loc ->
        val sm = schemaSourceMaps[doc] ?: error("no source map registered for documentName '$doc'")
        sm.resolve(loc)
    }

    /**
     * The text of the [warnings] of an evaluation ([EvaluationResult.warnings]).
     *
     * @throws IllegalStateException when [schemaSourceMaps] has no source map for the schema of a warning.
     * @throws IllegalArgumentException when the offset of a warning is outside the source of its document.
     */
    fun formatConfigWarnings(
        warnings: List<EvalWarning>,
        configSourceMap: DataSourceMap,
        schemaSourceMaps: Map<String, SchemaSourceMap> = emptyMap(),
    ): String = formatLocated(warnings, EvalWarning::loc, EvalWarning::documentName, EvalWarning::message, configOrSchema(configSourceMap, schemaSourceMaps))

    private fun configOrSchema(
        configSourceMap: DataSourceMap,
        schemaSourceMaps: Map<String, SchemaSourceMap>,
    ): (String, Int) -> SourceLocation = { doc, loc ->
        if (doc == CONFIG_DOCUMENT_NAME) {
            configSourceMap.resolve(loc)
        } else {
            val sm = schemaSourceMaps[doc] ?: error("no source map registered for documentName '$doc'")
            sm.resolve(loc)
        }
    }

    private inline fun <T> formatLocated(
        items: List<T>,
        getLoc: (T) -> Int,
        getDoc: (T) -> String,
        getMsg: (T) -> String,
        resolve: (doc: String, loc: Int) -> SourceLocation,
    ): String {
        if (items.isEmpty()) return ""
        return items
            .map {
                val pos = resolve(getDoc(it), getLoc(it))
                val msg = getMsg(it)
                Triple(pos.line, pos.column, msg) to "${locationPrefix(getDoc(it), pos)}:$msg"
            }
            .sortedWith(compareBy({ it.first.first }, { it.first.second }, { it.first.third }))
            .joinToString("\n", postfix = "\n") { it.second }
    }
}
