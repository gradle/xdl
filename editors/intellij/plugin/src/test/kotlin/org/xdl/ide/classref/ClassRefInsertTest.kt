package org.xdl.ide.classref

import com.google.gson.JsonObject
import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionContributorEP
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginId
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.xdl.ide.classref.ClassRef

/**
 * What accepting a class at a `ClassRef` slot writes in the code editor ([ClassRefCompletion]). The test files are
 * `.txt` files, so that LSP4IJ, whose contributor would ask a server, takes no part.
 */
class ClassRefInsertTest : LightJavaCodeInsightFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        myFixture.addClass("package org.gradle.api; public interface Plugin<T> { void apply(T target); }")
        myFixture.addClass("package com.example; public class GreetingPlugin implements org.gradle.api.Plugin<Object> { public void apply(Object t) {} }")
        myFixture.addClass("package com.example; public class GoodbyePlugin implements org.gradle.api.Plugin<Object> { public void apply(Object t) {} }")
        val plugin = PluginManagerCore.getPlugin(PluginId.getId("org.xdl.ide"))!!
        CompletionContributor.EP.point.registerExtension(
            CompletionContributorEP("TEXT", MarkerContributor::class.java.name, plugin),
            testRootDisposable,
        )
        // The setting is off, since IntelliJ would otherwise insert a single class at once, with Enter. Each test
        // picks its key.
        CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = false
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

    fun testEnterReplacesTheLiteralTypedSoFar() {
        accept("implementationClass :Gree<caret>\n", "com.example.GreetingPlugin", Lookup.NORMAL_SELECT_CHAR,
            "implementationClass :com.example.GreetingPlugin<caret>\n")
    }

    fun testANameWithoutItsColonGainsOne() {
        accept("implementationClass Gree<caret>\n", "com.example.GreetingPlugin", Lookup.NORMAL_SELECT_CHAR,
            "implementationClass :com.example.GreetingPlugin<caret>\n")
    }

    fun testABareColonIsReplaced() {
        accept("implementationClass :<caret>\n", "com.example.GreetingPlugin", Lookup.NORMAL_SELECT_CHAR,
            "implementationClass :com.example.GreetingPlugin<caret>\n")
    }

    fun testABareColonIsReplacedWhenTheServerSendsNoEdit() {
        noEdit = true
        accept("implementationClass :<caret>\n", "com.example.GreetingPlugin", Lookup.NORMAL_SELECT_CHAR,
            "implementationClass :com.example.GreetingPlugin<caret>\n")
    }

    fun testADottedPartialIsReplaced() {
        accept("implementationClass :com.example.Gree<caret>\n", "com.example.GreetingPlugin", Lookup.NORMAL_SELECT_CHAR,
            "implementationClass :com.example.GreetingPlugin<caret>\n")
        accept("implementationClass com.example.Gree<caret>\n", "com.example.GreetingPlugin", Lookup.NORMAL_SELECT_CHAR,
            "implementationClass :com.example.GreetingPlugin<caret>\n")
    }

    fun testEnterKeepsTheTextAfterTheCaret() {
        accept("implementationClass :Gree<caret>ting\n", "com.example.GreetingPlugin", Lookup.NORMAL_SELECT_CHAR,
            "implementationClass :com.example.GreetingPlugin<caret>ting\n")
    }

    fun testTabReplacesTheRestOfTheSymbol() {
        accept("implementationClass :Gree<caret>ting\n", "com.example.GreetingPlugin", Lookup.REPLACE_SELECT_CHAR,
            "implementationClass :com.example.GreetingPlugin<caret>\n")
        accept("implementationClass :com.example.Gree<caret>ting.Old-x\n", "com.example.GreetingPlugin", Lookup.REPLACE_SELECT_CHAR,
            "implementationClass :com.example.GreetingPlugin<caret>\n")
        accept("reactions [:Gree<caret>ting.Old, :b]\n", "com.example.GreetingPlugin", Lookup.REPLACE_SELECT_CHAR,
            "reactions [:com.example.GreetingPlugin<caret>, :b]\n")
    }

    fun testWhatIsTypedWhileTheListIsOpenIsReplacedToo() {
        myFixture.configureByText("p.txt", "implementationClass :Gr<caret>\n")
        myFixture.completeBasic()
        myFixture.type("eet")
        assertEquals(listOf("com.example.GreetingPlugin"), myFixture.lookupElementStrings)
        myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
        myFixture.checkResult("implementationClass :com.example.GreetingPlugin<caret>\n")
    }

    fun testADotTypedWhileTheListIsOpenNarrowsToThePackage() {
        myFixture.configureByText("p.txt", "implementationClass :com.ex<caret>\n")
        myFixture.completeBasic()
        myFixture.type("ample.Goo")
        assertEquals(listOf("com.example.GoodbyePlugin"), myFixture.lookupElementStrings)
        myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
        myFixture.checkResult("implementationClass :com.example.GoodbyePlugin<caret>\n")
    }

    fun testTabInTheMiddleOfANameWithoutItsColon() {
        accept("implementationClass com.example.Gree<caret>ting.Old\n", "com.example.GreetingPlugin", Lookup.REPLACE_SELECT_CHAR,
            "implementationClass :com.example.GreetingPlugin<caret>\n")
    }

    /**
     * A stand-in for the server's half. At every completion, it passes a marker to [ClassRefCompletion.addClasses], as
     * [org.xdl.ide.XdlCompletionFeature] does. The text edit of the marker is the symbol literal before the caret,
     * from its `:`, a bare `:` included, as `xdl.lsp.gradle.ClassRefs.marker` sends it. Outside a literal, the marker
     * has no edit.
     */
    class MarkerContributor : CompletionContributor() {
        override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
            val document = parameters.editor.document
            val caret = parameters.offset
            val text = document.charsSequence
            var i = caret
            while (i > 0 && (text[i - 1].isLetterOrDigit() || text[i - 1] in "_.-")) i--
            val marker = CompletionItem("JVM class").apply {
                data = JsonObject().apply { add(ClassRefCompletion.MARKER_KEY, JsonObject()) }
                if (!noEdit && i > 0 && text[i - 1] == ':') {
                    val line = document.getLineNumber(caret)
                    val lineStart = document.getLineStartOffset(line)
                    textEdit = Either.forLeft(TextEdit(Range(Position(line, i - 1 - lineStart), Position(line, caret - lineStart)), ""))
                }
            }
            ClassRefCompletion.addClasses(parameters, result, marker, ClassRef("org.gradle.api.Plugin"))
            result.stopHere()
        }
    }

    override fun tearDown() {
        try {
            noEdit = false
            CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = true
        } finally {
            super.tearDown()
        }
    }

    companion object {
        /**
         * Whether the marker of [MarkerContributor] carries no text edit, as from a server that sends none before a
         * bare `:`.
         */
        @JvmStatic
        var noEdit = false
    }
}
