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
import java.nio.file.Path

/**
 * The automatic sync of the advanced setting [SETTING], by the rule of `docs/specs/intellij-agent-integration.md`
 * §5.5. It takes the place of the offer of [XdlStaleSync], which gives it the build and the document of each report
 * of a stale sync. It requests the runs of `xdl-gradle-sync` from [XdlGradleSync], and keeps the documents to sync
 * again in [StaleFiles].
 */
@Service(Service.Level.PROJECT)
class XdlAutoSync(private val project: Project) : Disposable {

    private val stale = StaleFiles()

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
     * Syncs the schemas of [build] for a report of a stale sync. [file] is the real path of the document of the
     * report ([XdlStaleSync.real]), or null for a report with no document, which gets one run at once. Flags a
     * document ([StaleFiles.flagged]). Its run starts at once when it has no unsaved change, and at its save
     * otherwise.
     */
    fun stale(build: Path, file: Path?) {
        if (file == null) {
            LOG.info("The sync of $build may be stale: syncing its XDL schemas.")
            XdlGradleSync.of(project).request(build)
            return
        }
        stale.flagged(file, build)
        if (unsaved(file)) {
            LOG.info("The sync of $build may be stale: its XDL schemas sync when $file is saved.")
        } else {
            sync(file, build)
        }
    }

    /**
     * Requests a run for the build of [file], a real path, when [file] is flagged. The listener of `init` calls it at
     * each content change of a file on disk, also at a change that another program writes.
     */
    private fun saved(file: Path) {
        if (!enabled()) {
            stale.clear()
            return
        }
        val build = stale.saved(file) ?: return
        sync(file, build)
    }

    /**
     * Requests a run for [build]. Drops the flag of [file] when that run succeeds and read the last save of [file]
     * ([StaleFiles.synced]).
     */
    private fun sync(file: Path, build: Path) {
        val saves = stale.saves(file)
        LOG.info("Syncing the XDL schemas of $build for $file.")
        XdlGradleSync.of(project).request(build).thenAccept { result ->
            if (result?.exitCode == 0 && !project.isDisposed) stale.synced(file, saves, unsaved(file))
        }
    }

    private fun unsaved(file: Path): Boolean {
        val virtual = LocalFileSystem.getInstance().findFileByNioFile(file) ?: return false
        return ReadAction.compute<Boolean, RuntimeException> { FileDocumentManager.getInstance().isFileModified(virtual) }
    }

    // The service is a `Disposable` only as the parent of the connection of `init`, and has nothing else to release.
    override fun dispose() {}

    companion object {
        /** The `id` of the `<advancedSetting>` in `plugin.xml` that turns the automatic sync on. */
        const val SETTING = "xdl.sync.automatic"

        private val LOG = Logger.getInstance(XdlAutoSync::class.java)

        @JvmStatic
        fun of(project: Project): XdlAutoSync = project.getService(XdlAutoSync::class.java)

        @JvmStatic
        fun enabled(): Boolean = AdvancedSettings.getBoolean(SETTING)
    }
}
