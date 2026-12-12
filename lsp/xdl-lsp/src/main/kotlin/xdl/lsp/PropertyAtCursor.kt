package xdl.lsp

import xdl.eval.ActivationPath
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.ExtensibleScope
import xdl.eval.children

/**
 * The innermost written property of an effective record whose range, from its `loc` to before its `endLoc`, holds a
 * cursor, with the scope that owns it. A cursor on its name or anywhere in its value counts, through nested records,
 * lists, maps, compositions and rule bodies. `xdl.explainValue` reads it, where [EffectiveValueFinder] classifies a
 * cursor at a finer grain.
 *
 * The walk skips a ghost ([isGhost]), and does not descend into it. Its value does not always have a range in the
 * configuration (`docs/specs/effective-view.md` §8.1), and a value from a rule has the range of the rule's document.
 *
 * The walk carries the position of the owning body on the rule path ([DefaultsPosition]), since a cell of defaults is
 * keyed by its position (`docs/specs/composable-defaults-spec.md` §7.2). A read by the owner type misses the cell
 * that applies to a nested body.
 */
internal object PropertyAtCursor {

    /** The property at a cursor, with the scope of its owning body. */
    data class Hit(
        val property: EffectiveProperty,
        val owner: ExtensibleScope,
        /**
         * The position of the owning body on the rule path, at which [DefaultsPosition.cellsReaching] reads the cell of
         * the property.
         */
        val ownerPosition: ActivationPath?,
    )

    fun find(record: EffectiveRecord, cursor: Int): Hit? =
        // A top-level body starts the chain at the scope of its root.
        find(record, cursor, enclosing = null, stepName = null)

    private fun find(
        record: EffectiveRecord,
        cursor: Int,
        enclosing: ActivationPath?,
        stepName: String?,
    ): Hit? {
        val owner = record.type as? ExtensibleScope ?: return null
        val position = DefaultsPosition.bodyAt(enclosing, stepName, record.type)
        for (prop in record.properties) {
            checkProperty(prop, owner, position, cursor)?.let { return it }
        }
        for (ext in record.activeExtensions) {
            // An activation is a step `(blockName, ext)` from this body, and does not start a new chain.
            if (cursor in ext.loc..<ext.endLoc) find(ext.record, cursor, position, ext.blockName)?.let { return it }
        }
        return null
    }

    private fun checkProperty(
        prop: EffectiveProperty,
        owner: ExtensibleScope,
        ownerPosition: ActivationPath?,
        cursor: Int,
    ): Hit? {
        if (prop.isGhost) return null
        if (cursor !in prop.loc..<prop.endLoc) return null
        // The name of the property is the step into its value when the value is a record, that of a union branch
        // included.
        return findInValue(prop.value, cursor, ownerPosition, prop.name) ?: Hit(prop, owner, ownerPosition)
    }

    /**
     * The hit in [value], whose position is the step [stepName] from [enclosing]. Both are null where a path starts
     * again (`docs/specs/composable-defaults-spec.md` §7.2), at an element or an entry of a container and at a rule
     * body.
     */
    private fun findInValue(
        value: EffectiveValue,
        cursor: Int,
        enclosing: ActivationPath?,
        stepName: String?,
    ): Hit? {
        if (cursor !in value.loc..<value.endLoc) return null
        return when (value) {
            is EffectiveRecord -> find(value, cursor, enclosing, stepName)
            // The body of a rule is evaluated against the scope of the rule. A cursor in the document in which the
            // rule is written reaches it, such as one in `settings.gradle.xdl`. The body is written source and not a
            // projected instance, so its path starts at that scope.
            is EffectiveDefaultsEntry -> {
                val owner = value.ownerScope ?: return null
                val position = DefaultsPosition.rootAt(owner)
                value.properties.firstNotNullOfOrNull { checkProperty(it, owner, position, cursor) }
            }
            // The walk reads the value and not the key of a composed map entry, and only the elements and entries
            // written in the configuration (`docs/specs/effective-view.md` §8.2). An element from a rule has a range
            // in another document, which can hold the offset of the cursor.
            //
            // A container element has no name step, so the path starts again below it
            // (`docs/specs/composable-defaults-spec.md` §7.2).
            else -> value.children(descendComposedMapKeys = false, configOriginOnly = true)
                .firstNotNullOfOrNull { findInValue(it, cursor, enclosing = null, stepName = null) }
        }
    }
}
