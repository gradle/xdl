package xdl.lsp.json

import xdl.eval.*
import xdl.json.Json
import xdl.lsp.DefaultsPosition

/**
 * The `xdl.contributionsJson` export: for each property of an [EffectiveDefinition], the contributions of the
 * defaults that its cell holds in a [DefaultsEnvironment], and the provenance of its value. A scalar cell holds its
 * resolved default. A container cell holds the points of its contributions, in the order of the fold, from the lowest
 * priority up. The contributions include a default that the written value shadows, so that a reader finds a written
 * value that already equals a default.
 *
 * The walk reads the cells by position, as the explanation of a value does ([DefaultsPosition],
 * `docs/specs/composable-defaults-spec.md` §7.2).
 *
 * A property is keyed by its dotted path, such as `server.port`, or `dependencies.impl` in an extension, so that a
 * reader looks it up directly. A step into a container is in brackets: `deps["groovy"].version` for a map entry, and
 * `deps[0].version` for a list element. The key of an entry is its `.xdl` literal. A key of each primitive kind then
 * reads as one value, and a `.` in a string key is not a separator. The index of an element is its index in the
 * composed elements of [EffectiveDefinitionJson], from 0.
 *
 * A property with no default has its entry too, with no contribution and with its winner. "No default" is then an
 * answer, and not a missing key.
 */
object ContributionsJson {

    fun serialize(definition: EffectiveDefinition, defaults: DefaultsEnvironment): String {
        val out = mutableListOf<Pair<String, Json>>()
        // The path of positions starts at the top-level body.
        walkRecord(definition.record, prefix = "", enclosing = null, stepName = null, defaults, out)
        return exportObj(
            "blockName" to jstr(definition.blockName),
            "root" to jstr(definition.root.qname.last),
            "properties" to Json.Obj(out),
        ).render() + "\n"
    }

    /**
     * Adds to [out] the entries of the properties of [record], then those of the body of each activated extension.
     *
     * [enclosing] and [stepName] are the position of the body as [DefaultsPosition] takes it. Both are null where a
     * new path starts (`docs/specs/composable-defaults-spec.md` §7.2), at the top-level body and at each container
     * element. The dotted key [prefix] is the reader's address, and the position is the key of the environment's
     * cells, two readings of one walk. The type of the body is not that key, since a leaf that a rule
     * `t { dep { … } }` writes is at `(T, [dep:Dep])`.
     */
    private fun walkRecord(
        record: EffectiveRecord,
        prefix: String,
        enclosing: ActivationPath?,
        stepName: String?,
        defaults: DefaultsEnvironment,
        out: MutableList<Pair<String, Json>>,
    ) {
        val owner = record.type as? ExtensibleScope
        val position = DefaultsPosition.bodyAt(enclosing, stepName, record.type)
        val cells = DefaultsPosition.cellsReaching(defaults, position, owner)
        for (property in record.properties) {
            val path = dottedPath(prefix, property.name)
            out += path to propertyNode(property, cells[property.name])
            descend(property.value, path, position, property.name, defaults, out)
        }
        for (ext in record.activeExtensions) {
            val path = dottedPath(prefix, ext.blockName)
            // An activation is a step of this body's path, and starts no new path.
            walkRecord(ext.record, path, position, ext.blockName, defaults, out)
        }
    }

    /** [prefix] followed by the record step [name]; only [name] at the top-level body, whose [prefix] is empty. */
    private fun dottedPath(prefix: String, name: String): String = if (prefix.isEmpty()) name else "$prefix.$name"

    /**
     * Adds to [out] the entries of the records in [value], directly for a record, and through a container for a
     * record in a `[String: Dep]` entry or a `[Dep]` element. Each container adds a step in brackets to [path], and the
     * steps nest, such as `deps["groovy"].transitive[0].name`.
     *
     * Each shape of container has one arm, [EffectiveSequence] or [EffectiveAssociation], which a plain container and
     * a composed one both are, so that both are walked alike.
     *
     * Deliberate: the walk has no filter by origin (`configOriginOnly`, `docs/specs/effective-view.md` §8.2). It maps a
     * node to a path, and never to a range of the document. An entry that the defaults contribute is one that this
     * export must keep.
     *
     * An [EffectiveDefaultsEntry], a rule in a `[default]` or `[String: default]` property, ends the walk, as it does
     * for [xdl.eval.children]. A rule's body is a contribution, and its properties are not effective values of this
     * document.
     *
     * [enclosing] and [stepName] are as for [walkRecord]. The walk passes null for both at the step in brackets, since
     * a container element starts a new path at its record type (`docs/specs/composable-defaults-spec.md` §7.2).
     */
    private fun descend(
        value: EffectiveValue,
        path: String,
        enclosing: ActivationPath?,
        stepName: String?,
        defaults: DefaultsEnvironment,
        out: MutableList<Pair<String, Json>>,
    ) {
        when (value) {
            is EffectiveRecord -> walkRecord(value, path, enclosing, stepName, defaults, out)
            is EffectiveContainerContribution -> descend(value.project(), path, enclosing, stepName, defaults, out)
            is EffectiveSequence -> {
                val values = value.values
                for (i in values.indices) descend(values[i], "$path[$i]", null, null, defaults, out)
            }
            is EffectiveAssociation -> {
                val keys = value.keys
                val values = value.values
                for (i in values.indices) {
                    val step = "$path[${CompositionRendering.mapKeyLiteral(keys[i])}]"
                    val entryValue = values[i]
                    // A null value is a `PoisonedMapEntry` (`docs/specs/composable-defaults-spec.md` §6.4), with no
                    // record to walk. Its key still has an entry (`poisonedEntryNode`).
                    if (entryValue == null) out += step to poisonedEntryNode(value, i)
                    else descend(entryValue, step, null, null, defaults, out)
                }
            }
            // A primitive, a poison and a rule's body end the walk.
            else -> {}
        }
    }

