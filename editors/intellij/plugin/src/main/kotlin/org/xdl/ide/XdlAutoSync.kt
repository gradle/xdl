package org.xdl.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.util.concurrency.AppExecutorUtil
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The automatic sync of the setting [XdlSettings.syncAutomatically], by the rule of
 * `docs/specs/intellij-agent-integration.md` §5.5. It takes the place of the offer of [XdlStaleSync]. For a change on
 * disk, [XdlStaleSync] gives it the build of the report. For an edit that is not on disk, [XdlStaleSync] gives it the
 * document of the report. It requests the runs of `xdl-gradle-sync` from [XdlGradleSync].
 *
 * Deliberate: it follows the reports of the server, and watches no file itself. See §5.3.
 */
@Service(Service.Level.PROJECT)
class XdlAutoSync(private val project: Project) : Disposable {

    /** The last scheduled start of a run of each build, by the build; see [changedOnDisk]. */
    private val scheduled = ConcurrentHashMap<Path, ScheduledFuture<*>>()

    /** The last scheduled save of each document, by its file; see [changedInEditor]. */
    private val saves = ConcurrentHashMap<Path, ScheduledFuture<*>>()

    /**
     * Schedules a run for [build], to start [SAVES_MERGE_MILLIS] after this call. Cancels the pending start of an
     * earlier call for [build], so that the reports of one moment, such as those of a Save All, give one run.
     */
    fun changedOnDisk(build: Path) {
        scheduled.compute(build) { _, earlier ->
            earlier?.cancel(false)
            AppExecutorUtil.getAppScheduledExecutorService()
                .schedule({ sync(build) }, SAVES_MERGE_MILLIS, TimeUnit.MILLISECONDS)
        }
    }

    /**
     * Schedules a save of the document of [file], [TYPING_PAUSE_MILLIS] after this call. Cancels the pending save of
     * an earlier call for [file], so that the reports of the keystrokes of one edit give one save. With the save, a
     * run does not wait for the IDE to save the document (`docs/specs/intellij-agent-integration.md` §5.5).
     *
     * TODO: Show no failure for a pause in the middle of an edit. Today the save writes a settings file that may not
     * parse, and the run then fails with a balloon.
     */
    fun changedInEditor(file: Path) {
        saves.compute(file) { _, earlier ->
            earlier?.cancel(false)
            AppExecutorUtil.getAppScheduledExecutorService()
                .schedule({ save(file) }, TYPING_PAUSE_MILLIS, TimeUnit.MILLISECONDS)
        }
    }

    /**
     * Saves the document of [file], when the IDE holds an edit of it that is not on disk.
     *
     * Deliberate: it requests no run. The server reports the save as a change on disk, and [changedOnDisk] schedules
     * the run for that report. A request here would give a second run for the same save.
     *
     * Deliberate: it saves only the document of [file], and not every unsaved document. [changedInEditor] counts the
     * pause for each file, and another document can be in the middle of an edit.
     */
    private fun save(file: Path) {
        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed || !enabled()) return@invokeLater
            val documents = FileDocumentManager.getInstance()
            val document = LocalFileSystem.getInstance().findFileByNioFile(file)?.let(documents::getCachedDocument)
            if (document != null && documents.isDocumentUnsaved(document)) documents.saveDocument(document)
        }
    }

    /**
     * Requests a run for [build] ([XdlGradleSync.request]). Marks [build] as changed for the IDE
     * ([LinkedGradleBuilds.markChanged]), and starts no Gradle sync. It does nothing when the setting is off at the
     * start of the run.
     *
     * Deliberate: it marks [build] here, when the run starts, and not at each report in [XdlStaleSync.act]. The server
     * reports each keystroke of an edit, and the IDE may start its Gradle sync when the plugin marks the build.
     */
    private fun sync(build: Path) {
        if (project.isDisposed || !enabled()) return
        LOG.info("The sync of $build is stale: syncing its XDL schemas.")
        // TODO: Give a save one run when the IDE starts a Gradle sync for this mark. Today the run after that Gradle
        // sync is a second run for the same save.
        LinkedGradleBuilds.EP.extensionList.forEach { it.markChanged(project, build) }
        XdlGradleSync.of(project).request(build)
    }

    override fun dispose() {
        (scheduled.values + saves.values).forEach { it.cancel(false) }
        scheduled.clear()
        saves.clear()
    }

    companion object {
        const val TYPING_PAUSE_MILLIS = 1000L

        const val SAVES_MERGE_MILLIS = 250L

        private val LOG = Logger.getInstance(XdlAutoSync::class.java)

        @JvmStatic
        fun of(project: Project): XdlAutoSync = project.getService(XdlAutoSync::class.java)

        @JvmStatic
        fun enabled(): Boolean = XdlSettings.get().syncAutomatically
    }
}
