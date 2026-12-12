package org.xdl.ide

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.completion.CodeCompletionHandlerBase
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionContributorEP
import com.intellij.codeInsight.completion.CompletionInitializationContext
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.extensions.PluginId
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * The acceptance of a symbol item of the server, such as the member `:a.b` of a `Symbol` set, by the keys of
 * [SymbolLiterals]. The tests use a `.txt` file, where LSP4IJ adds no items.
 */
class SymbolLiteralItemTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        val plugin = PluginManagerCore.getPlugin(PluginId.getId("org.xdl.ide"))!!
        CompletionContributor.EP.point.registerExtension(
            CompletionContributorEP("TEXT", ServerItems::class.java.name, plugin),
            testRootDisposable,
        )
        CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = false
    }

    override fun tearDown() {
        try {
            CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = true
        } finally {
            super.tearDown()
        }
    }

    private fun accept(before: String, pick: String, char: Char, after: String) {
        myFixture.configureByText("p.txt", before)
        myFixture.completeBasic()
        val lookup = myFixture.lookup ?: error("no lookup for: $before")
        val item = lookup.items.firstOrNull { it.lookupString == pick }
            ?: error("$pick is not offered for: $before; offered: ${lookup.items.map { it.lookupString }}")
        lookup.currentItem = item
        myFixture.finishLookup(char)
        val text = myFixture.editor.document.text
        val caret = myFixture.editor.caretModel.offset
        assertEquals(before, after, text.substring(0, caret) + "<caret>" + text.substring(caret))
    }

    fun testEnterReplacesTheLiteralUpToTheCaret() {
        accept("d :a<caret>\n", ":a.b", Lookup.NORMAL_SELECT_CHAR, "d :a.b<caret>\n")
        accept("d :a.<caret>\n", ":a.b", Lookup.NORMAL_SELECT_CHAR, "d :a.b<caret>\n")
        accept("d :<caret>\n", ":a.b", Lookup.NORMAL_SELECT_CHAR, "d :a.b<caret>\n")
        accept("d :a<caret>.x\n", ":a.b", Lookup.NORMAL_SELECT_CHAR, "d :a.b<caret>.x\n")
    }

    fun testTabReplacesTheRestOfTheLiteralToo() {
        accept("d :a<caret>.x-y\n", ":a.b", Lookup.REPLACE_SELECT_CHAR, "d :a.b<caret>\n")
        accept("ds [:a<caret>.x, :c]\n", ":a.b", Lookup.REPLACE_SELECT_CHAR, "ds [:a.b<caret>, :c]\n")
        accept("d :<caret>a.x\n", ":a.b", Lookup.REPLACE_SELECT_CHAR, "d :a.b<caret>\n")
    }

    fun testANameTypedWithoutItsColonGainsOne() {
        accept("d a<caret>\n", ":a.b", Lookup.NORMAL_SELECT_CHAR, "d :a.b<caret>\n")
        accept("d c<caret>\n", ":c.d", Lookup.NORMAL_SELECT_CHAR, "d :c.d<caret>\n")
        accept("d c<caret>.x\n", ":c.d", Lookup.REPLACE_SELECT_CHAR, "d :c.d<caret>\n")
    }

    /**
     * A stand-in for LSP4IJ's item, which requires a running server, for its acceptance only. It writes [text] from
     * [start] to the caret. Like LSP4IJ's item, it carries `DIRECT_INSERTION`, so the platform inserts nothing before
     * its insert handler runs.
     */
    class ServerItem(private val text: String, private val start: Int) : LookupElement() {
        init {
            putUserData(CodeCompletionHandlerBase.DIRECT_INSERTION, true)
        }

        override fun getLookupString(): String = text

        override fun handleInsert(context: InsertionContext) {
            val end = context.getOffset(CompletionInitializationContext.SELECTION_END_OFFSET)
            WriteAction.run<RuntimeException> { context.document.replaceString(start, end, text) }
            context.editor.caretModel.moveToOffset(start + text.length)
        }
    }

    /**
     * A stand-in for the server, which offers the members `:a.b`, `:a.c` and `:c.d`. The edit of each item covers the
     * literal before the caret, when there is one, and else the word before the caret. It adds each item as
     * `addSymbolItem` in [XdlCompletionFeature] does.
     */
    class ServerItems : CompletionContributor() {
        override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
            val text = parameters.editor.document.charsSequence
            val caret = parameters.offset
            val literal = SymbolLiterals.symbolStart(text, caret).takeIf { it < caret && text[it] == ':' }
            var word = caret
            while (word > 0 && Character.isJavaIdentifierPart(text[word - 1])) word--
            val sink = if (literal != null) result.withPrefixMatcher(text.substring(literal, caret)) else result
            for (member in listOf(":a.b", ":a.c", ":c.d")) {
                sink.addElement(SymbolLiterals.symbolItem(ServerItem(member, literal ?: word)))
            }
            result.stopHere()
        }
    }
}
