package xdl.defaults

import xdl.eval.CompositionRendering
import xdl.eval.ContainerOrigin
import xdl.eval.ContainerPoison
import xdl.eval.DefaultsCell
import xdl.eval.ActivationPath
import xdl.eval.DefaultsEnvironment
import xdl.eval.ExtensibleScope
import xdl.eval.PathNode
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveValue
import xdl.eval.LeafPoison
import xdl.eval.ListComposedCell
import xdl.eval.MapComposedCell
import xdl.eval.MapValueFold
import xdl.eval.PoisonPathStep
import xdl.eval.poisonPathKey
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.declaredProperties
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderTypeName
import xdl.eval.scopeLabel

/**
 * The text of the `resolution:` of a golden scenario: the cells of a [DefaultsEnvironment] and the preset table,
 * before any configuration reaches them. A poisoned cell that no configuration reaches
 * shows here. `EffectiveDefinitionDumper` in `:xdl-eval` writes the effective definition of one configuration instead.
 * [render] gives the text of the `RenderResolution` hook of the runner of the scenarios (`EvalScenarioRunner`).
 *
 * The text depends on no order of a map, except between two heads with one label, such as two roots `App` of two
 * packages. This object sorts the heads by their labels, the positions of a head by their paths, and the cells of a
 * position by property. The lines of the text, in part:
 *
 * ```text
 * <scope-label>
 *   <prop>: <value> (<layer>)                                     -- scalar, clean
 *   <prop>: (poisoned: <label> vs <label> — <detail>)             -- scalar or container, poisoned
 *   <prop>: (present, <layer>)                                    -- record presence
 *   <prop>: (branch <branch>, <layer>)                            -- union, record branch
 *   <step>.<prop>: …                                              -- a cell at a deeper position
 *   <prop>: (composed)                                            -- list or map, clean
 *     [0]: <value> (<documentName>, <layer>)                      -- list element, in fold order
 *     <key>: <value> (<documentName>, <layer>)                    -- map entry
 *     <key>: (poisoned: <label> vs <label> — <detail>)            -- poisoned value of a key
 *     [0]: <branch> = <value> (<origin>)                          -- child of a `[U]` or a `[K: U]`,
 *     <key>: <branch> {<leaf>: <value> (<origin>), …}             --   with its branch
 *     removed: <value> (removed by <origin>; added by <origin>)   -- the `removed:` sidecar
 * presets:
 *   <name>: <kind> <scope> (<documentName>, <layer>)
 *     <prop>: …                                                   -- a cell of the preset's layer, at its head
 * ```
 *
 * [DefaultsResolutionDumper.renderValue] writes each value of a composed cell. This object writes a list or map value
 * of a key on its line, `[e1, e2]` or `{k1: v1 (<origin>)}`. A nested list has no origin for each element.
 *
 * [appendCell] writes a scalar, poisoned, presence or union cell with [DefaultsResolutionDumper.renderCellLine], so
 * that the two write such a cell the same way. It writes a composed cell itself.
 */
object GoldenResolutionDumper {
    /** The text of [env], with a `presets:` section when [presets] is not empty (`docs/specs/presets-spec.md` §5). */
    fun render(env: DefaultsEnvironment, presets: PresetTable): String {
        val sb = StringBuilder()
        // The cells are keyed by rule path (`docs/specs/composable-defaults-spec.md` §7.2). This function groups the
        // positions by head, and writes the cells of a deeper position with the names of its steps, such as
        // `dep.version`. The text holds nothing for a node with only an activation, which has no value, and the
        // `definition:` of a scenario shows it.
        val byHead = LinkedHashMap<ExtensibleScope, MutableList<Section>>()
        for ((path, node) in env.nodes()) {
            val visible = ownCells(env, path, node)
            if (visible.isEmpty()) continue
            byHead.getOrPut(path.head) { ArrayList() } += Section(path, visible)
        }
        for (head in byHead.keys.sortedBy { it.scopeLabel }) {
            sb.append(head.scopeLabel).append('\n')
            val sections = byHead.getValue(head)
            // A union property, whose step holds the branch, gives two positions of one head one dotted name, such as
            // `u` for `u:R` and `u:S`.
            val ambiguous = sections.groupingBy { it.plainPrefix }.eachCount().filterValues { it > 1 }.keys
            for (section in sections.sortedBy { it.sortKey }) {
                val prefix = if (section.plainPrefix in ambiguous) section.qualifiedPrefix else section.plainPrefix
                val scope = section.path.innermost
                for (prop in section.cells.keys.sorted()) {
                    sb.append("  ").append(prefix).append(prop).append(": ")
                    appendCell(sb, section.cells.getValue(prop), declaredTypeOf(scope, prop))
                }
            }
        }
        if (!presets.isEmpty) {
            sb.append("presets:\n")
            val table = presets.entries()
            for (name in table.keys.sorted()) {
                appendPresetEntry(sb, name, table.getValue(name))
            }
        }
        return sb.toString()
    }

