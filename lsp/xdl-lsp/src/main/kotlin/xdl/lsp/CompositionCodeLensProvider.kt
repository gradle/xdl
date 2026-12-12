package xdl.lsp

import org.eclipse.lsp4j.CodeLens
import org.eclipse.lsp4j.Command
import xdl.eval.CompositionRendering
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveComposition
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectivePoison
import xdl.eval.PoisonedMapEntry
import xdl.text.SourceMap

/**
 * The code lens `N contributions[ · M removed][ · ⚠ K conflicts] — Explain` of each composed property written in
 * the configuration, on the range of its name. It runs [ExplainCommands.EXPLAIN_VALUE] at the start of that range.
 * [Coordinator] computes the lenses only when `initializationOptions.provenance.codeLens` is true
 * ([Coordinator.setCompositionCodeLensEnabled]).
 *
 * It walks the properties as the composition chips of [InlayHintProvider] do ([CompositionWalk]), so that a lens is
 * where a chip is. Where a chip shows `⚠`, the lens gives K, the count of poisons below the property
 * ([EffectiveValueHover.countPoisons]).
 */
internal object CompositionCodeLensProvider {

    fun compute(definition: EffectiveDefinition, uri: String, sourceMap: SourceMap): List<CodeLens> {
        val out = mutableListOf<CodeLens>()
        CompositionWalk.forEachWrittenComposedProperty(
            definition.record,
            onComposedList = { prop, value -> out += lensForComposed(uri, prop.nameLoc, prop.nameEndLoc, value, sourceMap) },
            onComposedMap = { prop, value -> out += lensForComposed(uri, prop.nameLoc, prop.nameEndLoc, value, sourceMap) },
        )
        return out
    }

    private fun lensForComposed(uri: String, nameLoc: Int, nameEndLoc: Int, value: EffectiveComposition, sm: SourceMap): CodeLens {
        val removedCount = when (value) {
            is EffectiveComposedList -> value.removed.size
            is EffectiveComposedMap -> value.removed.size
        }
        return lensFor(uri, nameLoc, nameEndLoc, EffectiveValueHover.distinctOriginCount(value), removedCount, EffectiveValueHover.countPoisons(value), sm)
    }

    /**
     * The lens on the name of a property, from [nameLoc] to [nameEndLoc]. Its command explains the property at the
     * start of the name, which [PropertyAtCursor] finds as that property.
     */
    private fun lensFor(
        uri: String,
        nameLoc: Int,
        nameEndLoc: Int,
        distinctOrigins: Int,
        removed: Int,
        conflicts: Int,
        sm: SourceMap,
    ): CodeLens {
        val range = Positions.rangeFor(nameLoc, nameEndLoc, sm)
        val title = buildString {
            append(distinctOrigins).append(' ').append(CompositionRendering.contributionWord(distinctOrigins))
            if (removed > 0) append(" · ").append(removed).append(" removed")
            if (conflicts > 0) append(" · ⚠ ").append(conflicts).append(' ').append(conflictWord(conflicts))
            append(" — Explain")
        }
        val command = Command(
            title,
            ExplainCommands.EXPLAIN_VALUE,
            ExplainCommands.explainValueArgs(uri, range.start),
        )
        return CodeLens(range, command, null)
    }

    private fun conflictWord(count: Int): String = if (count == 1) "conflict" else "conflicts"
}
