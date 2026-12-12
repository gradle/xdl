package org.xdl.ide.visual

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.project.DumbAwareAction

/**
 * The action that shows or hides the Visual editor of the current `.xdl` file (Tools | XDL, the editor popup
 * menu, Alt+Shift+V). When only the text shows, it shows the Visual editor in the layout it last had, beside the
 * text or without it. While the Visual editor shows, it shows only the text again.
 */
class OpenVisualEditorAction : DumbAwareAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val project = e.project
        // The text of the action names what it does in this context. The action hides the Visual side where it shows.
        // It opens the Visual side in the Text layout of the composite, and in a plain text editor of the file with no
        // `SPLIT_OF` mark.
        val showing = composite(e)?.let { it.getLayout() != TextEditorWithPreview.Layout.SHOW_EDITOR } == true
        e.presentation.isEnabledAndVisible = project != null && file != null && XdlVisualEditorProvider.isVisualEditable(file)
        e.presentation.text = if (showing) "Hide Visual Editor" else "Open in Visual Editor"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val manager = FileEditorManager.getInstance(project)
        if (!manager.isFileOpen(file)) manager.openFile(file, true)
        val editor = composite(e) ?: manager.getAllEditors(file).filterIsInstance<XdlSplitEditor>().firstOrNull() ?: return
        manager.setSelectedEditor(file, XdlVisualEditorProvider.EDITOR_TYPE_ID)
        editor.toggleVisual()
    }

    /** The composite in which the user invoked the action, from its text half or from the composite itself. */
    private fun composite(e: AnActionEvent): XdlSplitEditor? =
        e.getData(CommonDataKeys.EDITOR)?.getUserData(XdlSplitEditor.SPLIT_OF)
            ?: e.getData(PlatformDataKeys.FILE_EDITOR) as? XdlSplitEditor
}