    /**
     * The declared type of [prop] on [scope], or null. A composed cell holds only its fold, and [appendCell] reads the
     * type to write the branch of each child of a union-typed container.
     */
    private fun declaredTypeOf(scope: ExtensibleScope, prop: String): ResolvedType? =
        scope.declaredProperties.firstOrNull { it.name == prop }?.type

    /**
     * The cells at [path] that its position resolved, without the cells that it only takes from a nearer head. The
     * composition closes the cells of a node over its suffixes (`PathNode.cells`), and [render] writes a cell at the
     * position that resolved it. A clean scalar cell that a position only takes from a nearer head is the
     * [xdl.eval.ResolvedDefault] of the winning rule, the object of the nearer node. This function drops it by
     * identity.
     *
     * TODO: Drop every cell that a position only takes from a nearer head. Today the test is identity, and a cell of
     * another kind at a deeper position is a new object. [render] writes it again at each position that reaches it.
     * No golden holds such a line.
     */
    private fun ownCells(env: DefaultsEnvironment, path: ActivationPath, node: PathNode): Map<String, DefaultsCell> {
        if (node.cells.isEmpty() || path.size == 0) return node.cells
        val out = LinkedHashMap<String, DefaultsCell>(node.cells.size)
        for ((name, cell) in node.cells) {
            val inherited = path.properSuffixes().any { (_, suffix) -> env.nodeAt(suffix)?.cells?.get(name) === cell }
            if (!inherited) out[name] = cell
        }
        return out
    }

    /**
     * The cells that one position resolved, under the prefix of its steps. The position of the head has an empty
     * prefix, and sorts first. The sections sort by [qualifiedPrefix], in which each step reads as `Step.toString` in
     * `:xdl-eval` writes it.
     */
    private class Section(val path: ActivationPath, val cells: Map<String, DefaultsCell>) {
        val plainPrefix: String = if (path.size == 0) "" else path.steps.joinToString(".") { it.name } + "."
        val qualifiedPrefix: String = if (path.size == 0) "" else path.steps.joinToString(".") { it.toString() } + "."
        val sortKey: String get() = qualifiedPrefix
    }

    private fun appendPresetEntry(sb: StringBuilder, name: String, entry: PresetEntry) {
        sb.append("  ").append(name).append(": ")
        when (entry) {
            is PresetLayer -> {
                sb.append(entry.scope.scopeLabel)
                    .append(" (").append(entry.documentName).append(", ").append(entry.layer).append(')')
                if (entry.shadowedBy != null) sb.append(" (shadowed by ").append(entry.shadowedBy).append(')')
                sb.append('\n')
                val cells = entry.environment.forScope(entry.scope)
                for (prop in cells.keys.sorted()) {
                    sb.append("    ").append(prop).append(": ")
                    appendCell(sb, cells.getValue(prop), declaredTypeOf(entry.scope, prop))
                }
            }
            is PoisonedPreset -> {
                if (entry.shadowedBy != null) sb.append("(shadowed by ").append(entry.shadowedBy).append(") ")
                sb.append(DefaultsResolutionDumper.poisonLine(entry.contributors, entry.detail)).append('\n')
            }
        }
    }

