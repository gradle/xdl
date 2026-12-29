package org.xdl.ide

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import java.net.URI
import java.nio.file.Path

/**
 * The action of the IDE that takes the place of the server's warning of a stale sync
 * (`docs/specs/intellij-agent-integration.md` §5.3). It is the icon that loads the changes of the build, or a run of
 * `xdl-gradle-sync` by [XdlAutoSync] when the automatic sync is on (§5.5). The Gradle sync that the icon starts ends
 * with the run of `xdl-gradle-sync` ([XdlAfterGradleSync]), which is what the warning asks for. The server reports a
 * stale sync with the notification `xdl/syncMayBeStale` (`docs/specs/language-server.md` §8). The plugin asks for the
 * notification with the initialization option `syncMayBeStale`.
 */
object XdlStaleSync {

    private val LOG = Logger.getInstance(XdlStaleSync::class.java)

    /**
     * The file or directory that the params of the notification name: the directory [root], else the document [uri],
     * else null. A param that is not a path of this system counts as absent.
     */
    fun changedOf(root: String?, uri: String?): Path? =
        root?.let { runCatching { Path.of(it) }.getOrNull() } ?: uri?.let { runCatching { Path.of(URI(it)) }.getOrNull() }

    /**
     * The build of [roots] that a stale sync of [changed], a file or a directory of a build, is about: the build with
     * the longest root that holds it. It is null when [changed] is null or no build holds it.
     */
    fun buildOf(roots: List<Path>, changed: Path?): Path? =
        changed?.let { file -> roots.filter { file.startsWith(it) }.maxByOrNull { it.nameCount } }

    /**
     * Whether the IDE acts on the notification for the linked build that its params [root] and [uri] name. Offers to
     * load the changes of that build ([LinkedGradleBuilds.suggestReload]). With the automatic sync on
     * ([XdlAutoSync.enabled]), it makes no offer, and gives the build to [XdlAutoSync.changedOnDisk] when the change
     * is on disk ([onDisk]). For a change that is not on disk, it gives the document [uri] to
     * [XdlAutoSync.changedInEditor] instead, and nothing when [uri] names no document. Its result is true in each of
     * these cases. [onDisk] is null from a server older than the field. It then makes the offer with the automatic
     * sync on too.
     * It does neither when the params name no linked build. Nor does it when the plugin has no `xdl-gradle-sync` to
     * run for that build ([XdlTools.toolsDirOf]). The caller then shows the warning of the server, which names the
     * command.
     *
     * Deliberate: with no path in the params, as for the plugins whose `plugins` list changed, it does not act for
     * each linked build. The server names the build that it reports, and the plugin picks none.
     */
    @JvmStatic
    fun act(project: Project, root: String?, uri: String?, onDisk: Boolean?): Boolean {
        val changed = changedOf(root, uri)?.let(::real)
        val roots = LinkedGradleBuilds.all(project).map { it.root() }.distinct()
        val build = roots.associateBy(::real).let { byReal -> buildOf(byReal.keys.toList(), changed)?.let(byReal::get) }
            ?: return false
        if (XdlTools.of(project).toolsDirOf(build)?.program(XdlGradleSync.PROGRAM) == null) return false
        if (onDisk != null && XdlAutoSync.enabled()) {
            val auto = XdlAutoSync.of(project)
            if (onDisk) auto.changedOnDisk(build) else changedOf(null, uri)?.let(auto::changedInEditor)
            return true
        }
        val offered = LinkedGradleBuilds.EP.extensionList.any { it.suggestReload(project, build) }
        LOG.debug("The server says that the sync of $build may be stale; the IDE offers to load its changes: $offered.")
        return offered
    }

    /**
     * The real path of [path], or [path] when the system gives none. The server and the IDE can name one directory
     * through different symbolic links.
     */
    private fun real(path: Path): Path = runCatching { path.toRealPath() }.getOrDefault(path)
}
