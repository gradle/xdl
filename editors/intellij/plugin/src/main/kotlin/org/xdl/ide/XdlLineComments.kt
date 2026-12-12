package org.xdl.ide

import com.intellij.codeInsight.actions.MultiCaretCodeInsightAction
import com.intellij.codeInsight.actions.MultiCaretCodeInsightActionHandler
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile

internal fun isXdlFileName(name: String): Boolean = name.endsWith(".xdl") || name.endsWith(".xdls")

/**
 * The Comment with Line Comment action (Cmd+/ or Ctrl+/) of an `.xdl` or `.xdls` file, which toggles the lines with
 * [LineComments].
 *
 * The action of the platform declines these files, because it requires a commenter of the file's language, and the
 * platform reads them as plain text. This action has the same shortcut, and is enabled only in these files. With no
 * selection, it moves the caret down a line, as the action of the platform does.
 */
class XdlCommentByLineAction : MultiCaretCodeInsightAction(), DumbAware {

    override fun getHandler(): MultiCaretCodeInsightActionHandler = Handler

    override fun isValidFor(project: Project, editor: Editor, caret: Caret, file: PsiFile): Boolean =
        isXdlFileName(file.name)

    override fun update(e: AnActionEvent) {
        super.update(e)
        // The Code menu lists this action beside the action of the platform. Outside these files, the menu would show
        // it disabled.
        e.presentation.isVisible = e.presentation.isEnabled
    }

    private object Handler : MultiCaretCodeInsightActionHandler() {
        override fun invoke(project: Project, editor: Editor, caret: Caret, file: PsiFile) {
            val document = editor.document
            val text = document.charsSequence.toString()
            val selected = caret.hasSelection()
            val start = caret.selectionStart
            val end = caret.selectionEnd
            val caretAt = caret.offset
            val edits = LineComments.toggle(text, start, end)
            if (edits.isEmpty()) return
            for (edit in edits.asReversed()) document.replaceString(edit.start, edit.end, edit.text)
            if (selected) {
                val newStart = LineComments.mapOffset(start, edits, stickBefore = true)
                val newEnd = LineComments.mapOffset(end, edits, stickBefore = false)
                caret.moveToOffset(if (caretAt == start) newStart else newEnd)
                caret.setSelection(newStart, newEnd)
            } else {
                caret.moveToOffset(LineComments.mapOffset(caretAt, edits, stickBefore = false))
                caret.moveCaretRelatively(0, 1, false, false)
            }
        }
    }
}
