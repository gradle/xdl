package xdl.lsp

import xdl.lsp.internal.Uris
import xdl.lsp.manifest.PathContainment
import java.nio.file.Files
import java.nio.file.Path

/**
 * The files that hold the defaults text of a binary plugin, under `<build root>/.gradle/xdl/lsp/plugin-defaults/`. When
 * a plugin has no live source in the workspace, `Coordinator.pluginContributions` parses its [PluginDefault.defaults]
 * under the document name of such a file. Every range of its contributions then resolves to a file, as the ranges of a
 * host in the workspace do. The fallback name, `"<pluginId> (plugin defaults)"`, is not a URI.
 * `Coordinator.LocationResolver` gives no location for it, and the features that lead to a contributor leave the plugin
 * out.
 *
 * A [FileSelector.ConfigScripts] claims only `*.gradle.xdl` files, and a [FileSelector.SchemaSources] only the files
 * directly under its directory. A file here is then routed to no context and is a member of none. The exception is a
 * file whose plugin id ends in `.gradle`, which a `ConfigScripts` selector whose root holds it claims. No file here is
 * evaluated with the closed configurations, since the walk of `ContextSet.claimedConfigsOnDisk` enters no `.gradle`
 * directory. `Coordinator.refreshPluginConsumers` ignores an event of the file watcher under [isMaterializedPath]. A
 * write here is then not read as an edit of a plugin's source, which would evict and dispatch again in a loop.
 *
 * The directory is not part of the manifest's format (`docs/specs/multiverse-manifest.md` §1), and the `gc` command of
 * `xdl-gradle-sync` does not prune it. [pruneStale] does.
 */
internal object PluginDefaultsScratch {
    private const val SUBDIR = "plugin-defaults"

    /**
     * The URI of the file of [pluginId] under [root], or null on a failure. Writes [text] to it, the re-hosted text
     * that `Coordinator.pluginContributions` parses, unless the file holds it already ([ScratchArea.writeIfChanged]).
     * On a failure, the caller parses the text under the fallback document name, so the evaluation goes on and only
     * navigation is lost.
     */
    fun materialize(root: Path, pluginId: String, text: String): String? = ScratchArea.bestEffort {
        // The reader of the manifest checks the plugin id against a grammar. The file is confined under `root` too.
        // That also refuses a symbolic link here that leads out of the tree, since `resolveWithinBuild` checks the real
        // path.
        val file = PathContainment.resolveWithinBuild(root, scratchDir(root).resolve("$pluginId.xdl"))
            ?: return@bestEffort null
        if (!ScratchArea.createDirectoriesSafely(file.parent)) return@bestEffort null
        ScratchArea.writeIfChanged(file, text)
        Uris.toUri(file)
    }

    /**
     * Deletes each file under [root] whose plugin id is not in [liveIds], and ignores a failure. A file left behind
     * does no harm, since no contribution names it. `Coordinator.pluginContributions` calls it when the live plugin ids
     * of [root] differ from those of its last call ([CoordinatorCaches.lastPrunedLiveIds]). It does not call it when no
     * plugin is left, so the files of the last plugins stay.
     */
    fun pruneStale(root: Path, liveIds: Set<String>) {
        val dir = scratchDir(root)
        if (!Files.isDirectory(dir)) return
        ScratchArea.bestEffort {
            Files.list(dir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".xdl") }
                    .forEach { file ->
                        val id = file.fileName.toString().removeSuffix(".xdl")
                        if (id !in liveIds) ScratchArea.bestEffort { Files.delete(file) }
                    }
            }
        }
    }

    /** Whether [path] is directly under a `.gradle/xdl/lsp/plugin-defaults/` directory. */
    fun isMaterializedPath(path: Path): Boolean = ScratchArea.matchesSubdir(path, SUBDIR)

    private fun scratchDir(root: Path): Path = ScratchArea.dirFor(root, SUBDIR)
}
