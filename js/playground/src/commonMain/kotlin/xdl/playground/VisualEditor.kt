package xdl.playground

// The model and the edit plans of the visual editor (`docs/specs/visual-editor-model.md`,
// `docs/specs/visual-editor-edits.md`), by `EditorModelBuilder` and `EditPlanner`, which the language server runs for
// `xdl.editorModel` and `xdl.planEdit`. They take the registry and the index of the session. The facade evaluates a
// configuration under the defaults and the presets that it declares (`documentResolution`).
//
// Neither answer has the `textSha` of the server, since the facade plans against the text that it is given. A refusal
// is an `{"error": "<reason>"}` object, since the facade has no channel for an LSP error.

import xdl.data.ast.ConfigFile
import xdl.defaults.PresetTable
import xdl.editor.EditPlanner
import xdl.editor.EditorModelBuilder
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpJson
import xdl.editor.model.EditPlan
import xdl.editor.model.EditorModel
import xdl.editor.model.EditorModelJson
import xdl.eval.EvaluationResult
import xdl.eval.SchemaRegistry
import xdl.json.Json
import xdl.json.JsonParseException
import xdl.text.SourceMap

/** The answer of [editorModel]: the model, or the reason that there is none. */
sealed interface EditorModelResult {
    data class Model(val model: EditorModel) : EditorModelResult

    data class Unavailable(val reason: String) : EditorModelResult
}

/**
 * The visual editor's model of [configSource] against [schemaSource]. It is [EditorModelResult.Unavailable] when the
 * schema does not build, or when the configuration does not parse. The reason for the second is that of the server,
 * [NO_DEFINITION]. A configuration that parses but selects no root has a model in the state
 * `ModelState.NO_DEFINITION`, as the server answers.
 *
 * It gives the model builder no errors or warnings of the composition of the defaults, which the server gives it
 * (`docs/specs/visual-editor-model.md` §8.5 and §11). The model then shows none of them.
 */
fun editorModel(schemaSource: String, configSource: String): EditorModelResult {
    val registry = schemaArtifacts(schemaSource).registry ?: return EditorModelResult.Unavailable(SCHEMA_DOES_NOT_BUILD)
    val parsed = xdl.data.Parser.parse(CONFIG_DOC, configSource) as? xdl.data.ParseResult.Valid
        ?: return EditorModelResult.Unavailable(NO_DEFINITION)
    val resolution = documentResolution(registry, parsed.file)
    val result = evaluate(registry, parsed.file, parsed.sourceMap, resolution)
    val index = schemaArtifacts(schemaSource).index
    // With the presets of the configuration, the builder reads a block that invokes one of them as an activation, such
    // as `fast {}` for `fast: hotReload { … }`.
    return EditorModelResult.Model(EditorModelBuilder.build(registry, parsed.file, parsed.sourceMap, result, index, presets = resolution.presets))
}

/** [editorModel] as JSON: the object of [EditorModelJson], or `{"error": "<reason>"}`. */
fun editorModelToJson(schemaSource: String, configSource: String): String =
    when (val r = editorModel(schemaSource, configSource)) {
        is EditorModelResult.Model -> EditorModelJson.encode(r.model).render()
        is EditorModelResult.Unavailable -> errorJson(r.reason)
    }

/**
 * The plan of [op] against [configSource]: the planner's edits, or its refusal. It is [EditPlan.Refused] when the
 * schema does not build. The planner checks its plan by evaluating the edited text. Each evaluation composes the
 * defaults and the presets of that text again, since an edit can change those that the configuration declares.
 */
fun planEdit(schemaSource: String, configSource: String, op: EditOp): EditPlan {
    val artifacts = schemaArtifacts(schemaSource)
    val registry = artifacts.registry ?: return EditPlan.Refused(SCHEMA_DOES_NOT_BUILD)
    // Without the presets of the configuration, the planner does not read an invocation of a preset as an activation.
    // A `set` inside the block that it activates would then write a second, plain block beside it. That block would
    // replace the bundle of the preset, and the check would refuse the edit (`docs/specs/visual-editor-edits.md` §4).
    val presets = (xdl.data.Parser.parse(CONFIG_DOC, configSource) as? xdl.data.ParseResult.Valid)
        ?.let { documentResolution(registry, it.file).presets } ?: PresetTable.EMPTY
    return EditPlanner.plan(
        registry, configSource, op,
        { file, sourceMap -> evaluateWithOwnDefaults(registry, file, sourceMap) },
        artifacts.index,
        presets,
    )
}

/**
 * [planEdit] over the wire forms of [EditOpJson]. The answer is the plan in its wire form, or
 * `{"error": "<reason>"}` when [opJson] is not a valid op or the plan is refused.
 */
fun planEditToJson(schemaSource: String, configSource: String, opJson: String): String {
    val op = try {
        EditOpJson.decode(Json.parse(opJson)).getOrElse { return errorJson(it.message ?: "invalid op") }
    } catch (e: JsonParseException) {
        return errorJson("the op is not JSON: ${e.message}")
    }
    return when (val plan = planEdit(schemaSource, configSource, op)) {
        is EditPlan.Planned -> EditOpJson.encode(plan).render()
        is EditPlan.Refused -> errorJson(plan.reason)
    }
}

private fun evaluateWithOwnDefaults(registry: SchemaRegistry, file: ConfigFile, sourceMap: SourceMap): EvaluationResult =
    evaluate(registry, file, sourceMap, documentResolution(registry, file))

private fun errorJson(reason: String): String = Json.Obj(listOf("error" to Json.Str(reason))).render()

/**
 * The reason of the server for a document with no effective definition (`ExtensionFailure.noEffectiveDefinition` in
 * `:xdl-lsp`).
 */
private const val NO_DEFINITION = "no effective definition for this document"
private const val SCHEMA_DOES_NOT_BUILD = "the schema does not build"
