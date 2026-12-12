package org.xdl.ide

import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile

/**
 * The typed handler that opens the completion when `:` starts a symbol literal in an `.xdl` file
 * (`docs/specs/intellij-lsp4ij-plugin.md` §4.7). The values that the slot takes then show before the user types a
 * name. Examples are a class in a `ClassRef` slot with a supertype, and a member of a `Symbol` set.
 *
 * Deliberate: the server does not make `:` a trigger character. As a trigger character, it would open the completion
 * at the `key:` of every map entry, in every client. This handler reads the character before the `:` instead.
 */
class SymbolAutoPopup : TypedHandlerDelegate() {

    override fun checkAutoPopup(charTyped: Char, project: Project, editor: Editor, file: PsiFile): Result {
        if (charTyped != ':' || !file.name.endsWith(".xdl")) return Result.CONTINUE
        if (!startsSymbol(editor.document.charsSequence, editor.caretModel.offset)) return Result.CONTINUE
        AutoPopupController.getInstance(project).scheduleAutoPopup(editor)
        return Result.STOP
    }

    companion object {
        /**
         * Whether a `:` typed at [offset] of [text] starts a symbol literal. After a name or a string, a `:` ends the
         * key of a map entry instead (`key:`, `"k":`).
         */
        fun startsSymbol(text: CharSequence, offset: Int): Boolean {
            if (offset <= 0) return true
            val before = text[offset - 1]
            return before.isWhitespace() || before == '[' || before == ',' || before == '('
        }
    }
}
