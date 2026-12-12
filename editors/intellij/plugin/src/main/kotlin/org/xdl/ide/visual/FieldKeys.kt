package org.xdl.ide.visual

import xdl.editor.model.EditOpKind
import xdl.editor.presentation.FieldKeys

/**
 * The key of a draft keyed [id] after [op] was applied with the [select] of its plan, by [FieldKeys.translate]. Null
 * when the node of the draft is gone. An operation of a kind that [EditOpKind] does not name changes no key.
 */
internal fun FieldKeys.translate(op: EditPlanClient.Op, select: String?, id: String): String? {
    val edit = op.toEditOp() ?: return id
    return translate(edit, select, id)
}
