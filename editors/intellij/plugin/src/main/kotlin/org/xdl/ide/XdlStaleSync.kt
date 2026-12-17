package org.xdl.ide

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import java.net.URI
import java.nio.file.Path

/**
 * The offer of the IDE that takes the place of the server's warning of a stale sync: the icon that loads the changes
 * of the build (`docs/specs/intellij-agent-integration.md` §5.3). The Gradle sync that the icon starts ends with the
 * run of `xdl-gradle-sync` ([XdlAfterGradleSync]), which is what the warning asks for. The server reports a stale
 * sync with the notification `xdl/syncMayBeStale` (`docs/specs/language-server.md` §8). The plugin asks for the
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
     * Whether the IDE now offers to load the changes of the linked build that the params [root] and [uri] of the
     * notification name ([LinkedGradleBuilds.suggestReload]). It makes no offer when the params name no linked build.
     * Nor does it when the plugin has no `xdl-gradle-sync` to run after the Gradle sync of that build
     * ([XdlTools.toolsDirOf]). The caller then shows the warning of the server, which names the command.
     *
     * Deliberate: with no path in the params, as for the plugins whose `plugins` list changed, it does not make the
     * offer for each linked build. The server names the build that it reports, and the plugin picks none.
     */
    @JvmStatic
    fun suggestReload(project: Project, root: String?, uri: String?): Boolean {
        val changed = changedOf(root, uri)?.let(::real)
        val roots = LinkedGradleBuilds.all(project).map { it.root() }.distinct()
        val build = roots.associateBy(::real).let { byReal -> buildOf(byReal.keys.toList(), changed)?.let(byReal::get) }
            ?: return false
        if (XdlTools.of(project).toolsDirOf(build)?.program(XdlGradleSync.PROGRAM) == null) return false
        val offered = LinkedGradleBuilds.EP.extensionList.any { it.suggestReload(project, build) }
        LOG.info("The server says that the sync of $build may be stale; the IDE offers to load its changes: $offered.")
        return offered
    }

    /**
     * The real path of [path], or [path] when the system gives none. The server and the IDE can name one directory
     * through different symbolic links.
     */
    private fun real(path: Path): Path = runCatching { path.toRealPath() }.getOrDefault(path)
}
