package org.xdl.ide

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The check that only the package whose classes `xdl-gradle.xml` registers imports a class of the Gradle plugin. The
 * plugin depends on the Gradle plugin optionally (`plugin.xml`), and an IDE without it then loads every other class.
 * The test reads the sources, since the test IDE has the Gradle plugin and would load a stray use with no error.
 */
class GradlePluginIsolationTest {

    @Test
    fun onlyTheOptionalPartUsesTheGradlePlugin() {
        // The test runs in the plugin build's directory.
        val main = File("src/main")
        val optional = File(main, "java/org/xdl/ide/gradle")
        val offenders = main.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") && !it.startsWith(optional) }
            .filter { file -> file.readLines().any { line -> line.trim().startsWith("import org.jetbrains.plugins.gradle.") } }
            .map { it.path }
            .toList()
        assertEquals(emptyList<String>(), offenders)
        val registered = File(main, "resources/META-INF/xdl-gradle.xml").readText()
        assertEquals(true, "org.xdl.ide.gradle.IdeLinkedGradleBuilds" in registered)
        assertEquals(true, "org.xdl.ide.gradle.XdlGradleSyncListener" in registered)
        val pluginXml = File(main, "resources/META-INF/plugin.xml").readText()
        assertEquals(true, """<depends optional="true" config-file="xdl-gradle.xml">com.intellij.gradle</depends>""" in pluginXml)
    }
}
