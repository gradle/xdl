package org.xdl.ide.classref

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The check that only the package whose class `xdl-java.xml` registers imports a class of the Java plugin, from the
 * list below. The plugin depends on the Java plugin optionally (`plugin.xml`), and an IDE without it then loads every
 * other class. The test reads the sources, since the test IDE has the Java plugin and would load a stray use with no
 * error.
 */
class JavaPluginIsolationTest {

    /**
     * The classes of the Java plugin that the lookup uses. The other classes of `com.intellij.psi` it uses are the
     * platform's.
     */
    private val javaPlugin = listOf(
        "com.intellij.psi.JavaPsiFacade", "com.intellij.psi.PsiClass", "com.intellij.psi.PsiAnonymousClass",
        "com.intellij.psi.PsiTypeParameter", "com.intellij.psi.search.PsiShortNamesCache",
        "com.intellij.psi.search.searches.ClassInheritorsSearch", "com.intellij.psi.util.PsiUtil",
    )

    @Test
    fun onlyTheOptionalPartUsesTheJavaPlugin() {
        // The test runs in the plugin build's directory.
        val main = File("src/main")
        val optional = File(main, "kotlin/org/xdl/ide/classref/java")
        val offenders = main.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") && !it.startsWith(optional) }
            .filter { file -> file.readLines().any { line -> javaPlugin.any { name -> line.trim().removeSuffix(";") == "import $name" } } }
            .map { it.path }
            .toList()
        assertEquals(emptyList<String>(), offenders)
        val registered = File(main, "resources/META-INF/xdl-java.xml").readText()
        assertEquals(true, "org.xdl.ide.classref.java.JavaClassRefLookup" in registered)
        val pluginXml = File(main, "resources/META-INF/plugin.xml").readText()
        assertEquals(true, """<depends optional="true" config-file="xdl-java.xml">com.intellij.java</depends>""" in pluginXml)
    }
}
