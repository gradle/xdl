package org.xdl.ide.terminal

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import org.jetbrains.plugins.terminal.startup.MutableShellExecOptions
import org.jetbrains.plugins.terminal.startup.ShellExecOptionsCustomizer
import org.xdl.ide.XdlTools

/**
 * The environment of a new shell session of the IDE terminal, for a project with a tools directory
 * (`docs/specs/intellij-agent-integration.md` §4). `xdl-terminal.xml` registers it.
 */
class XdlTerminalEnvironment : ShellExecOptionsCustomizer {

    override fun customizeExecOptions(project: Project, shellExecOptions: MutableShellExecOptions) {
        val tools = XdlTools.of(project).toolsDir() ?: return
        // Deliberate: the entry goes at the end of `PATH`, and not at its start; see
        // `docs/specs/intellij-agent-integration.md` §4.
        shellExecOptions.appendEntryToPATH(tools.bin)
        shellExecOptions.setEnvironmentVariableToPath(TOOLS_DIR_VARIABLE, tools.dir)
        LOG.info("The terminal session gets ${tools.bin} on PATH and $TOOLS_DIR_VARIABLE.")
    }

    companion object {
        const val TOOLS_DIR_VARIABLE = "XDL_TOOLS_DIR"

        private val LOG = Logger.getInstance(XdlTerminalEnvironment::class.java)
    }
}
