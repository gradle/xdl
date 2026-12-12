package xdl.playground

// The validation of a schema and a configuration, and the composition and the evaluation of a configuration that the
// other functions of the facade share.

import xdl.defaults.DefaultsComposer
import xdl.defaults.DefaultsResolution
import xdl.defaults.presetResolver
import xdl.eval.EffectiveDefinitionDumper
import xdl.eval.EffectiveViewRenderer
import xdl.eval.EvaluationResult
import xdl.eval.Evaluator
import xdl.eval.RegistryBuildResult
import xdl.eval.RenderedEffectiveView
import xdl.eval.SchemaRegistry
import xdl.json.Json
import xdl.text.SourceMap

const val SCHEMA_DOC = "schema.xdls"
const val CONFIG_DOC = "config.xdl"

/**
 * The layer at which [documentResolution] composes the defaults and the presets of a configuration. It labels the
 * provenance of a default, as in `(playground default for extension hotReload)`.
 *
 * It is also the invoking layer of every preset that [evaluate] activates, since the invoking layer of
 * [xdl.defaults.presetResolver] is a layer of the resolution.
 */
const val PLAYGROUND_LAYER = "playground"

/**
 * A diagnostic of the schema or of the configuration. Its offsets count UTF-16 code units, as the index of a JS string
 * does. Its four line and column properties are all null when the facade has no source map of its document, and all
 * set otherwise.
 */
data class Diagnostic(
    /** [SEVERITY_ERROR] or [SEVERITY_WARNING]. */
    val severity: String,
    val message: String,
    val startOffset: Int,
    /** The offset after the last character of the range. */
    val endOffset: Int,
    /** The line of the start, counted from 1. */
    val line: Int? = null,
    /** The column of the start, counted from 1. */
    val column: Int? = null,
    /** The line of the end, counted from 1. */
    val endLine: Int? = null,
    /** The column of the end, counted from 1. */
    val endColumn: Int? = null,
)

const val SEVERITY_ERROR = "error"

const val SEVERITY_WARNING = "warning"

/**
 * The result of [validate]. Its [effective] and [effectiveView] are null when the schema does not build, when the
 * configuration does not parse, and when the evaluation builds no definition. They are partial where the evaluation
 * reports an error.
 */
data class ValidateResult(
    val schemaDiagnostics: List<Diagnostic>,
    val configDiagnostics: List<Diagnostic>,
    /** The dump of the effective definition ([EffectiveDefinitionDumper]). */
    val effective: String?,
    /** The effective view of the definition ([EffectiveViewRenderer]), with its provenance spans. */
    val effectiveView: RenderedEffectiveView? = null,
)

/**
 * The diagnostics of [schemaSource] and of [configSource], and the effective definition of the configuration under the
 * defaults and the presets that it declares ([documentResolution]). In the diagnostics of each document, those of the
 * composition of the defaults come before those of the evaluation.
 */
fun validate(schemaSource: String, configSource: String): ValidateResult {
    val schemaDiags = mutableListOf<Diagnostic>()
    val configDiags = mutableListOf<Diagnostic>()
    var effective: String? = null
    var effectiveView: RenderedEffectiveView? = null

    // This function parses the configuration whatever the state of the schema, so that its syntax errors show while
    // the schema does not build.
    val configParse = xdl.data.Parser.parse(CONFIG_DOC, configSource)
    if (configParse is xdl.data.ParseResult.Invalid) {
        for (e in configParse.errors) {
            configDiags += diag(SEVERITY_ERROR, e.loc, e.endLoc, e.message, configParse.sourceMap)
        }
    }

    val artifacts = schemaArtifacts(schemaSource)
    when (val schemaParse = artifacts.parse) {
        is xdl.schema.ParseResult.Invalid -> {
            for (e in schemaParse.errors) {
                schemaDiags += diag(SEVERITY_ERROR, e.loc, e.endLoc, e.message, schemaParse.sourceMap)
            }
        }
        is xdl.schema.ParseResult.Valid -> {
            when (val build = artifacts.build!!) {
                is RegistryBuildResult.Errors -> {
                    for (e in build.errors) {
                        schemaDiags += diag(SEVERITY_ERROR, e.loc, e.endLoc, e.message, build.schemaSourceMaps[e.documentName])
                    }
                }
                is RegistryBuildResult.Built -> {
                    val registry = build.registry
                    val schemaMaps = registry.schemaSourceMaps()
                    for (w in registry.warnings()) {
                        schemaDiags += diag(SEVERITY_WARNING, w.loc, w.endLoc, w.message, schemaMaps[w.documentName])
                    }
                    if (configParse is xdl.data.ParseResult.Valid) {
                        fun emit(severity: String, documentName: String, loc: Int, endLoc: Int, message: String) {
                            route(documentName, schemaDiags, configDiags) +=
                                diag(severity, loc, endLoc, message, mapFor(documentName, schemaMaps, configParse.sourceMap))
                        }
                        val resolution = documentResolution(registry, configParse.file)
                        val result = evaluate(registry, configParse.file, configParse.sourceMap, resolution)
                        // The errors and the warnings of the composition are on its environment, and the
                        // evaluation does not report them again. They come first, since the composition runs before
                        // the evaluation.
                        for (e in resolution.environment.errors) emit(SEVERITY_ERROR, e.documentName, e.loc, e.endLoc, e.message)
                        for (w in resolution.environment.warnings) emit(SEVERITY_WARNING, w.documentName, w.loc, w.endLoc, w.message)
                        for (e in result.errors) emit(SEVERITY_ERROR, e.documentName, e.loc, e.endLoc, e.message)
                        for (w in result.warnings) emit(SEVERITY_WARNING, w.documentName, w.loc, w.endLoc, w.message)
                        result.definition?.let {
                            effective = EffectiveDefinitionDumper.dump(it)
                            effectiveView = EffectiveViewRenderer.render(it)
                        }
                    }
                }
            }
        }
    }

    return ValidateResult(schemaDiags, configDiags, effective, effectiveView)
}

