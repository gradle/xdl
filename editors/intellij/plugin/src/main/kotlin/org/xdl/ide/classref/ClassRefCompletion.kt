package org.xdl.ide.classref

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.completion.impl.CamelHumpMatcher
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import org.eclipse.lsp4j.CompletionItem
import org.xdl.ide.SymbolLiterals
import org.xdl.ide.classref.ClassRef

/**
 * The code editor's half of class-name completion in a `ClassRef` slot (`docs/specs/intellij-lsp4ij-plugin.md` §4.9).
 * At such a slot, the server sends one marker item and no classes, since it has no class information.
 * [XdlCompletionFeature][org.xdl.ide.XdlCompletionFeature] passes the marker here, and the classes of the slot from
 * [ClassRefLookup] join the completion.
 *
 * Each class shows its simple name with its package beside it. It matches by its simple or its qualified name, camel
 * humps included, and writes `:` and its qualified name over the symbol typed so far.
 */
object ClassRefCompletion {

    /** The key of the marker's `data`, a copy of `xdl.lsp.gradle.ClassRefs.MARKER_KEY` on the server. */
    const val MARKER_KEY = "xdl.classRef"

    /** The `initializationOptions` entry that asks the server for the marker. */
    const val OPTION = "classRefCompletion"

    /** At most this many classes join one completion; a longer typed name narrows them. */
    private const val LIMIT = 200

    /** The slot [item] marks, or null when it is an ordinary item. */
    @JvmStatic
    fun markedSlot(item: CompletionItem): ClassRef? {
        val data = item.data as? JsonObject ?: return null
        val ref = data.get(MARKER_KEY) as? JsonObject ?: return null
        val supertype = ref.get("supertype")?.takeUnless(JsonElement::isJsonNull)?.asString
        val nested = ref.get("nested")?.takeUnless(JsonElement::isJsonNull)?.asBoolean ?: true
        return ClassRef(supertype, nested)
    }

    /**
     * Adds the classes of [ref] to [result]. The text that they replace starts at the start of the marker's
     * text edit, the symbol literal typed so far with its `:`. Without that edit, it starts at the symbol
     * typed before the caret, with its `:` when there is one. For example, `implementationClass Gree` and
     * `implementationClass :Gree` both become `implementationClass :a.Greeting`. The classes are matched
     * against the text typed after the `:`.
     */
    @JvmStatic
    fun addClasses(parameters: CompletionParameters, result: CompletionResultSet, item: CompletionItem, ref: ClassRef) {
        val document = parameters.editor.document
        val caret = parameters.offset
        val start = item.textEdit?.left?.range?.start?.let { position ->
            document.getLineStartOffset(position.line) + position.character
        }?.takeIf { it <= caret } ?: SymbolLiterals.symbolStart(document.charsSequence, caret)
        val typed = document.charsSequence.subSequence(start, caret).toString().removePrefix(":")
        val matcher = CamelHumpMatcher(typed, false)
        val classes = ClassRefLookup.candidatesOf(parameters.position.project, ref, matcher, LIMIT)
        if (classes.size >= LIMIT || typed.isEmpty()) result.restartCompletionOnAnyPrefixChange()
        val sink = result.withPrefixMatcher(matcher)
        classes.forEach { sink.addElement(lookup(it, start)) }
    }

    private fun lookup(c: ClassCandidate, start: Int): LookupElement =
        LookupElementBuilder.create(c.element ?: c.qualifiedName, c.qualifiedName)
            .withLookupStrings(listOf(c.simpleName, c.qualifiedName))
            .withPresentableText(c.simpleName)
            .withTailText(if (c.packageName.isEmpty()) null else " (${c.packageName})", true)
            .withIcon(c.icon)
            .withInsertHandler { context, _ -> replace(context, start, c.qualifiedName) }

    /**
     * Writes `:`[qualifiedName] from [start] to the end of what the lookup inserted, and puts the caret after
     * it. Tab also replaces the rest of the symbol after the caret, its dots and dashes included, where the
     * platform's replacement stops at the end of a Java identifier.
     */
    private fun replace(context: InsertionContext, start: Int, qualifiedName: String) {
        val text = ":$qualifiedName"
        val document = context.document
        val end = if (context.completionChar == Lookup.REPLACE_SELECT_CHAR) SymbolLiterals.symbolEnd(document.charsSequence, context.tailOffset) else context.tailOffset
        document.replaceString(start, end, text)
        context.editor.caretModel.moveToOffset(start + text.length)
        context.commitDocument()
    }
}
