package org.xdl.ide

import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.testFramework.LightVirtualFile
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * The runs of `xdl-gradle-sync`, which writes the manifest from which the server resolves a `.gradle.xdl` file
 * (`docs/specs/intellij-agent-integration.md` §5).
 *
 * TODO: Request a run when a plugin descriptor of the project is saved (§5.2). Today only the end of a Gradle sync
 * and the action of the user request a run.
 */
@Service(Service.Level.PROJECT)
class XdlGradleSync(private val project: Project) {

    private val queue = RunQueue<Path, XdlProcessResult?>()

    /**
     * The roots whose next run covers a request of the user. That run shows the balloon of a success, also when the
     * request of the user joined a run that another request had queued.
     */
    private val loud = ConcurrentHashMap.newKeySet<Path>()

    /**
     * The future of the run that covers a request for the build at [root]. It completes with the result of that run,
     * or with null when the build has no tools directory with the program ([XdlTools.toolsDirOf]). Starts a run when
     * none is active for [root] ([RunQueue]). [quiet] is false for a request of the user, whose run shows a balloon at
     * a success too.
     */
    fun request(root: Path, quiet: Boolean = true): CompletableFuture<XdlProcessResult?> {
        if (commandOf(root) == null) {
            LOG.info("No run of $PROGRAM for $root: the build has no tools directory with the program.")
            return CompletableFuture.completedFuture(null)
        }
        if (!quiet) loud.add(root)
        val request = queue.request(root)
        if (request.start) start(root, request.result)
        return request.result
    }

    /**
     * The future of the runs for the linked builds, which completes with their results in the order of the builds.
     * Requests a run for each build ([request]).
     */
    fun requestAll(quiet: Boolean = true): CompletableFuture<List<Pair<Path, XdlProcessResult?>>> {
        val roots = LinkedGradleBuilds.all(project).map { it.root() }.distinct()
        val runs = roots.map { root -> request(root, quiet).thenApply { root to it } }
        return CompletableFuture.allOf(*runs.toTypedArray()).thenApply { runs.map { it.join() } }
    }

    private fun commandOf(root: Path): List<String>? =
        XdlTools.of(project).toolsDirOf(root)?.let { command(it, root, it.program(PROGRAM)) }

    private fun start(root: Path, future: CompletableFuture<XdlProcessResult?>) {
        val quiet = !loud.remove(root)
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, "Syncing XDL schemas of ${root.fileName}", true) {
            override fun run(indicator: ProgressIndicator) {
                var result: XdlProcessResult? = null
                try {
                    indicator.isIndeterminate = true
                    // Deliberate: the run computes its command now, and does not take the command of its request. The
                    // Gradle of the build can change while the run before it is active.
                    val command = commandOf(root)
                    if (command != null) {
                        val javaHome = LinkedGradleBuilds.javaHomeOf(project, root)?.toString() ?: XdlServerConnectionProvider.ideJavaHome()
                        LOG.info("$PROGRAM command: JAVA_HOME=$javaHome ${command.joinToString(" ")}")
                        result = try {
                            XdlProcess.run(command, root, javaHome, cancelled = { indicator.isCanceled })
                        } catch (e: IOException) {
                            XdlProcessResult(-1, "", "cannot run $PROGRAM: ${e.message}")
                        }
                        LOG.info("$PROGRAM exited with ${result.exitCode}: ${result.lastLine()}")
                        if (!indicator.isCanceled && !project.isDisposed) report(root, result, quiet)
                    }
                } finally {
                    // A run that throws still ends in `queue` and completes `future`. Otherwise `root` stays active,
                    // and gets no further run.
                    val following = queue.finished(root)
                    future.complete(result)
                    if (following != null) start(root, following)
                }
            }
        })
    }

    private fun report(root: Path, result: XdlProcessResult, quiet: Boolean) {
        val group = NotificationGroupManager.getInstance().getNotificationGroup(XdlLanguageServerFactory.NOTIFICATION_GROUP)
        if (result.exitCode == 0) {
            if (!quiet) {
                group.createNotification("XDL schemas synced", result.stdout.trim(), NotificationType.INFORMATION).notify(project)
            }
            return
        }
        val text = "$ ${PROGRAM} sync $root\n\n${result.stderr}\n${result.stdout}"
        group.createNotification("XDL schema sync failed", result.lastLine(), NotificationType.WARNING)
            .addAction(NotificationAction.createSimple("Show output") {
                FileEditorManager.getInstance(project).openFile(LightVirtualFile("xdl-gradle-sync.log", text), true)
            })
            .notify(project)
    }

    companion object {
        const val PROGRAM = "xdl-gradle-sync"

        private val LOG = Logger.getInstance(XdlGradleSync::class.java)

        @JvmStatic
        fun of(project: Project): XdlGradleSync = project.getService(XdlGradleSync::class.java)

        /** The command line of a run of [program] for the build at [root], with the Gradle of [tools]. */
        fun command(tools: XdlToolsDir, root: Path, program: Path?): List<String>? =
            program?.let { listOf(it.toString(), "sync", root.toString(), "--gradle-installation", tools.gradleHome.toString()) }
    }
}
