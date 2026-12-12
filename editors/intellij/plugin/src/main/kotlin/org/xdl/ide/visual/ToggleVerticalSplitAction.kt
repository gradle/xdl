package org.xdl.ide.visual

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.actionSystem.ToggleAction

/**
 * The action that stacks the text editor above the Visual editor in every open `.xdl` editor, for a window too
 * narrow for side by side.
 *
 * TODO: Enable the action only while an `.xdl` editor is active (`docs/specs/intellij-lsp4ij-plugin.md` §4.4). Today
 * the class overrides no `update`, and the action is enabled in every context. The compact Tools | XDL submenu then
 * never hides itself, and the action shows in the popup menu of every editor.
 */
class ToggleVerticalSplitAction : ToggleAction(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun isSelected(e: AnActionEvent): Boolean = XdlSplitEditor.verticalSplit

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        XdlSplitEditor.verticalSplit = state
        ProjectManager.getInstance().openProjects.forEach { project ->
            FileEditorManager.getInstance(project).allEditors.filterIsInstance<XdlSplitEditor>().forEach { it.setVerticalSplit(state) }
        }
    }
}