/** [validate] as JSON. It writes the dump of the effective definition, and not its effective view. */
fun validateToJson(schemaSource: String, configSource: String): String {
    val result = validate(schemaSource, configSource)
    val entries = mutableListOf<Pair<String, Json>>(
        "schemaDiagnostics" to Json.Arr(result.schemaDiagnostics.map { renderDiag(it) }),
        "configDiagnostics" to Json.Arr(result.configDiagnostics.map { renderDiag(it) }),
    )
    result.effective?.let { entries += "effective" to Json.Str(it) }
    return Json.Obj(entries).render()
}

/**
 * The defaults and the presets that [file] declares, composed at [PLAYGROUND_LAYER] with no other document. The
 * environment of the result holds the errors and the warnings of the composition.
 */
internal fun documentResolution(registry: SchemaRegistry, file: xdl.data.ast.ConfigFile): DefaultsResolution =
    DefaultsComposer.resolve(
        registry,
        DefaultsComposer.extract(CONFIG_DOC, file, registry),
        layer = PLAYGROUND_LAYER,
        presetInputs = DefaultsComposer.extractPresets(CONFIG_DOC, file, registry),
    )

internal fun evaluate(
    registry: SchemaRegistry,
    file: xdl.data.ast.ConfigFile,
    sourceMap: SourceMap,
    resolution: DefaultsResolution,
): EvaluationResult =
    Evaluator.evaluate(
        registry, file, sourceMap,
        defaults = resolution.environment,
        defaultsRuleResolver = resolution.ruleResolver,
        presetResolver = resolution.presetResolver(PLAYGROUND_LAYER),
    )

private fun route(documentName: String, schema: MutableList<Diagnostic>, config: MutableList<Diagnostic>): MutableList<Diagnostic> =
    if (documentName == SCHEMA_DOC) schema else config

private fun mapFor(documentName: String, schemaMaps: Map<String, SourceMap>, configMap: SourceMap): SourceMap? =
    if (documentName == SCHEMA_DOC) schemaMaps[documentName] else configMap

private fun diag(severity: String, loc: Int, endLoc: Int, message: String, map: SourceMap?): Diagnostic {
    if (map == null) return Diagnostic(severity, message, loc, endLoc)
    val start = map.resolve(loc.coerceIn(0, map.sourceLength))
    val end = map.resolve(endLoc.coerceIn(0, map.sourceLength))
    return Diagnostic(severity, message, loc, endLoc, start.line, start.column, end.line, end.column)
}

private fun renderDiag(d: Diagnostic): Json {
    val entries = mutableListOf<Pair<String, Json>>(
        "severity" to Json.Str(d.severity),
        "message" to Json.Str(d.message),
        "startOffset" to Json.Num(d.startOffset.toLong()),
        "endOffset" to Json.Num(d.endOffset.toLong()),
    )
    if (d.line != null) {
        entries += "line" to Json.Num(d.line.toLong())
        entries += "column" to Json.Num(d.column!!.toLong())
        entries += "endLine" to Json.Num(d.endLine!!.toLong())
        entries += "endColumn" to Json.Num(d.endColumn!!.toLong())
    }
    return Json.Obj(entries)
}
