package org.xdl.ide.classref

import com.google.gson.JsonObject
import com.intellij.codeInsight.completion.impl.CamelHumpMatcher
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase
import org.eclipse.lsp4j.CompletionItem
import org.xdl.ide.classref.java.JavaClassRefLookup
import org.xdl.ide.classref.ClassRef

/**
 * The classes that a `ClassRef` slot offers from the class index of the Java plugin ([JavaClassRefLookup]), and the
 * reading of the server's marker ([ClassRefCompletion.markedSlot]).
 */
class ClassRefLookupTest : LightJavaCodeInsightFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        myFixture.addClass("package org.gradle.api; public interface Plugin<T> { void apply(T target); }")
        myFixture.addClass(
            """
            package com.example;
            public class GreetingPlugin implements org.gradle.api.Plugin<Object> {
                public void apply(Object target) {
                    Runnable r = new Runnable() { public void run() {} };
                    class Local implements org.gradle.api.Plugin<Object> { public void apply(Object t) {} }
                }
                public static class Nested implements org.gradle.api.Plugin<Object> { public void apply(Object t) {} }
            }
            """.trimIndent(),
        )
        myFixture.addClass("package com.example; public abstract class BasePlugin implements org.gradle.api.Plugin<Object> {}")
        myFixture.addClass("package com.example; public class Other {}")
        myFixture.addClass("package com.example; public class Odd${'$'}Name {}")
    }

    private fun names(ref: ClassRef, typed: String): List<String> =
        JavaClassRefLookup().candidates(project, ref, CamelHumpMatcher(typed, false), LIMIT).map { it.qualifiedName }

    fun testTheRegisteredLookupIsTheJavaIndex() {
        assertTrue(ClassRefLookup.available())
        assertTrue(ClassRefLookup.EP.extensionList.any { it is JavaClassRefLookup })
    }

    fun testASupertypeOffersItsInheritorsThatJavaCanName() {
        assertEquals(
            listOf("com.example.BasePlugin", "com.example.GreetingPlugin"),
            names(ClassRef("org.gradle.api.Plugin", nestedAllowed = false), ""),
        )
        assertEquals(
            listOf("com.example.BasePlugin", "com.example.GreetingPlugin", "com.example.GreetingPlugin.Nested"),
            names(ClassRef("org.gradle.api.Plugin"), ""),
        )
    }

    fun testNamesMatchBySimpleOrQualifiedNameAndCamelHumps() {
        val plugin = ClassRef("org.gradle.api.Plugin")
        assertEquals(listOf("com.example.GreetingPlugin"), names(plugin, "GrP"))
        assertEquals(listOf("com.example.GreetingPlugin", "com.example.GreetingPlugin.Nested"), names(plugin, "com.example.Gree"))
        assertEquals(listOf("com.example.GreetingPlugin.Nested"), names(plugin, "Nest"))
    }

    fun testWithoutASupertypeAnyClassThatIsTyped() {
        assertEquals(listOf("com.example.Other"), names(ClassRef(), "Oth"))
        // A supertype that the project does not have.
        assertEquals(listOf("com.example.Other"), names(ClassRef("org.missing.Plugin"), "Oth"))
        // A typed package, which has a class with `$` in its name.
        val inPackage = names(ClassRef(), "com.example.")
        assertTrue(inPackage.toString(), "com.example.Other" in inPackage && "com.example.GreetingPlugin" in inPackage)
        assertFalse(inPackage.toString(), inPackage.any { '$' in it })
        assertEquals(emptyList<String>(), names(ClassRef(), ""))
    }

    fun testAShortPrefixKeepsTheBestMatchesWithinTheLimit() {
        // Names that also match `Hot` by camel humps, and sort before `HotReloadReaction`.
        (1..80).forEach { myFixture.addClass("package com.lib; public class HoTable$it {}") }
        myFixture.addClass("package sample.reactions; public class HotReloadReaction {}")
        assertTrue(names(ClassRef(), "HoTa").size == LIMIT)
        assertTrue(names(ClassRef(), "Hot").toString(), "sample.reactions.HotReloadReaction" in names(ClassRef(), "Hot"))
    }

    fun testTheServersMarkerIsRead() {
        val marker = CompletionItem("JVM class").apply {
            data = JsonObject().apply {
                add(ClassRefCompletion.MARKER_KEY, JsonObject().apply { addProperty("supertype", "org.gradle.api.Plugin"); addProperty("nested", false) })
            }
        }
        assertEquals(ClassRef("org.gradle.api.Plugin", nestedAllowed = false), ClassRefCompletion.markedSlot(marker))
        val anyClass = CompletionItem("JVM class").apply { data = JsonObject().apply { add(ClassRefCompletion.MARKER_KEY, JsonObject()) } }
        assertEquals(ClassRef(), ClassRefCompletion.markedSlot(anyClass))
        assertNull(ClassRefCompletion.markedSlot(CompletionItem("port")))
    }

    private companion object {
        /** The limit that [names] passes to the lookup. */
        const val LIMIT = 50
    }
}
