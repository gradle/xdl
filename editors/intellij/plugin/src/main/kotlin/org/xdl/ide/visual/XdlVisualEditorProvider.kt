package org.xdl.ide.visual

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.TextEditorWithPreviewProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * The provider that opens every `.xdl` configuration file in an [XdlSplitEditor]. The composite holds the text
 * editor and the Visual editor, in the platform's three layouts: text, split and Visual. It replaces the default
 * text editor (`HIDE_DEFAULT_EDITOR`), so that the composite is the only editor of the file
 * (`docs/specs/visual-editor-ux.md` §2). Schemas and the read-only effective views that the server generates
 * (`*.effective.xdl`) keep the plain text editor.
 *
 * The provider is built on the platform's [TextEditorWithPreviewProvider], as the Markdown editor is. That
 * class creates the text half in the supported way, so that the text half is not an editor of the file of
 * its own.
 */
class XdlVisualEditorProvider : TextEditorWithPreviewProvider(VisualSideProvider()) {

    override fun createSplitEditor(firstEditor: TextEditor, secondEditor: FileEditor): FileEditor =
        XdlSplitEditor(firstEditor, secondEditor as XdlVisualEditor)

    override fun getEditorTypeId(): String = EDITOR_TYPE_ID

    // Deliberate: the provider is not `DumbAware`, as the Markdown editor is not. The platform's text editor is
    // not `DumbAware` either. The platform then builds both in the same pass when indexing is over, and this policy
    // hides the text editor. A dumb-aware provider opens its editor without the text editor during indexing, and the
    // platform then adds the text editor to the file as a second tab.
    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR

    /** The provider of only the Visual side, which the composite pairs with the text. `plugin.xml` does not name it. */
    private class VisualSideProvider : FileEditorProvider, DumbAware {
        override fun accept(project: Project, file: VirtualFile): Boolean = isVisualEditable(file)
        override fun createEditor(project: Project, file: VirtualFile): FileEditor = XdlVisualEditor(project, file)
        override fun getEditorTypeId(): String = "xdl-visual-side"
        override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.NONE
    }

    companion object {
        const val EDITOR_TYPE_ID = "xdl-visual-editor"

        fun isVisualEditable(file: VirtualFile): Boolean =
            !file.isDirectory && file.name.endsWith(".xdl") && !file.name.endsWith(".effective.xdl")
    }
}
