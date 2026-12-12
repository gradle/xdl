package xdl.lsp.json

// The builders of the JSON trees of the exports, over the value model of `:xdl-json`. The file also holds the two nodes
// that more than one export writes, the provenance of a property and the contributors of a poison. `Json` holds the
// value model and the writer. A helper that only one serializer calls stays in that serializer.

import xdl.eval.CompositionRendering
import xdl.eval.PoisonContributor
import xdl.eval.Provenance
import xdl.eval.renderScopeLabel
import xdl.json.Json
import xdl.lsp.ExplainCommands

/** The object of [fields], less each field whose value is null, so that an absent fact has no field and no `null`. */
internal fun jobj(vararg fields: Pair<String, Json?>): Json.Obj =
    Json.Obj(fields.mapNotNull { (k, v) -> v?.let { k to it } })

/**
 * The root object of a JSON export: `"format"` with [ExplainCommands.EXPORT_FORMAT] first, then [fields].
 *
 * The payload of every export, and of an extension ([xdl.lsp.extension.ExtensionPayloads.export]), is built here, so
 * that each carries the version under one key at one position. The version is the first field, since a reader
 * probes it as a prefix of the text before it parses the payload (`Json.formatOf` in `:xdl-lsp-client`).
 */
internal fun exportObj(vararg fields: Pair<String, Json?>): Json.Obj =
    jobj("format" to jint(ExplainCommands.EXPORT_FORMAT), *fields)

internal fun jarr(items: List<Json>): Json.Arr = Json.Arr(items)
internal fun jstr(s: String): Json.Str = Json.Str(s)
internal fun jbool(b: Boolean): Json.Bool = Json.Bool(b)
internal fun jint(n: Int): Json.Num = Json.Num(n.toLong())

/**
 * The node of a [Provenance], which [EffectiveDefinitionJson] and [ContributionsJson] both write, so that they write it
 * alike. Its `label` is [CompositionRendering.provenanceLabel], the text of the dumps and of the hovers.
 */
internal fun provenanceJson(provenance: Provenance): Json = when (provenance) {
    Provenance.SchemaDefault -> jobj("kind" to jstr("schemaDefault"), "label" to jstr(CompositionRendering.provenanceLabel(provenance)))
    Provenance.Config -> jobj("kind" to jstr("config"), "label" to jstr(CompositionRendering.provenanceLabel(provenance)))
    Provenance.Composed -> jobj("kind" to jstr("composed"), "label" to jstr(CompositionRendering.provenanceLabel(provenance)))
    is Provenance.UserDefault -> jobj(
        "kind" to jstr("userDefault"),
        "layer" to jstr(provenance.layer),
        "scope" to jstr(renderScopeLabel(provenance.source)),
        "label" to jstr(CompositionRendering.provenanceLabel(provenance)),
    )
    // A preset's provenance (`docs/specs/presets-spec.md` §7) has the fields of a user default, at the definition
    // of the rule, and the name of the preset.
    is Provenance.Preset -> jobj(
        "kind" to jstr("preset"),
        "preset" to jstr(provenance.name),
        "layer" to jstr(provenance.layer),
        "scope" to jstr(renderScopeLabel(provenance.source)),
        "label" to jstr(CompositionRendering.provenanceLabel(provenance)),
    )
}

/**
 * The `contributors` array of a poison, which the three poison nodes of the exports write, so that they write it
 * alike. These nodes are a poisoned value and a poisoned map entry of [EffectiveDefinitionJson], and a poisoned cell
 * of [ContributionsJson].
 *
 * The node around it is each export's, since the two exports name it in their vocabularies. It is a value of `kind`
 * `poison` in the effective definition, and a contribution of `kind` `poisoned` in the contributions.
 */
internal fun poisonContributorsJson(contributors: List<PoisonContributor>): Json =
    jarr(contributors.map {
        jobj(
            "label" to jstr(it.label),
            "document" to it.documentName?.let(::jstr),
            "valueLiteral" to it.valueLiteral?.let(::jstr),
        )
    })
