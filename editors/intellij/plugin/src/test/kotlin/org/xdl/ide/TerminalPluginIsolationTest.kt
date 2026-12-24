package org.xdl.ide

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The check that only the package `org.xdl.ide.terminal`, whose class `xdl-terminal.xml` registers, imports a class of
 * the Terminal plugin, as [GradlePluginIsolationTest] checks for the Gradle plugin.
 */
class TerminalPluginIsolationTest {

    @Test
    fun onlyTheTerminalPartUsesTheTerminalPlugin() {
        // The test runs in the plugin build's directory.
        val main = File("src/main")
        val optional = File(main, "kotlin/org/xdl/ide/terminal")
        val offenders = main.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") && !it.startsWith(optional) }
            .filter { file -> file.readLines().any { line -> line.trim().startsWith("import org.jetbrains.plugins.terminal.") } }
            .map { it.path }
            .toList()
        assertEquals(emptyList<String>(), offenders)
        val registered = File(main, "resources/META-INF/xdl-terminal.xml").readText()
        assertEquals(true, "org.xdl.ide.terminal.XdlTerminalEnvironment" in registered)
        val pluginXml = File(main, "resources/META-INF/plugin.xml").readText()
        assertEquals(true, """<depends optional="true" config-file="xdl-terminal.xml">org.jetbrains.plugins.terminal</depends>""" in pluginXml)
    }
}
