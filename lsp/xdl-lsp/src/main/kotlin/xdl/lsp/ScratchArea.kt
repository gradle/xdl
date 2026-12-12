package xdl.lsp

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * The scratch area of the language server, `<build root>/.gradle/xdl/lsp/<subdir>`. Each scratch writer of this module
 * has a directory in it: [PluginDefaultsScratch] `plugin-defaults/`, [EffectiveViewFiles] `effective/`, and
 * `Coordinator.deliverExplainText` `explain/`. The area is not part of the manifest's format
 * (`docs/specs/multiverse-manifest.md` §1). It holds what the writers share:
 *
 * - the layout of a directory ([dirFor]);
 * - a write that leaves a file that holds the text already untouched ([writeIfChanged]);
 * - the recognition of a path by its last segments ([matchesSubdir]), after a substring test of the URI ([MARKER]);
 * - a write that ignores its failure ([bestEffort]).
 *
 * Each writer keeps its own naming, pruning ([PluginDefaultsScratch.pruneStale]) and handling of a collision
 * ([EffectiveViewFiles]).
 */
internal object ScratchArea {
    /** The first of [BASE_SEGMENTS], at which the walk of [refusesSymlink] stops. */
    private const val ROOT_SEGMENT = ".gradle"

    // TODO: Take the directory of the scratch area from `ManifestLayout.lspDir` of `:xdl-lsp-manifest`. Today these
    // segments and `MARKER` spell it again, so a rename of the directory in the format misses them
    // (`docs/specs/multiverse-manifest.md` §1).
    private val BASE_SEGMENTS = listOf(ROOT_SEGMENT, "xdl", "lsp")

    /**
     * A substring of the URI of each file of the scratch area. `Coordinator.docClassOf` tests it on the
     * text of a URI before it builds a `Path` for [EffectiveViewFiles.isEffectiveViewPath] or
     * [PluginDefaultsScratch.isMaterializedPath]. That function then classifies an ordinary document with no `Path`
     * built.
     */
    const val MARKER = ".gradle/xdl/lsp/"

    /** The directory [subdir] of the scratch area of the build root [root]. */
    fun dirFor(root: Path, subdir: String): Path =
        BASE_SEGMENTS.fold(root) { dir, segment -> dir.resolve(segment) }.resolve(subdir)

    /** Whether the parent of [path] ends in `.gradle/xdl/lsp/<subdir>`, with [subdir] as `<subdir>`. */
    fun matchesSubdir(path: Path, subdir: String): Boolean {
        val parent = path.parent ?: return false
        val names = parent.map { it.toString() }
        val full = BASE_SEGMENTS + subdir
        return names.size >= full.size && names.takeLast(full.size) == full
    }

    /**
     * Writes [text] to [file], unless [file] holds it already. A write of the same text would change the time of the
     * file's last change. A file watcher of the workspace would then report an event at each keystroke in another file.
     *
     * The write follows no symbolic link. A repository that is not trusted can hold a planted link `<scratch>/x.xdl` to
     * `~/.bashrc`, or a link among the components of the scratch area. Either would lead the write out of the build
     * tree. The function writes nothing to such a target ([refusesSymlink]). It opens the file with `NOFOLLOW_LINKS`,
     * so that a link created after the check fails the write.
     */
    fun writeIfChanged(file: Path, text: String) {
        if (refusesSymlink(file)) return
        val existing =
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) runCatching { Files.readString(file) }.getOrNull()
            else null
        if (existing != text) {
            Files.writeString(
                file, text,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
                LinkOption.NOFOLLOW_LINKS,
            )
        }
    }

    /**
     * Whether [dir] exists after the call. Creates it and its parents, unless a component of the scratch area in it is
     * a symbolic link, as [writeIfChanged] refuses one for a file.
     */
    fun createDirectoriesSafely(dir: Path): Boolean {
        if (refusesSymlink(dir)) return false
        Files.createDirectories(dir)
        return true
    }

    /**
     * Whether [path], or a parent of it up to the `.gradle` directory of the scratch area, is a symbolic link. A link
     * among the components of the scratch area leads out of it. A link at the build root or above it, such as `/tmp` to
     * `/private/tmp`, does not, and the walk stops at `.gradle`.
     */
    private fun refusesSymlink(path: Path): Boolean {
        var p: Path? = path
        while (p != null) {
            if (Files.isSymbolicLink(p)) return true
            if (p.fileName?.toString() == ROOT_SEGMENT) break
            p = p.parent
        }
        return false
    }

    /**
     * The result of [block], or null when it throws, as when no build root resolves or a write fails. A scratch write
     * only adds to a feature, such as navigation, a rendered copy or an explanation, so the feature goes on without it.
     */
    inline fun <T> bestEffort(block: () -> T): T? = runCatching(block).getOrNull()
}
