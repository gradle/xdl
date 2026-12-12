package xdl.lsp.manifest

import xdl.annotations.StableContract
import java.io.File

/**
 * The names of the directories and files of the format under a build's `.gradle/xdl/`
 * (`docs/specs/multiverse-manifest.md` §1 and §2). The writers and the reader of the format take them from here, and
 * so do other modules. A maintainer who renames a directory or a file changes the format, also for a module that
 * spells the name again.
 *
 * The version `<N>` of a manifest counts syncs, and is not [FORMAT_VERSION] (`docs/specs/multiverse-manifest.md` §2).
 */
@StableContract
object ManifestLayout {
    private const val MANIFEST_PREFIX = "multiverse-v"
    private const val MANIFEST_SUFFIX = ".manifest"

    private val MANIFEST = Regex(Regex.escape(MANIFEST_PREFIX) + """(\d+)""" + Regex.escape(MANIFEST_SUFFIX))

    fun xdlDir(buildDir: File): File = File(buildDir, ".gradle/xdl")

    /** The directory of the manifests. */
    fun lspDir(buildDir: File): File = File(xdlDir(buildDir), "lsp")

    fun universesDir(buildDir: File): File = File(xdlDir(buildDir), "universes")

    internal fun universeFile(universesDir: File, address: String): File = File(universesDir, "$address.json")

    /**
     * The directory, under [xdlDir], of the bootstrap schemas that the producer writes to disk as [Member]s
     * (`docs/specs/multiverse-manifest.md` §1).
     */
    fun bootstrapDir(xdlDir: File): File = File(xdlDir, "bootstrap")

    /**
     * The directory, under [xdlDir], of the other text-carried [Member]s: the schemas and descriptors of binary
     * jars.
     */
    fun derivedDir(xdlDir: File): File = File(xdlDir, "derived")

    /** Every directory, under [xdlDir], into which the producer writes a text-carried [Member]. */
    fun materializedDirs(xdlDir: File): List<File> = listOf(bootstrapDir(xdlDir), derivedDir(xdlDir))

    fun fileNameFor(version: Int): String = "$MANIFEST_PREFIX$version$MANIFEST_SUFFIX"

    /** The highest manifest version under [dir], or 0 when [dir] holds no manifest or does not exist. */
    fun latestVersion(dir: File): Int = versioned(dir).maxOfOrNull { it.first } ?: 0

    fun latest(dir: File): File? = versioned(dir).maxByOrNull { it.first }?.second

    /**
     * One past the highest manifest version under [dir], or 1 when there is none.
     *
     * TODO: Stop wrapping past `Int.MAX_VALUE`. Today a highest version of `Int.MAX_VALUE` gives
     * `Int.MIN_VALUE`, so every later manifest has a name that no reader matches.
     */
    fun nextVersion(dir: File): Int = latestVersion(dir) + 1

    /** Every manifest under [dir], the highest version first. */
    fun all(dir: File): List<File> = versioned(dir).sortedByDescending { it.first }.map { it.second }

    /**
     * Every manifest under [dir] with its version. The callers compare the versions as numbers, so that `v10` is
     * above `v9`; the names sort the other way.
     */
    private fun versioned(dir: File): List<Pair<Int, File>> =
        dir.listFiles().orEmpty().mapNotNull { f -> versionOf(f)?.let { it to f } }

    /**
     * The version `<N>` of a manifest file [f], or null when its name is not a manifest's.
     *
     * TODO: Skip a name whose `<N>` is outside `Int`'s range, is not a positive integer
     * (`docs/specs/multiverse-manifest.md` §2) or has a leading zero. Today `toInt` throws `NumberFormatException` for
     * `multiverse-v99999999999`, and so do [latestVersion], [latest], [nextVersion], [all], [MultiverseRead.load] and
     * [ManifestWriter.write]. A consumer that polls the directory fails at each poll. This function reads `v0` as 0
     * and `v007` as 7.
     */
    private fun versionOf(f: File): Int? = MANIFEST.matchEntire(f.name)?.groupValues?.get(1)?.toInt()
}
