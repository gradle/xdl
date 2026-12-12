package xdl.lsp.internal

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import xdl.lsp.support.canDenyReading
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/** The walk of a directory tree by [Glob.findFiles]. */
class GlobSpec : FunSpec({

    fun file(root: File, rel: String): File = File(root, rel).apply { parentFile.mkdirs(); writeText("") }

    fun visited(root: File): List<String> {
        val visited = mutableListOf<Path>()
        Glob.findFiles(root.toPath()) { file, _ -> visited.add(file) }
        return visited.map { root.toPath().relativize(it).invariantSeparatorsPathString }.sorted()
    }

    test("a walk never enters an excluded directory below its root") {
        val root = tempdir()
        file(root, "a.xdls")
        file(root, "sub/b.xdls")
        file(root, "build/c.xdls")
        file(root, "sub/node_modules/d.xdls")

        visited(root) shouldBe listOf("a.xdls", "sub/b.xdls")
    }

    test("a walk enters its root whatever its name") {
        val root = File(tempdir(), "build")
        file(root, "a.xdls")

        visited(root) shouldBe listOf("a.xdls")
    }

    test("a walk enters its root when it is a symlink, names what it finds under the root, and follows no link below it") {
        val tmp = tempdir()
        val real = File(tmp, "real").apply { mkdirs() }
        file(real, "a.xdls")
        file(real, "sub/b.xdls")
        val elsewhere = File(tmp, "elsewhere").apply { mkdirs() }
        file(elsewhere, "c.xdls")
        Files.createSymbolicLink(File(real, "linked-dir").toPath(), elsewhere.toPath())
        val root = File(tmp, "root")
        Files.createSymbolicLink(root.toPath(), real.toPath())

        val found = mutableListOf<Path>()
        Glob.findFiles(root.toPath()) { file, attrs -> attrs.isRegularFile && found.add(file) }

        found.sorted() shouldBe listOf(root.toPath().resolve("a.xdls"), root.toPath().resolve("sub/b.xdls"))
    }

    test("a walk skips a directory it cannot read and keeps what it found elsewhere").config(enabled = canDenyReading()) {
        val root = tempdir()
        file(root, "a.xdls")
        file(root, "z.xdls")
        val locked = File(root, "m").apply { mkdirs() }
        try {
            locked.setReadable(false, false)

            visited(root) shouldBe listOf("a.xdls", "z.xdls")
        } finally {
            locked.setReadable(true, false)
        }
    }
})
