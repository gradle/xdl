package xdl.lsp

import xdl.defaults.DefaultsResolutionDumper
import xdl.defaults.PresetLayer
import xdl.defaults.PresetTable
import xdl.eval.ActivationPath
import xdl.eval.CleanMapEntry
import xdl.eval.CompositionOrigin
import xdl.eval.CompositionRendering
import xdl.eval.ContainerOrigin
import xdl.eval.DefaultsCell
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveComposition
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveDefinitionDumper
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveValue
import xdl.eval.ExtensibleScope
import xdl.eval.ListComposedCell
import xdl.eval.ListDescriptor
import xdl.eval.MapComposedCell
import xdl.eval.MapDescriptor
import xdl.eval.MapValueContribution
import xdl.eval.Provenance
import xdl.eval.ResolvedType
import xdl.eval.SeedOp
import xdl.eval.declaredProperties
import xdl.eval.kindLabel
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderTypeName

/**
 * The text of the `xdl.explainValue` command for the property at a cursor ([ExplainCommands.EXPLAIN_VALUE]). It reads
 * the cached tree of the configuration, its defaults environment and the preset table, which [Coordinator] gives it,
 * and does no I/O. [Coordinator] writes the text to a scratch file and hands it to the client.
 */
internal object ExplainValueRenderer {

    /** The text of the command when no tree is cached or no property is at the cursor, which is not an error. */
    const val NOTHING_TO_EXPLAIN = "nothing to explain here — no property found at this position."

    /** The [text] of [explainValue] for the property [propertyName], whose name labels the scratch file. */
    data class Found(val propertyName: String, val text: String)

    /**
     * The explanation of the property at [cursor] in [definition], or null when no property is there
     * ([PropertyAtCursor.find]). Its text is a header that names the property, its owner and its type, then:
     *
     * - the instance, the dump of the property with no cap ([EffectiveDefinitionDumper.dumpProperty]);
     * - after a `---` line, the contributions of the defaults to the cell of the property, one line each in fold order.
     *
     * A `via preset` line comes before the contributions when one preset supplied the property ([presetLinkLine]).
     * The contributions are then those of the preset's layer when [defaults] has no cell for the property ([cellFor]).
     * [defaults] is the ambient environment. A preset's layer has an environment of its own, which the evaluator reads
     * only in the subtree of its invocation (`EvaluatorImpl.withPresetLayer` in `:xdl-eval`).
     *
     * Deliberate: it reads the cell of the preset's layer, and not only the ambient cell. Without the layer's cell, a
     * property that only a preset supplied would show no contribution, while its instance names the preset.
     */
    fun explainValue(
        definition: EffectiveDefinition,
        cursor: Int,
        defaults: DefaultsEnvironment,
        presets: PresetTable,
    ): Found? {
        val (property, owner, ownerPosition) = PropertyAtCursor.find(definition.record, cursor) ?: return null
        val declaredType = owner.declaredProperties.firstOrNull { it.name == property.name }?.type
        val presetName = presetNameFor(property)
        val layer = presetName?.let { presets[it] as? PresetLayer }
        val cell = cellFor(owner, ownerPosition, property.name, defaults, layer)
        val header = "`${property.name}`: `${renderTypeName(property.type)}` (${owner.kindLabel} ${owner.qname.last})"
        val instance = EffectiveDefinitionDumper.dumpProperty(property).trimEnd('\n') + windowClipSuffix(property.value)
        val text = buildString {
            append(header).append("\n\n")
            append(instance).append("\n\n")
            append("---\n")
            if (presetName != null && layer != null) append(presetLinkLine(presetName, layer)).append("\n")
            append("Contributions (fold order, low → high):\n")
            append(environmentLines(cell, declaredType).joinToString("\n") { "  $it" })
        }
        return Found(property.name, text)
    }

    /**
     * The name of the preset that supplied [property], or null when none or several did. It reads the provenance of
     * [property], then the origins of the elements or the entries of its composed value.
     *
     * A property whose provenance is a preset is a ghost ([isGhost]), and [PropertyAtCursor.find] gives only a
     * property written in the configuration. The first read then gives no name for a property at a cursor. A composed
     * property has a name in the configuration when the configuration contributes to its fold. With several presets,
     * the instance shows the origin of each element.
     */
    private fun presetNameFor(property: EffectiveProperty): String? {
        val prov = property.provenance
        if (prov is Provenance.Preset) return prov.name
        return presetNamesIn(property.value).singleOrNull()
    }

    private fun presetNamesIn(value: EffectiveValue): List<String> = when (value) {
        is EffectiveComposedList -> value.elements.mapNotNull { (it.provenance.origin as? CompositionOrigin.Contribution)?.preset }
        is EffectiveComposedMap -> value.entries.filterIsInstance<CleanMapEntry>()
            .mapNotNull { (it.provenance?.origin as? CompositionOrigin.Contribution)?.preset }
        else -> emptyList()
    }.distinct()

    /**
     * The line `via preset '<name>' → <target> (<document>, <layer>)` of the preset [name], from the definition of its
     * [layer]. The `///` doc of the preset follows it when there is one (`docs/specs/presets-spec.md` §13).
     */
    private fun presetLinkLine(name: String, layer: PresetLayer): String =
        "via preset '$name' → ${layer.scope.kindLabel} ${PresetItems.targetName(layer.scope)} " +
            "(${docBasename(layer.documentName)}, ${layer.layer})" +
            (layer.doc?.let { "\n$it" } ?: "")

