package xdl.lsp.manifest

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * The confinement of a path from a universe file to the build tree. The build tree is the directory of the build
 * whose `.gradle/xdl/` holds the file, with everything under it. It is a tree of directories, not Gradle's build tree
 * of a root build and its included builds. A repository can contain a `.gradle/xdl/` that no sync wrote, so every
 * path of a universe file is untrusted. Without the check, a consumer would read a member path such as
 * `/home/victim/.ssh/id_rsa`, a `..` escape or an attacker's symlink when the workspace opens. Its text could then
 * appear in the output of the consumer.
 *
 * The producer writes every member path under the root build's `.gradle/xdl/`. It writes a selector root or a config
 * path outside the root build's directory when the build puts a directory outside it, such as:
 *
 * - an included build;
 * - a project directory or a build directory;
 * - the `schemasDir` or the `outputDir` of the `xdlCodegen` task;
 * - a relocated `main` resources directory.
 *
 * [resolveWithinBuild] refuses such a path like any escape, and [MultiverseRead] drops it with a warning.
 *
 * [MultiverseRead] applies the check. It is public for a consumer that reads such a path outside [MultiverseRead].
 */
object PathContainment {

    /**
     * [untrusted] as an absolute, normalized path under [buildDir], or null when it escapes [buildDir]. It refuses
     * three escapes:
     *
     * - an absolute path outside [buildDir];
     * - a path with `..` that is outside [buildDir] after [Path.normalize];
     * - a symlink whose target is outside [buildDir].
     *
     * Containment compares real paths. In [untrusted], it compares the part that exists by its target, and the part
     * that does not exist yet as [untrusted] spells it ([realOfDeepestExisting]). It refuses a path whose existing part
     * `toRealPath` cannot resolve, such as one through a dangling symlink. A [buildDir] that does not exist has no real
     * path. The check is then lexical, since there is nothing under it to read.
     */
    fun resolveWithinBuild(buildDir: Path, untrusted: Path): Path? {
        val base = buildDir.toAbsolutePath().normalize()
        val candidate = (if (untrusted.isAbsolute) untrusted else base.resolve(untrusted)).normalize()
        // Deliberate: both sides are real paths, because they can reach one directory through a symlinked ancestor
        // that they spell differently. On macOS, for example, a temporary directory is under `/var`, a link to
        // `/private/var`. A lexical `startsWith` would then refuse a path inside the tree.
        val realBase = runCatching { base.toRealPath() }.getOrNull()
            ?: return if (candidate.startsWith(base)) candidate else null
        val realCandidate = realOfDeepestExisting(candidate) ?: return null
        return if (realCandidate.startsWith(realBase)) candidate else null
    }

    /**
     * The real path of the deepest existing prefix of [candidate], followed by the rest of [candidate], normalized. It
     * is null when no prefix exists or `toRealPath` cannot resolve a prefix, such as a dangling symlink.
     */
    private fun realOfDeepestExisting(candidate: Path): Path? {
        val tail = ArrayDeque<Path>()
        var probe: Path? = candidate
        while (probe != null && !Files.exists(probe, LinkOption.NOFOLLOW_LINKS)) {
            probe.fileName?.let { tail.addFirst(it) }
            probe = probe.parent
        }
        if (probe == null) return null
        var real = runCatching { probe.toRealPath() }.getOrNull() ?: return null
        for (segment in tail) real = real.resolve(segment)
        return real.normalize()
    }

    fun resolveWithinBuild(buildDir: Path, untrusted: String): Path? {
        val p = runCatching { Path.of(untrusted) }.getOrNull() ?: return null
        return resolveWithinBuild(buildDir, p)
    }
}
