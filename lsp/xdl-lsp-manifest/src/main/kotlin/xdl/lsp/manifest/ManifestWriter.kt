package xdl.lsp.manifest

import xdl.annotations.StableContract
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The writer of a build's manifests (`docs/specs/multiverse-manifest.md` §2). It is separate from [UniverseFiles], so
 * that it can write a manifest outside the build, at each sync. A configuration cache hit skips the work in the
 * build, and with it the write of the universe files, but not a write outside it.
 */
@StableContract
class ManifestWriter(buildDir: File) {
    private val lspDir = ManifestLayout.lspDir(buildDir)

    /**
     * The path of a new manifest that lists [addresses], one per line, at the next version under
     * [ManifestLayout.lspDir]. With the atomic move, a reader never reads a partly written manifest.
     *
     * @throws java.io.IOException when it cannot write the manifest.
     */
    fun write(addresses: List<String>): Path {
        lspDir.mkdirs()
        val manifest = File(lspDir, ManifestLayout.fileNameFor(ManifestLayout.nextVersion(lspDir)))
        val tmp = File.createTempFile("manifest-", ".tmp", lspDir)
        tmp.writeText(addresses.joinToString("\n", postfix = "\n"))
        try {
            Files.move(tmp.toPath(), manifest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), manifest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        return manifest.toPath()
    }
}