    /**
     * Writes [cell] after the `<prop>: ` of its line, with a line break. [declared] is the declared type of its
     * property.
     */
    private fun appendCell(sb: StringBuilder, cell: DefaultsCell, declared: ResolvedType?) {
        when (cell) {
            is ListComposedCell -> renderListComposed(sb, cell, CompositionRendering.showsBranchForChildren(declared))
            is MapComposedCell -> renderMapComposed(sb, cell, CompositionRendering.showsBranchForChildren(declared))
            else -> sb.append(DefaultsResolutionDumper.renderCellLine(cell, declared)).append('\n')
        }
    }

    /**
     * A child of a union-typed container, with the branch it resolved to: `Int = 5` for a primitive value, and
     * `R <compound>` for another. `appendValueAfterPrefix` in `EffectiveDefinitionDumper` writes `=` before a primitive
     * value in the same way.
     */
    private fun renderBranchedValue(value: EffectiveValue): String =
        if (value is EffectivePrimitive) renderTypeName(value.type) + " = " + renderPrimitiveLiteral(value.value)
        else renderTypeName(value.type) + " " + DefaultsResolutionDumper.renderValue(value)

    private fun originLabel(o: ContainerOrigin): String = "${o.documentName}, ${o.layer}"

    private fun renderListComposed(sb: StringBuilder, cell: ListComposedCell, showBranch: Boolean) {
        val poison = cell.cellPoison
        if (poison != null) {
            sb.append(DefaultsResolutionDumper.poisonLine(poison.contributors, poison.detail)).append('\n')
            return
        }
        sb.append("(composed)\n")
        for ((i, el) in cell.fold.elements.withIndex()) {
            sb.append("    [").append(i).append("]: ")
                .append(if (showBranch) renderBranchedValue(el.value) else DefaultsResolutionDumper.renderValue(el.value))
                .append(" (").append(originLabel(cell.origins[el.originIndex])).append(")\n")
        }
        if (cell.fold.removed.isNotEmpty()) {
            sb.append("    removed:")
            for (r in cell.fold.removed) {
                sb.append(' ').append(DefaultsResolutionDumper.renderValue(r.value))
                    .append(" (removed by ").append(originLabel(cell.origins[r.removedByIndex]))
                    .append("; added by ").append(originLabel(cell.origins[r.addedByIndex])).append(')')
            }
            sb.append('\n')
        }
    }

    private fun renderMapComposed(sb: StringBuilder, cell: MapComposedCell, showBranch: Boolean) {
        val poison = cell.cellPoison
        if (poison != null) {
            sb.append(DefaultsResolutionDumper.poisonLine(poison.contributors, poison.detail)).append('\n')
            return
        }
        // When the entries of the cell conflict on their order (`docs/specs/map-ordering-spec.md` §1), one line for the
        // conflict replaces them, as for a poison. A conflict of a nested map leaves the cell composed, and
        // `renderMapValueFold` writes the nested map in its fallback order.
        val order = cell.orderPoisons.firstOrNull { it.path.isEmpty() }
        if (order != null) {
            // This branch writes one line, the cycle of keys and its distinct contributors, since the text has one line
            // for each property. The message of the conflict (`renderMapOrderConflict`) has a line for each order edge.
            val summary = buildString {
                append(DefaultsResolutionDumper.renderValue(order.cycle.first().before))
                for (step in order.cycle) append(" → ").append(DefaultsResolutionDumper.renderValue(step.after))
            }
            val contributors = order.cycle.map { it.contributor.label }.distinct().joinToString(", ")
            sb.append("(order poisoned: ").append(summary).append(" — ").append(contributors).append(" incomparable)\n")
            return
        }
        sb.append("(composed)\n")
        // The fold holds every key (`MapComposedCell.fold`), and a `LeafPoison` marks a key or a leaf by its path.
        for (entry in cell.fold.entries) {
            val prefix = listOf<PoisonPathStep>(PoisonPathStep.Key(entry.key))
            sb.append("    ").append(DefaultsResolutionDumper.renderValue(entry.key)).append(": ")
            val wholeKey = poisonAt(cell.leafPoisons, prefix)
            if (wholeKey != null) {
                sb.append(DefaultsResolutionDumper.poisonLine(wholeKey.contributors, wholeKey.detail)).append('\n')
            } else {
                sb.append(renderMapValueFold(entry.value, cell.origins, cell.leafPoisons, prefix, showBranch)).append('\n')
            }
        }
        if (cell.fold.removed.isNotEmpty()) {
            sb.append("    removed:")
            for (r in cell.fold.removed) {
                sb.append(' ').append(DefaultsResolutionDumper.renderValue(r.key))
                    .append(" (removed by ").append(originLabel(cell.origins[r.removedByIndex]))
                    .append("; added by ").append(originLabel(cell.origins[r.addedByIndex])).append(')')
            }
            sb.append('\n')
        }
    }

