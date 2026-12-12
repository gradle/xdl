package xdl.playground.app

import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditorModel
import xdl.editor.model.ModelState
import xdl.editor.model.Node

/**
 * The start page that the Visual pane shows for an empty file (`docs/specs/visual-editor-ux.md` §2). Its choices are
 * the roots and the root presets that the file can start with. A choice writes the first body of the file
 * (`docs/specs/visual-editor-edits.md` §6.2, "Root switch").
 */
object StartPage {

    /**
     * One choice of the page: what it shows, and the [op] that starts the file with it. [codeName] is the head then
     * written in the file, and [summary] the first paragraph of the docs.
     */
    data class Choice(val displayName: String?, val codeName: String, val summary: String?, val preset: Boolean, val op: EditOp)

    /**
     * The choices of [model], the roots before the root presets. Only the model of an empty document has any
     * (`docs/specs/visual-editor-model.md` §3).
     */
    fun choices(model: EditorModel?): List<Choice> {
        if (model == null || model.state != ModelState.NO_DEFINITION || model.root != null) return emptyList()
        return model.roots.map { Choice(it.displayName, it.spelling, it.summary, preset = false, EditOp(EditOpKind.SWITCH_ROOT, Node.ROOT_ID, root = it.spelling)) } +
            model.rootPresets.map { Choice(it.displayName, it.name, it.summary, preset = true, EditOp(EditOpKind.APPLY_PRESET, Node.ROOT_ID, preset = it.name)) }
    }
}
