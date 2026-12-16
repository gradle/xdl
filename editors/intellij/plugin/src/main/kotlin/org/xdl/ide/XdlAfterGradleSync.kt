package org.xdl.ide

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.redhat.devtools.lsp4ij.LanguageServerManager
import com.redhat.devtools.lsp4ij.ServerStatus
import java.nio.file.Path

/** The steps of the plugin after a Gradle sync ends with success (`docs/specs/intellij-agent-integration.md` §3). */
object XdlAfterGradleSync {

    private val LOG = Logger.getInstance(XdlAfterGradleSync::class.java)

    /**
     * Whether a server that runs the program [running] must restart for the program [discovered] of a new discovery.
     * A null program is the bundled server.
     *
     * Deliberate: the bundled server does not replace a running server, although their programs differ. A discovery
     * gives the bundled server also when a wrapper fails.
     */
    fun mustRestart(running: Path?, discovered: Path?): Boolean = discovered != null && running != discovered

    /**
     * Runs the steps for the build at [root], on a pooled thread. It returns before they end, since the discovery can
     * run a wrapper ([XdlServerConnectionProvider.discover]).
     */
    @JvmStatic
    fun run(project: Project, root: Path) {
        ApplicationManager.getApplication().executeOnPooledThread {
            if (project.isDisposed) return@executeOnPooledThread
            val tools = XdlTools.of(project)
            try {
                val choice = XdlServerConnectionProvider.discover(project)
                // Deliberate: a discovery that gives no Gradle home is not recorded, and the project keeps its tools
                // directory; see `mustRestart`.
                if (choice.gradleHome() != null) tools.discovered(choice.gradleHome())
                val started = tools.started()
                if (started != null && mustRestart(started.program, choice.program())) {
                    val servers = LanguageServerManager.getInstance(project)
                    val status = servers.getServerStatus(XdlLanguageServerFactory.SERVER_ID)
                    // Deliberate: the restart is a `start` with `forceRestart`, and only of a server that is started
                    // or starting. It is not a `stop` and then a `start`. LSP4IJ's `LanguageServerManager.stop`
                    // disables the server and its `start` enables it, so the pair would start a server that the user
                    // stopped.
                    if (status == ServerStatus.started || status == ServerStatus.starting) {
                        LOG.info("The XDL language server changes after the Gradle sync of $root: ${started.program} -> ${choice.program()}")
                        servers.start(XdlLanguageServerFactory.SERVER_ID, LanguageServerManager.StartOptions().setForceRestart(true))
                    } else {
                        LOG.info("The XDL language server is $status: no restart for ${choice.program()} after the Gradle sync of $root.")
                    }
                }
                LOG.info("The XDL tools after the Gradle sync of $root: ${tools.toolsDir()?.dir} (${choice.source()})")
            } catch (e: Exception) {
                LOG.warn("Cannot find the XDL language server after the Gradle sync of $root", e)
            }
            XdlGradleSync.of(project).request(root)
        }
    }
}