    private fun poisonAt(leafPoisons: List<LeafPoison>, path: List<PoisonPathStep>): ContainerPoison? =
        leafPoisons.firstOrNull { it.path.poisonPathKey() == path.poisonPathKey() }?.poison

    /**
     * The value [v] of a map key on one line (`docs/specs/composable-defaults-spec.md` §6.1). A scalar value has its
     * origin, `<value> (<origin>)`. This function writes a list, a map or a record value in brackets or braces. A
     * poisoned key or leaf below [prefix] takes the text of its poison, and the other keys and leaves compose.
     *
     * [showBranch] is whether this function writes the branch of a union-typed value. At the top of the cell, the type
     * of the container gives it. A leaf of a record value takes it from its own declared type, a fact of the record and
     * not of the map. This function writes no branch for a list or map value, since it is never the value of a union.
     * The composition gives a union branch other than a record as one value, a [MapValueFold.ScalarValue]
     * (`unionContribution` in `EvaluatorImpl`).
     */
    private fun renderMapValueFold(
        v: MapValueFold,
        origins: List<ContainerOrigin>,
        leafPoisons: List<LeafPoison>,
        prefix: List<PoisonPathStep>,
        showBranch: Boolean,
    ): String = when (v) {
        is MapValueFold.ScalarValue ->
            (if (showBranch) renderBranchedValue(v.value) else DefaultsResolutionDumper.renderValue(v.value)) +
                " (" + originLabel(origins[v.originIndex]) + ")"
        is MapValueFold.ListValue ->
            if (v.fold.poisoned) {
                "(poisoned)"
            } else {
                "[" + v.fold.elements.joinToString(", ") { DefaultsResolutionDumper.renderValue(it.value) } + "]"
            }
        // TODO: Label each entry of a nested map with its contributor. Today this arm passes the origins of the cell.
        // `renderMapValueFold` labels a scalar value of the nested map with the origin at its index in the nested fold,
        // with no mapping through `MapValueFold.MapValue.originIndices`. The entry names another contributor wherever
        // the two indices differ. No golden holds such a line.
        is MapValueFold.MapValue ->
            if (v.fold.poisoned) {
                "(poisoned)"
            } else {
                "{" + v.fold.entries.joinToString(", ") { entry ->
                    "${DefaultsResolutionDumper.renderValue(entry.key)}: " +
                        renderLeaf(entry.value, origins, leafPoisons, prefix + PoisonPathStep.Key(entry.key))
                } + "}"
            }
        // This arm writes the branch of a leaf by the leaf's declared type, as `appendProperty` in
        // `EffectiveDefinitionDumper` does.
        is MapValueFold.RecordMerge -> {
            val recordType = v.type as? ResolvedRecord
            (if (showBranch) renderTypeName(v.type) + " " else "") +
                "{" + v.leaves.joinToString(", ") { (name, leaf) ->
                    val leafType = recordType?.let { declaredTypeOf(it, name) }
                    "$name: ${renderLeaf(leaf, origins, leafPoisons, prefix + PoisonPathStep.Leaf(name), leafType is ResolvedUnion)}"
                } + "}"
        }
    }

    /**
     * The value [v] of a key or a leaf at [path], or the text of its poison when a [LeafPoison] marks [path]. For
     * [showBranch], see [renderMapValueFold].
     */
    private fun renderLeaf(
        v: MapValueFold,
        origins: List<ContainerOrigin>,
        leafPoisons: List<LeafPoison>,
        path: List<PoisonPathStep>,
        showBranch: Boolean = false,
    ): String {
        val poison = poisonAt(leafPoisons, path)
        return if (poison != null) {
            DefaultsResolutionDumper.poisonLine(poison.contributors, poison.detail)
        } else {
            renderMapValueFold(v, origins, leafPoisons, path, showBranch)
        }
    }
}
