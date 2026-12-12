package xdl.defaults

import xdl.eval.DefaultsCell
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveValue
import xdl.eval.ListComposedCell
import xdl.eval.MapComposedCell
import xdl.eval.PoisonContributor
import xdl.eval.PoisonedCell
import xdl.eval.RecordPresenceCell
import xdl.eval.ResolvedDefault
import xdl.eval.ResolvedType
import xdl.eval.UnionCell
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderTypeName

/**
 * The text of the resolution of a defaults cell, apart from any configuration that reaches it. Other modules show a
 * cell with it. The tests of this module write the cells of their golden dumps with it, so that the two write a cell
 * the same way.
 *
 * A poison takes the labels of its contributors and its detail from the [PoisonedCell], which the warning and the
 * error of the poison write too.
 */
object DefaultsResolutionDumper {
    /**
     * The resolution of [cell] on one line, with no line break:
     *
     * - a [ResolvedDefault] is `<value> (<layer>)`;
     * - a [PoisonedCell] is the text of [poisonLine];
     * - a [RecordPresenceCell] is `(present, <layer>)`;
     * - a [UnionCell] is `<value> (<layer>)` on a scalar branch, and `(branch <branch>, <layer>)` on a record branch.
     *
     * A `<value>` is the text of [renderValue]. This function does not read [declaredType].
     *
     * @throws IllegalStateException when [cell] is a [ListComposedCell] or a [MapComposedCell].
     */
    fun renderCellLine(cell: DefaultsCell, declaredType: ResolvedType?): String {
        val sb = StringBuilder()
        appendCell(sb, cell, declaredType)
        return sb.toString().trimEnd('\n')
    }

    private fun appendCell(sb: StringBuilder, cell: DefaultsCell, declared: ResolvedType?) {
        when (cell) {
            is ResolvedDefault ->
                sb.append(renderValue(cell.value)).append(" (").append(cell.layer).append(")\n")
            is PoisonedCell ->
                sb.append(poisonLine(cell.contributors, cell.detail.removeSurrounding("(", ")"))).append('\n')
            is RecordPresenceCell -> sb.append("(present, ").append(cell.layer).append(")\n")
            is UnionCell -> {
                val scalar = cell.scalarValue
                if (scalar != null) {
                    sb.append(renderValue(scalar)).append(" (").append(cell.layer).append(")\n")
                } else {
                    sb.append("(branch ").append(renderTypeName(cell.branch)).append(", ").append(cell.layer).append(")\n")
                }
            }
            is ListComposedCell, is MapComposedCell ->
                error("DefaultsResolutionDumper.renderCellLine never renders a composed container cell in production")
        }
    }

    /**
     * The literal of [value] when it is a primitive, or `<compound>`. It is `internal` so that the tests of this module
     * write each value of a composed cell, a key included, as this object does.
     *
     * Deliberate: it writes a record as `<compound>`, and not its leaves with an origin each, as a `[K: Record]` value
     * can be written. A record element of a list does not merge leaf by leaf, since a list has no key to merge on
     * (`docs/specs/composable-defaults-spec.md` §6). Its leaves all come from the contributor of the element, whose
     * origin goes with the element.
     */
    internal fun renderValue(value: EffectiveValue): String =
        (value as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) } ?: "<compound>"

    /**
     * The text of a poison of [contributors] with [detail]. It is `internal` so that the tests of this module write the
     * poison of a composed cell as this object writes a [PoisonedCell].
     */
    internal fun poisonLine(contributors: List<PoisonContributor>, detail: String): String =
        "(poisoned: " + contributors.joinToString(" vs ") { it.label } + " — " + detail + ")"
}
