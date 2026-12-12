package org.xdl.ide

import com.intellij.codeInsight.completion.CompletionInitializationContext
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementDecorator
import com.intellij.openapi.application.WriteAction

/**
 * The acceptance of a completion item in a symbol literal (`:name`, `:a.b.C`), with the keys that IntelliJ gives
 * other languages (`docs/specs/intellij-lsp4ij-plugin.md` §4.6). An item matches what was typed, with or without its
 * `:`. Enter replaces the literal up to the caret, and Tab also replaces the rest of the literal after the caret.
 *
 * The platform has no symbol literal. On Tab, its replacement stops at the end of a Java identifier, that is, at the
 * first `.` or `-` after the caret. LSP4IJ replaces nothing after the caret.
 */
object SymbolLiterals {

    /** Whether [c] can be in the name of a symbol, after its `:`. */
    @JvmStatic
    fun isSymbolPart(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '.' || c == '-'

    /** The start of the symbol typed before [caret]: its `:` when it has one, else the first character of its name. */
    @JvmStatic
    fun symbolStart(text: CharSequence, caret: Int): Int {
        var i = caret
        while (i > 0 && isSymbolPart(text[i - 1])) i--
        return if (i > 0 && text[i - 1] == ':') i - 1 else i
    }

    /** The end of the symbol that contains [offset], after the name characters from [offset] on. */
    @JvmStatic
    fun symbolEnd(text: CharSequence, offset: Int): Int {
        var i = offset
        while (i < text.length && isSymbolPart(text[i])) i++
        return i
    }

    /** Whether [text], the text that an item writes, is a symbol literal. */
    @JvmStatic
    fun isSymbol(text: String?): Boolean = text != null && text.length > 1 && text[0] == ':' && isSymbolPart(text[1])

    /** [element], an item of the server that writes a symbol, decorated to be accepted as a symbol. */
    @JvmStatic
    fun symbolItem(element: LookupElement): LookupElement = SymbolItem(element)

    private class SymbolItem(delegate: LookupElement) : LookupElementDecorator<LookupElement>(delegate) {

        override fun getAllLookupStrings(): Set<String> =
            delegate.allLookupStrings.flatMapTo(LinkedHashSet()) { if (isSymbol(it)) listOf(it, it.substring(1)) else listOf(it) }

        override fun handleInsert(context: InsertionContext) {
            if (context.completionChar == Lookup.REPLACE_SELECT_CHAR) {
                val document = context.document
                val caret = context.getOffset(CompletionInitializationContext.SELECTION_END_OFFSET)
                val end = symbolEnd(document.charsSequence, caret)
                if (end > caret) WriteAction.run<RuntimeException> { document.deleteString(caret, end) }
            }
            delegate.handleInsert(context)
        }
    }
}
