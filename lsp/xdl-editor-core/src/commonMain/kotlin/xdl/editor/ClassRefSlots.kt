package xdl.editor

import xdl.annotations.StableContract
import xdl.editor.model.ClassRef
import xdl.eval.ExtensibleScope
import xdl.eval.ResolvedProperty

/**
 * Which symbol slots name a JVM class (`docs/specs/visual-editor-model.md` §5.1). The schema language has no type for
 * a class reference, so the caller of [EditorModelBuilder.build] supplies the slots. The builder calls [classRefOf]
 * only for a property whose value is a symbol or a list of symbols. A field can offer classes only for these two
 * shapes.
 */
@StableContract
fun interface ClassRefSlots {

    /**
     * The class reference that [property] holds in [owner], or null when it names no class. [owner] is null for a
     * property of a rule body whose head names traits.
     */
    fun classRefOf(owner: ExtensibleScope?, property: ResolvedProperty): ClassRef?

    companion object {
        /** The slots of a caller with no class references. The model then has no [ClassRef]. */
        val NONE = ClassRefSlots { _, _ -> null }
    }
}
