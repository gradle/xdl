package org.xdl.ide.visual

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.toolbar.floating.AbstractFloatingToolbarProvider

/**
 * The "Open in Visual Editor" button in the corner of the plain text editor of an `.xdl` file. The IDE can open a
 * file in that editor beside the composite, when it restores the tabs of an earlier session. The button then
 * switches to the Visual side of the composite. The text half of the composite gets no button, since it has the
 * platform's layout switcher.
 */
class XdlFloatingToolbarProvider : AbstractFloatingToolbarProvider(ACTION_GROUP) {

    override val autoHideable: Boolean = true

    override suspend fun isApplicableAsync(dataContext: DataContext): Boolean {
        val file = CommonDataKeys.VIRTUAL_FILE.getData(dataContext) ?: return false
        val editor = CommonDataKeys.EDITOR.getData(dataContext)
        return XdlVisualEditorProvider.isVisualEditable(file) && editor?.getUserData(XdlSplitEditor.SPLIT_OF) == null
    }

    private companion object {
        const val ACTION_GROUP = "org.xdl.ide.VisualEditorFloatingToolbar"
    }
}
