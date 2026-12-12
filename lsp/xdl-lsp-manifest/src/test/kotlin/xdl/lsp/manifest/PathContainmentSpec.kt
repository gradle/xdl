package xdl.lsp.manifest

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.nio.file.Files
import java.nio.file.Path

/** The confinement of [PathContainment.resolveWithinBuild]. */
class PathContainmentSpec : FunSpec({

    /** The real path of the temporary directory, so that the only symlink of a case is the symlink it adds. */
    fun realTemp(): Path = tempdir().toPath().toRealPath()

    test("a build tree reached through a symlinked ancestor accepts an in-tree member (buildDir real, member via alias)") {
        val real = realTemp()
        val build = real.resolve("proj").also { Files.createDirectories(it.resolve("sub")) }
        Files.createFile(build.resolve("sub/x.xdls"))
        val alias = real.resolve("alias")
        // The link stands for macOS's `/var`, a link to `/private/var`.
        Files.createSymbolicLink(alias, real)
        val member = alias.resolve("proj/sub/x.xdls")
        PathContainment.resolveWithinBuild(build, member) shouldNotBe null
    }

    test("a build tree spelled through a symlinked ancestor accepts a real-path member (buildDir via alias, member real)") {
        val real = realTemp()
        val build = real.resolve("proj").also { Files.createDirectories(it.resolve("sub")) }
        val member = build.resolve("sub/x.xdls").also { Files.createFile(it) }
        val alias = real.resolve("alias")
        Files.createSymbolicLink(alias, real)
        PathContainment.resolveWithinBuild(alias.resolve("proj"), member) shouldNotBe null
    }

    test("a plain in-tree relative member is accepted") {
        val build = realTemp().resolve("proj").also { Files.createDirectories(it.resolve("sub")) }
        Files.createFile(build.resolve("sub/x.xdls"))
        PathContainment.resolveWithinBuild(build, Path.of("sub/x.xdls")) shouldNotBe null
    }

    test("an absolute path outside the build tree is rejected") {
        val real = realTemp()
        val build = real.resolve("proj").also { Files.createDirectories(it) }
        val outside = real.resolve("outside").also { Files.createDirectories(it) }
        val secret = outside.resolve("secret").also { Files.createFile(it) }
        PathContainment.resolveWithinBuild(build, secret) shouldBe null
    }

    test("a ..-escape out of the build tree is rejected") {
        val real = realTemp()
        val build = real.resolve("proj").also { Files.createDirectories(it) }
        real.resolve("outside").also { Files.createDirectories(it) }.let { Files.createFile(it.resolve("secret")) }
        PathContainment.resolveWithinBuild(build, Path.of("../outside/secret")) shouldBe null
    }

    test("a symlink whose target leaves the build tree is rejected") {
        val real = realTemp()
        val build = real.resolve("proj").also { Files.createDirectories(it) }
        val secret = real.resolve("outside").also { Files.createDirectories(it) }.resolve("secret")
        Files.createFile(secret)
        val evil = build.resolve("evil.xdls")
        Files.createSymbolicLink(evil, secret)
        PathContainment.resolveWithinBuild(build, evil) shouldBe null
    }
})
