package xdl.editor

import xdl.eval.ContainerContribution
import xdl.eval.EffectiveValue
import xdl.eval.ListComposedCell
import xdl.eval.ListDescriptor
import xdl.eval.MapComposedCell
import xdl.eval.MapDescriptor
import xdl.eval.MapValueContribution
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.SchemaRegistry
import xdl.eval.SeedOp

/**
 * The ops of a [ContainerContribution], and the text in which they are written in a rule body
 * (`docs/specs/visual-editor-edits.md` §8.3c). The model shows a preset's contribution under a reference as op
 * nodes, and `clearPreset` writes the same ops as the rule's or the document's own. A contribution has at most one
 * seed-setting op, a `seed`, a `reset` or a `restrict` (`docs/specs/composable-defaults-spec.md` §0).
 */
internal object ContributionLiterals {

    /** One op of a contribution, with its [name], the literal of its [payload], and the payload's [items]. */
    class Op(val name: String, val payload: String, val items: List<Item>)

    /**
     * One item of an op's payload: a list element's literal, or a map entry's key and value literals. [effective] is
     * the value that the item stands for, when it has one.
     */
    class Item(val key: String?, val value: String, val effective: EffectiveValue?)

    /**
     * The ops of [c]: the seed-setting op first, then the prepends, the appends or the puts, and the removes. Null when
     * a payload has no literal that the editor can write, such as a map value contributed leaf by leaf.
     *
     * TODO: Include a map's `sort` in the ops. Today `mapOps` leaves it out. A preset's `sort` then does not show under
     * the rule that invokes the preset, and `clearPreset` writes the map without it.
     */
    fun ops(c: ContainerContribution, registry: SchemaRegistry): List<Op>? = when (c) {
        is ContainerContribution.OfList -> listOps(c.descriptor, c.type, registry)
        is ContainerContribution.OfMap -> mapOps(c.descriptor, c.type, registry)
    }

    /**
     * The composed [cell] of a preset's layer as the contribution that the layer makes at [type]. It merges the
     * descriptors of the cell's contribution points ([ListComposedCell.descriptors]) into one.
     *
     * TODO: Merge the descriptors in the order and with the seed-setting op that the fold takes. Today `merge` joins
     * the ops in fold order, lowest priority first, and keeps the seed-setting op of the lowest point that has one.
     * The fold puts a higher `prepend` first, and takes the highest seed-setting op of its window
     * (`docs/specs/composable-defaults-spec.md` §5.1). Under a rule that invokes a refined preset, the model then
     * shows ops that differ from the preset's effective value. `clearPreset` refuses to clear such a preset.
     */
    fun contributionOf(cell: ListComposedCell, type: ResolvedList): ContainerContribution =
        ContainerContribution.OfList(merge(cell.descriptors), type)

    /**
     * The same for a map's [cell].
     *
     * TODO: Merge the descriptors with the seed-setting op that the fold takes, with the key order that each point's
     * `put` gives, and with their `sort`s. Today `merge` keeps the seed-setting op of the lowest point that has one,
     * where the fold takes the highest of its window (`docs/specs/composable-defaults-spec.md` §6.1). It drops the
     * `sort`s of a cell with several points. It joins the `put`s of the points into one, whose keys then all order
     * each other (`docs/specs/map-ordering-spec.md` §1).
     */
    fun contributionOf(cell: MapComposedCell, type: ResolvedMap): ContainerContribution =
        ContainerContribution.OfMap(merge(cell.descriptors), type)

    /**
     * The op record `{ op [...], op [...] }` of [ops], or the bare literal when the only op is a `seed`, since a
     * literal is a `seed` (`docs/specs/composable-defaults-spec.md` §0).
     */
    fun opRecord(ops: List<Op>): String {
        val only = ops.singleOrNull()
        if (only != null && only.name == "seed") return only.payload
        return "{ ${ops.joinToString(", ") { "${it.name} ${it.payload}" }} }"
    }

    private fun listOps(d: ListDescriptor, type: ResolvedList, registry: SchemaRegistry): List<Op>? {
        fun items(values: List<EffectiveValue>): List<Item>? = values.map { v -> Item(key = null, valueLiteral(v, type.element, registry) ?: return null, v) }
        fun op(name: String, values: List<EffectiveValue>): Op? = items(values)?.let { Op(name, it.joinToString(", ", "[", "]") { i -> i.value }, it) }
        return buildList {
            d.seed?.let { add(op(sealName(it), d.seedElements) ?: return null) }
            if (d.prepend.isNotEmpty()) add(op("prepend", d.prepend) ?: return null)
            if (d.append.isNotEmpty()) add(op("append", d.append) ?: return null)
            if (d.remove.isNotEmpty()) add(op("remove", d.remove) ?: return null)
        }
    }

    /** The ops of the map descriptor [d]; see the `TODO` in [ops] for its `sort`. */
    private fun mapOps(d: MapDescriptor, type: ResolvedMap, registry: SchemaRegistry): List<Op>? {
        fun entry(e: Pair<EffectiveValue, MapValueContribution>): Item? {
            val key = valueLiteral(e.first, type.key, registry) ?: return null
            val scalar = e.second as? MapValueContribution.Scalar ?: return null
            val value = valueLiteral(scalar.value, type.value, registry) ?: return null
            return Item(key, value, scalar.value)
        }
        fun entries(es: List<Pair<EffectiveValue, MapValueContribution>>): List<Item>? = es.map { entry(it) ?: return null }
        fun op(name: String, es: List<Pair<EffectiveValue, MapValueContribution>>): Op? =
            entries(es)?.let { Op(name, if (it.isEmpty()) "[:]" else it.joinToString(", ", "[", "]") { i -> "${i.key}: ${i.value}" }, it) }
        return buildList {
            d.seed?.let { add(op(sealName(it), d.seedEntries) ?: return null) }
            if (d.put.isNotEmpty()) add(op("put", d.put) ?: return null)
            if (d.removeKeys.isNotEmpty()) {
                val keys = d.removeKeys.map { k -> Item(key = null, valueLiteral(k, type.key, registry) ?: return null, k) }
                add(Op("remove", keys.joinToString(", ", "[", "]") { it.value }, keys))
            }
        }
    }

    private fun sealName(seal: SeedOp): String = when (seal) {
        SeedOp.SEED -> "seed"
        SeedOp.RESET -> "reset"
        SeedOp.RESTRICT -> "restrict"
    }

    /**
     * The descriptors [ds] of a cell as one descriptor. A preset's cell holds several when its layer has several
     * points, such as a refined head's own point and its base's. See the `TODO` in [contributionOf].
     */
    private fun merge(ds: List<ListDescriptor>): ListDescriptor = ds.singleOrNull() ?: ListDescriptor(
        seed = ds.firstNotNullOfOrNull { it.seed },
        seedElements = ds.firstOrNull { it.seed != null }?.seedElements.orEmpty(),
        prepend = ds.flatMap { it.prepend },
        append = ds.flatMap { it.append },
        remove = ds.flatMap { it.remove },
    )

    /** The same for a map's descriptors; see the `TODO` in the [contributionOf] of a map. */
    private fun merge(ds: List<MapDescriptor>): MapDescriptor = ds.singleOrNull() ?: MapDescriptor(
        seed = ds.firstNotNullOfOrNull { it.seed },
        seedEntries = ds.firstOrNull { it.seed != null }?.seedEntries.orEmpty(),
        put = ds.flatMap { it.put },
        removeKeys = ds.flatMap { it.removeKeys },
    )
}
