package xdl.playground.app

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.io.File
import java.time.LocalDateTime
import java.util.zip.ZipFile

/**
 * The published zip of the playground app bundle, against the files of the production executable of this module. What
 * the zip holds is at the task `bundleArchive` in `js/playground-app-bundle/build.gradle.kts`.
 */
class BundleArchiveSpec : FunSpec({
    val archive =
        File(System.getProperty("bundleArchive") ?: error("bundleArchive system property not set by the build"))
    val bundleDir = File(System.getProperty("bundleDir") ?: error("bundleDir system property not set by the build"))
    val bundle = "xdl-playground-app.js"
    val sourceMap = "$bundle.map"

    val entries = ZipFile(archive).use { zip -> zip.entries().asSequence().toList() }

    fun entryBytes(name: String): ByteArray? =
        ZipFile(archive).use { zip -> zip.getEntry(name)?.let { zip.getInputStream(it).readBytes() } }

    test("the archive holds the bundle and its source map at its root, and nothing else") {
        entries.map { it.name }.sorted() shouldBe listOf(bundle, sourceMap)
    }

    test("each entry has the bytes of the file of the production executable") {
        listOf(bundle, sourceMap).forEach { name ->
            withClue(name) {
                entryBytes(name) shouldBe bundleDir.resolve(name).readBytes()
            }
        }
    }

    test("the bundle names its source map by the name of the entry beside it") {
        val lastLine = entryBytes(bundle)?.decodeToString()?.trimEnd()?.lineSequence()?.last()
        lastLine shouldBe "//# sourceMappingURL=$sourceMap"
    }

    test("every entry has the one fixed time of a reproducible archive") {
        entries.map { it.timeLocal }.distinct() shouldBe listOf(LocalDateTime.of(1980, 2, 1, 0, 0))
    }
})
