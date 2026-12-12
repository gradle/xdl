package xdl.lsp

import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.children

/**
 * The walk of the properties written in the configuration whose value is a composed list or map. The configuration
 * took part in their fold, by a seed or an op record. The composition chips of [InlayHintProvider] and the lenses of
 * [CompositionCodeLensProvider] both take it, so that they mark the same properties. It descends through records,
 * lists, maps, composed values and active extensions. The callbacks turn a property into a chip or a lens.
 */
internal object CompositionWalk {
    fun forEachWrittenComposedProperty(
        record: EffectiveRecord,
        onComposedList: (EffectiveProperty, EffectiveComposedList) -> Unit,
        onComposedMap: (EffectiveProperty, EffectiveComposedMap) -> Unit,
    ) {
        for (prop in record.properties) {
            if (!prop.isGhost) {
                when (val value = prop.value) {
                    is EffectiveComposedList -> onComposedList(prop, value)
                    is EffectiveComposedMap -> onComposedMap(prop, value)
                    else -> Unit
                }
            }
            recurse(prop.value, onComposedList, onComposedMap)
        }
        for (ext in record.activeExtensions) {
            forEachWrittenComposedProperty(ext.record, onComposedList, onComposedMap)
        }
    }

    /**
     * Descends [value]: a record by [forEachWrittenComposedProperty], which reads the name of each property
     * ([isGhost]), and any other value by [EffectiveValue.children]. A rule's container as written stays a leaf
     * (`projectContainerContribution = false`), since a rule body holds contributions to a fold and never its result.
     * [EffectiveValue.children] does not descend into an [xdl.eval.EffectiveDefaultsEntry] either.
     */
    private fun recurse(
        value: EffectiveValue,
        onComposedList: (EffectiveProperty, EffectiveComposedList) -> Unit,
        onComposedMap: (EffectiveProperty, EffectiveComposedMap) -> Unit,
    ) {
        if (value is EffectiveRecord) {
            forEachWrittenComposedProperty(value, onComposedList, onComposedMap)
            return
        }
        value.children(projectContainerContribution = false).forEach { recurse(it, onComposedList, onComposedMap) }
    }
}