    /**
     * The defaults cell of [property] in [owner]: the cell of the ambient [defaults], else that of the preset's
     * [layer], or null. Both environments are read at [ownerPosition], the position of the owning body
     * ([DefaultsPosition]). A preset's layer keys its cells by position too (`docs/specs/composable-defaults-spec.md`
     * §7.2).
     *
     * Deliberate: for a property with a cell in both, it gives the ambient cell, and does not merge the two cells as
     * the projection does. A merge takes declarations internal to `:xdl-eval`. The instance shows the origin of each
     * element.
     */
    private fun cellFor(
        owner: ExtensibleScope,
        ownerPosition: ActivationPath?,
        property: String,
        defaults: DefaultsEnvironment,
        layer: PresetLayer?,
    ): DefaultsCell? {
        val ambient = DefaultsPosition.cellsReaching(defaults, ownerPosition, owner)[property]
        if (ambient != null) return ambient
        val layerEnvironment = layer?.environment ?: return null
        return DefaultsPosition.cellsReaching(layerEnvironment, ownerPosition, owner)[property]
    }

    /**
     * The `window:` lines of the composed [value] whose fold a seal clipped ([xdl.eval.WindowClip]), or `""`. They
     * follow the dump of the property, one level in, as its composed children are. [EffectiveDefinitionDumper] writes
     * no window. They name each origin by its document name, as [contributionRow] does, and not by its basename.
     */
    private fun windowClipSuffix(value: EffectiveValue): String {
        val clip = (value as? EffectiveComposition)?.windowClip ?: return ""
        return "\n" + CompositionRendering.windowClipLines(clip).joinToString("\n") { "  $it" }
    }

    // region Contribution lines
    // The lines after the `---` of the explanation, from the defaults cell of the property.

    private fun environmentLines(cell: DefaultsCell?, declaredType: ResolvedType?): List<String> {
        if (cell == null) return listOf("(no user-provided defaults apply to this property)")
        return when (cell) {
            is ListComposedCell -> cell.cellPoison?.let { listOf(EffectiveValueHover.renderPoisonLine(it.contributors, it.detail)) }
                ?: cell.origins.indices.map { i -> contributionRow(i, cell.origins[i], opRecord(cell.descriptors[i])) }
            is MapComposedCell -> cell.cellPoison?.let { listOf(EffectiveValueHover.renderPoisonLine(it.contributors, it.detail)) }
                ?: cell.origins.indices.map { i -> contributionRow(i, cell.origins[i], opRecord(cell.descriptors[i])) }
            // Any other cell takes its line from the dump of a defaults resolution.
            else -> listOf(DefaultsResolutionDumper.renderCellLine(cell, declaredType))
        }
    }

    private fun contributionRow(index: Int, origin: ContainerOrigin, opRecord: String): String =
        "[$index] ${origin.documentName} (${origin.layer}, rank ${origin.rank}): $opRecord"

    /** The literal of [value] as it is written in a configuration, a compound value included. */
    private fun literal(value: EffectiveValue): String =
        (value as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) } ?: CompositionRendering.compactValue(value)

    private fun literalList(values: List<EffectiveValue>): String = values.joinToString(", ", "[", "]") { literal(it) }

    private fun seedKeyword(op: SeedOp): String = when (op) {
        SeedOp.SEED -> "seed"
        SeedOp.RESET -> "reset"
        SeedOp.RESTRICT -> "restrict"
    }

    /**
     * The op record in which the contribution [d] to a list cell is written, such as `{ prepend [...] remove [...] }`
     * (`docs/specs/composable-defaults-spec.md` §4).
     */
    private fun opRecord(d: ListDescriptor): String {
        val parts = mutableListOf<String>()
        d.seed?.let { parts += "${seedKeyword(it)} ${literalList(d.seedElements)}" }
        if (d.prepend.isNotEmpty()) parts += "prepend ${literalList(d.prepend)}"
        if (d.append.isNotEmpty()) parts += "append ${literalList(d.append)}"
        if (d.remove.isNotEmpty()) parts += "remove ${literalList(d.remove)}"
        return "{ ${parts.joinToString(" ")} }"
    }

    /**
     * The op record in which the contribution [d] to a map cell is written, with its seed, its `put` and its `remove`.
     * No `sort` is written in it.
     */
    private fun opRecord(d: MapDescriptor): String {
        val parts = mutableListOf<String>()
        d.seed?.let { parts += "${seedKeyword(it)} ${literalMapEntries(d.seedEntries)}" }
        if (d.put.isNotEmpty()) parts += "put ${literalMapEntries(d.put)}"
        if (d.removeKeys.isNotEmpty()) parts += "remove ${literalList(d.removeKeys)}"
        return "{ ${parts.joinToString(" ")} }"
    }

    private fun literalMapEntries(entries: List<Pair<EffectiveValue, MapValueContribution>>): String =
        entries.joinToString(", ", "[", "]") { (k, v) -> "${literal(k)}: ${mapValueLiteral(v)}" }

    /** The literal of the value [v] of a map entry, with an op record for a nested list or map. */
    private fun mapValueLiteral(v: MapValueContribution): String = when (v) {
        is MapValueContribution.Scalar -> literal(v.value)
        is MapValueContribution.NestedList -> opRecord(v.descriptor)
        is MapValueContribution.NestedMap -> opRecord(v.descriptor)
        is MapValueContribution.NestedRecord ->
            "{ " + v.leaves.joinToString(", ") { "${it.name} ${mapValueLiteral(it.contribution)}" } + " }"
        is MapValueContribution.UnionValue -> mapValueLiteral(v.inner)
    }
    // endregion
}
