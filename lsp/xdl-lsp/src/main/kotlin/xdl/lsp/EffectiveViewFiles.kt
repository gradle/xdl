package xdl.lsp

import java.nio.file.Files
import java.nio.file.Path

/**
 * The files of an effective view: the rendered text, `<stem>.effective.xdl`, and its sidecar, `<stem>.effective.json`,
 * under `<build root>/.gradle/xdl/lsp/effective/`. Their location, their names and their write order are
 * `docs/specs/effective-view.md` §2. The language server recognizes a view by its path ([isEffectiveViewPath]), and
 * `Coordinator.docClassOf` gives such a file the class whose surfaces §5 states. A write leaves a file with the same
 * text untouched ([ScratchArea.writeIfChanged]).
 *
 * The configurations of two directories can have the same basename, and their views then have the same name in this
 * directory. [namesFor] gives them two names by the `sourceUri` of the sidecar on disk.
 *
 * Deliberate: nothing deletes an old view, as [PluginDefaultsScratch.pruneStale] deletes the file of a plugin that left
 * the manifest. That function is given the plugins that the manifest declares, and no input gives the set of views
 * still wanted. A view is written only on command (§2). A closed or deleted configuration does not make its last view
 * unwanted, since its user may keep the view as a snapshot. The spec states no rule that deletes a view.
 */
internal object EffectiveViewFiles {
    private const val SUBDIR = "effective"

    /** The suffix of the rendered text file of a pair, after the source's stem. */
    private const val TEXT_SUFFIX = ".effective.xdl"

    /** The suffix of the sidecar file of a pair, after the source's stem. */
    private const val SIDECAR_SUFFIX = ".effective.json"

    /** The number of hex digits of the SHA-256 of the source URI in a name that [namesFor] makes unique. */
    private const val OWNER_HASH_LENGTH = 8

    /** The text file and the sidecar of the view of one configuration. */
    data class Paths(val textFile: Path, val sidecarFile: Path)

    /** Whether [path] is a file of a view, directly in a `<root>/.gradle/xdl/lsp/effective/` directory. */
    fun isEffectiveViewPath(path: Path): Boolean = ScratchArea.matchesSubdir(path, SUBDIR)

    /**
     * The path of the sidecar of the view whose text file is [textPath], a hashed name included. The two files of a
     * pair differ only in their extension. The surfaces of an open view find its sidecar with it, since nothing
     * keeps the [Paths] of a view after it is written.
     *
     * @throws IllegalStateException when [textPath] does not end in `.xdl`.
     */
    fun sidecarPathFor(textPath: Path): Path {
        val name = textPath.fileName.toString()
        check(name.endsWith(".xdl")) { "not an effective-view text path: $textPath" }
        return textPath.resolveSibling(name.removeSuffix(".xdl") + ".json")
    }

    /**
     * The paths of the view of [sourceUri] under [root], or null after a failure ([ScratchArea.bestEffort]). Writes
     * [sidecarText] and then [renderedText] there, in the order of `docs/specs/effective-view.md` §2. Only the tests
     * of this module call it, since the server writes the two files at different times ([resolve]).
     */
    fun materialize(root: Path, sourceUri: String, renderedText: String, sidecarText: String): Paths? {
        val paths = resolve(root, sourceUri) ?: return null
        return ScratchArea.bestEffort {
            writeIfChanged(paths.sidecarFile, sidecarText)
            writeIfChanged(paths.textFile, renderedText)
            paths
        }
    }

    /**
     * The paths of the view of [sourceUri] under [root], or null after a failure ([ScratchArea.bestEffort]), such as
     * a directory that [ScratchArea.createDirectoriesSafely] refuses. Creates the directory of the view and writes no
     * file. `Coordinator.deliverEffectiveView` takes the paths before either write, since it writes the sidecar and
     * can hand the text file to the client (`docs/specs/effective-view.md` §2.1).
     */
    fun resolve(root: Path, sourceUri: String): Paths? = ScratchArea.bestEffort {
        val dir = effectiveDir(root)
        if (!ScratchArea.createDirectoriesSafely(dir)) return@bestEffort null
        namesFor(dir, sourceStem(sourceUri), sourceUri)
    }

    private fun effectiveDir(root: Path): Path = ScratchArea.dirFor(root, SUBDIR)

    private fun sourceStem(sourceUri: String): String {
        val basename = sourceUri.substringAfterLast('/')
        return when {
            basename.endsWith(FileSelector.ConfigScripts.SUFFIX) -> basename.removeSuffix(FileSelector.ConfigScripts.SUFFIX)
            basename.endsWith(".xdl") -> basename.removeSuffix(".xdl")
            else -> basename
        }
    }

    /**
     * The pair named after [stem], or after [stem] and a hash of [sourceUri] when the sidecar of the first names
     * another source ([ownerOf]). The hashed name is that of `docs/specs/effective-view.md` §2.
     *
     * Deliberate: it reads the `sourceUri` of a sidecar on disk, and does not take every file there for another
     * source's. An earlier view of this source and a view of another source both leave the file there.
     */
    private fun namesFor(dir: Path, stem: String, sourceUri: String): Paths {
        val plain = pairNamed(dir, stem)
        val ownedByThis = !Files.isRegularFile(plain.sidecarFile) || ownerOf(plain.sidecarFile) == sourceUri
        return if (ownedByThis) {
            plain
        } else {
            val suffix = EffectiveViewSidecarCodec.sha256(sourceUri).take(OWNER_HASH_LENGTH)
            pairNamed(dir, "$stem-$suffix")
        }
    }

    private fun pairNamed(dir: Path, name: String): Paths =
        Paths(dir.resolve(name + TEXT_SUFFIX), dir.resolve(name + SIDECAR_SUFFIX))

    /**
     * The `sourceUri` of the sidecar [sidecarFile], or null when it cannot be read. [namesFor] reads null as another
     * source, so that it never writes over a view it cannot read.
     */
    private fun ownerOf(sidecarFile: Path): String? =
        ScratchArea.bestEffort { EffectiveViewSidecarCodec.peekSourceUri(Files.readString(sidecarFile)) }

    /** Writes one file of a pair by [ScratchArea.writeIfChanged], for a caller that writes the two files apart. */
    fun writeIfChanged(file: Path, text: String) = ScratchArea.writeIfChanged(file, text)
}
