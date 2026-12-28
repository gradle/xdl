package org.xdl.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.util.concurrency.AppExecutorUtil
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The automatic sync of the advanced setting [SETTING], by the rule of `docs/specs/intellij-agent-integration.md`
 * §5.5. It takes the place of the offer of [XdlStaleSync], which gives it the build and the document of each report
 * of a stale sync. It requests the runs of `xdl-gradle-sync` from [XdlGradleSync], and keeps the documents to sync
 * again in [StaleFiles].
 */
@Service(Service.Level.PROJECT)
class XdlAutoSync(private val project: Project) : Disposable {

    private val stale = StaleFiles()

    /** The last scheduled start of a run of each build, by the build; see [schedule]. */
    private val scheduled = ConcurrentHashMap<Path, ScheduledFuture<*>>()

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                for (event in events) {
                    if (event !is VFileContentChangeEvent) continue
                    val file = runCatching { Path.of(event.path) }.getOrNull() ?: continue
                    saved(XdlStaleSync.real(file))
                }
            }
        })
    }

    /**
     * Takes a report of a stale sync of [build]. [file] is the real path of the document of the report
     * ([XdlStaleSync.real]), or null for a report with no document. Flags a document ([StaleFiles.flagged]). Schedules
     * a run ([schedule]), unless the document has an unsaved change. [saved] then schedules the run at its save.
     */
    fun stale(build: Path, file: Path?) {
        if (file != null) {
            stale.flagged(file, build)
            if (unsaved(file)) {
                LOG.info("The sync of $build may be stale: its XDL schemas sync when $file is saved.")
                return
            }
        }
        schedule(build)
    }

    /**
     * Schedules a run for the build of [file], a real path, when [file] is flagged. The listener of `init` calls it at
     * each content change of a file on disk, also at a change that another program writes.
     */
    private fun saved(file: Path) {
        if (!enabled()) {
            stale.clear()
            return
        }
        val build = stale.saved(file) ?: return
        schedule(build)
    }

    /**
     * Schedules a run for [build], to start [DEBOUNCE_MILLIS] after this call. Cancels the pending start of an earlier
     * call for [build], so that the saves of one moment give one run.
     */
    private fun schedule(build: Path) {
        scheduled.compute(build) { _, earlier ->
            earlier?.cancel(false)
            AppExecutorUtil.getAppScheduledExecutorService().schedule({ sync(build) }, DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS)
        }
    }

    /**
     * Requests a run for [build], for every flagged file of [build] ([StaleFiles.filesOf]). Marks [build] as changed
     * for the IDE ([LinkedGradleBuilds.markChanged]), and starts no Gradle sync. Drops the flag of each such file whose
     * last save the run read, when the run succeeds ([StaleFiles.synced]).
     *
     * Deliberate: it marks [build] here, after the save, and not at the report in [stale]. A report comes at the first
     * keystroke of an edit, and the IDE may start its Gradle sync when the plugin marks the build.
     */
    private fun sync(build: Path) {
        if (project.isDisposed) return
        val files = stale.filesOf(build)
        LOG.info("Syncing the XDL schemas of $build for ${files.keys}.")
        // TODO: Give a save one run when the IDE starts a Gradle sync for this mark. Today the run after that Gradle
        // sync is a second run for the same save.
        LinkedGradleBuilds.EP.extensionList.forEach { it.markChanged(project, build) }
        XdlGradleSync.of(project).request(build).thenAccept { result ->
            if (result?.exitCode == 0 && !project.isDisposed) {
                files.forEach { (file, saves) -> stale.synced(file, saves, unsaved(file)) }
            }
        }
    }

    private fun unsaved(file: Path): Boolean {
        val virtual = LocalFileSystem.getInstance().findFileByNioFile(file) ?: return false
        return ReadAction.compute<Boolean, RuntimeException> { FileDocumentManager.getInstance().isFileModified(virtual) }
    }

    override fun dispose() {
        scheduled.values.forEach { it.cancel(false) }
        scheduled.clear()
    }

    companion object {
        /** The `id` of the `<advancedSetting>` in `plugin.xml` that turns the automatic sync on. */
        const val SETTING = "xdl.sync.automatic"

        const val DEBOUNCE_MILLIS = 1000L

        private val LOG = Logger.getInstance(XdlAutoSync::class.java)

        @JvmStatic
        fun of(project: Project): XdlAutoSync = project.getService(XdlAutoSync::class.java)

        @JvmStatic
        fun enabled(): Boolean = AdvancedSettings.getBoolean(SETTING)
    }
}