    /**
     * The entry of the [PoisonedMapEntry] at [index], with its poison as a `poisoned` contribution ([poisonNode]) and
     * no `winner`, since no value resolved. An entry with no `winner` then differs from an entry with no contribution.
     */
    private fun poisonedEntryNode(association: EffectiveAssociation, index: Int): Json {
        val entry = (association as? EffectiveComposedMap)?.entries?.getOrNull(index) as? PoisonedMapEntry
        return jobj(
            "type" to (association.type as? ResolvedMap)?.let { jstr(renderTypeName(it.value)) },
            "contributions" to jarr(listOfNotNull(entry?.let { poisonNode(it.detail, it.contributors) })),
        )
    }

    private fun propertyNode(property: EffectiveProperty, cell: DefaultsCell?): Json = jobj(
        "type" to jstr(renderTypeName(property.type)),
        "winner" to provenanceJson(property.provenance),
        "contributions" to jarr(contributionsOf(property, cell)),
    )

    /**
     * The contributions of [property]: those of [cell], and a `poisoned` contribution when the value is an
     * [EffectivePoison] that [cell] is not. The poison of a leaf in a map value is in the cell of the container, and
     * not in a cell of the leaf (`docs/specs/composable-defaults-spec.md` §6.4). Without this contribution, the leaf
     * would have a winner and no contribution, for a value that did not resolve.
     */
    private fun contributionsOf(property: EffectiveProperty, cell: DefaultsCell?): List<Json> {
        val fromCell = cell?.let(::contributionsFor) ?: emptyList()
        val poison = property.value as? EffectivePoison
        return if (poison == null || cell is PoisonedCell) fromCell
        else fromCell + poisonNode(poison.detail, poison.contributors)
    }

    private fun contributionsFor(cell: DefaultsCell): List<Json> = when (cell) {
        is ResolvedDefault -> listOf(jobj(
            "kind" to jstr("default"),
            "layer" to jstr(cell.layer),
            "scope" to jstr(renderScopeLabel(cell.source)),
            "value" to jstr(compact(cell.value)),
            "document" to jstr(cell.documentName),
        ))
        is UnionCell -> listOf(jobj(
            "kind" to jstr("default"),
            "layer" to jstr(cell.layer),
            "scope" to jstr(renderScopeLabel(cell.source)),
            "branch" to jstr(renderTypeName(cell.branch)),
            "value" to cell.scalarValue?.let { jstr(compact(it)) },
            "document" to jstr(cell.documentName),
        ))
        is RecordPresenceCell -> listOf(jobj(
            "kind" to jstr("presence"),
            "layer" to jstr(cell.layer),
            "scope" to jstr(renderScopeLabel(cell.source)),
            "document" to jstr(cell.documentName),
        ))
        is PoisonedCell -> listOf(poisonNode(cell.detail, cell.contributors))
        is ListComposedCell ->
            cell.cellPoison?.let { listOf(poisonNode(it.detail, it.contributors)) }
                ?: cell.origins.indices.map { i -> containerPointNode(cell.origins[i], listOps(cell.descriptors[i])) }
        is MapComposedCell ->
            cell.cellPoison?.let { listOf(poisonNode(it.detail, it.contributors)) }
                ?: cell.origins.indices.map { i -> containerPointNode(cell.origins[i], mapOps(cell.descriptors[i])) }
    }

    private fun containerPointNode(origin: ContainerOrigin, ops: Json): Json = jobj(
        "kind" to jstr("container"),
        "layer" to jstr(origin.layer),
        "rank" to jint(origin.rank),
        "document" to jstr(origin.documentName),
        "scope" to jstr(renderScopeLabel(origin.scope)),
        "ops" to ops,
    )

    private fun listOps(d: ListDescriptor): Json = jobj(
        "seed" to d.seed?.let { jstr(it.name.lowercase()) },
        "seedElements" to elems(d.seedElements),
        "prepend" to elems(d.prepend),
        "append" to elems(d.append),
        "remove" to elems(d.remove),
    )

    private fun mapOps(d: MapDescriptor): Json = jobj(
        "seed" to d.seed?.let { jstr(it.name.lowercase()) },
        "seedKeys" to keys(d.seedEntries.map { it.first }),
        "put" to keys(d.put.map { it.first }),
        "remove" to keys(d.removeKeys),
    )

    /** The literals of [values], or null when there is none, so that an op record holds only the ops it has. */
    private fun elems(values: List<EffectiveValue>): Json? =
        values.takeIf { it.isNotEmpty() }?.let { jarr(it.map { v -> jstr(compact(v)) }) }

    private fun keys(values: List<EffectiveValue>): Json? =
        values.takeIf { it.isNotEmpty() }?.let { jarr(it.map { v -> jstr(CompositionRendering.mapKeyLiteral(v)) }) }

    /**
     * A poison as a contribution of `kind` `poisoned`, beside `default`, `presence` and `container`
     * ([poisonContributorsJson]).
     */
    private fun poisonNode(detail: String, contributors: List<PoisonContributor>): Json = jobj(
        "kind" to jstr("poisoned"),
        "detail" to jstr(detail),
        "contributors" to poisonContributorsJson(contributors),
    )

    /**
     * The literal of a contribution's value. A compound value is [CompositionRendering.compactValue], which writes a
     * record as `{...}`, and the export of the effective definition holds the whole value.
     */
    private fun compact(value: EffectiveValue): String =
        (value as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) } ?: CompositionRendering.compactValue(value)
}
