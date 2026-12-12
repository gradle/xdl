package xdl.lsp.internal

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.nio.file.Files

/**
 * The normalization of a path by [Uris.normalize], which resolves a symbolic link to a directory whether or not the
 * file under it exists, and the bound on the cache of [Uris.normalizedPath]. A test makes the link itself, to show on
 * any platform what macOS shows with `/var` and `/tmp`, links to `/private/var` and `/private/tmp`.
 */
class UrisSpec : FunSpec({

    test("a non-existent path under a symlinked dir normalizes the same as under the real dir") {
        val base = tempdir()
        val real = Files.createDirectory(base.toPath().resolve("real"))
        val link = base.toPath().resolve("link")
        try {
            Files.createSymbolicLink(link, real)
        } catch (_: Exception) {
            return@test // a file system with no symbolic links
        }

        // The directory exists, and the file under it does not.
        val viaLink = Uris.normalize(link.resolve("settings.gradle.xdl"))
        val viaReal = Uris.normalize(real.resolve("settings.gradle.xdl"))

        viaLink shouldBe viaReal
        viaLink.startsWith(Uris.normalize(link)) shouldBe true
    }

    test("an existing symlinked file and its real path normalize equal (dedup)") {
        val base = tempdir()
        val real = Files.createDirectory(base.toPath().resolve("r"))
        val target = Files.writeString(real.resolve("s.xdls"), "x")
        val link = base.toPath().resolve("l")
        try {
            Files.createSymbolicLink(link, real)
        } catch (_: Exception) {
            return@test
        }
        Uris.normalize(link.resolve("s.xdls")) shouldBe Uris.normalize(target)
    }

    test("a path is spelled as VS Code's URI.file(path).toString() spells it") {
        Uris.fileUri("C:\\Users\\a b\\x.xdl", windows = true) shouldBe "file:///c%3A/Users/a%20b/x.xdl"
        Uris.fileUri("c:\\work\\repo\\settings.gradle.xdl", windows = true) shouldBe
            "file:///c%3A/work/repo/settings.gradle.xdl"
        Uris.fileUri("\\\\Server\\Share\\x.xdl", windows = true) shouldBe "file://server/Share/x.xdl"
        Uris.fileUri("/tmp/a(1)@b,c;d=e!$&'*+/\u00fc.xdl", windows = false) shouldBe
            "file:///tmp/a%281%29%40b%2Cc%3Bd%3De%21%24%26%27%2A%2B/%C3%BC.xdl"
        Uris.fileUri("/tmp/100%/x#y?z[1]~_-.xdl", windows = false) shouldBe "file:///tmp/100%25/x%23y%3Fz%5B1%5D~_-.xdl"
        Uris.fileUri("/a\\b", windows = false) shouldBe "file:///a%5Cb"
    }

    test("the URI of a path names the path again") {
        val path = Files.createDirectories(tempdir().toPath().resolve("a b(1)@c")).resolve("x.xdl")

        Uris.toPath(Uris.toUri(path)) shouldBe path
    }

    test("E10: normalizedCache never grows past its 10K cap") {
        for (i in 0 until 10_001) {
            Uris.normalizedPath("file:///does/not/exist/$i.xdls")
        }
        (Uris.cacheSize() <= 10_000) shouldBe true
    }
})
