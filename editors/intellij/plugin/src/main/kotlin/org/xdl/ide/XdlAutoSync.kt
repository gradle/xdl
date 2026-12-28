package org.xdl.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The automatic sync of the advanced setting [SETTING], by the rule of `docs/specs/intellij-agent-integration.md`
 * §5.5. It takes the place of the offer of [XdlStaleSync], which gives it the build of each report of a change on
 * disk. It requests the runs of `xdl-gradle-sync` from [XdlGradleSync].
 *
 * Deliberate: it follows the reports of the server, and watches no file itself. See §5.3.
 */
@Service(Service.Level.PROJECT)
class XdlAutoSync(private val project: Project) : Disposable {

    /** The last scheduled start of a run of each build, by the build; see [changedOnDisk]. */
    private val scheduled = ConcurrentHashMap<Path, ScheduledFuture<*>>()

    /**
     * Schedules a run for [build], to start [DEBOUNCE_MILLIS] after this call. Cancels the pending start of an earlier
     * call for [build], so that the reports of one moment, such as those of a Save All, give one run.
     */
    fun changedOnDisk(build: Path) {
        scheduled.compute(build) { _, earlier ->
            earlier?.cancel(false)
            AppExecutorUtil.getAppScheduledExecutorService()
                .schedule({ sync(build) }, DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS)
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
