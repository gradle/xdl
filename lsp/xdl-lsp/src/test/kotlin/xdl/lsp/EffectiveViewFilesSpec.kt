package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.attribute.FileTime

/**
 * The writing of the effective view's two files by [EffectiveViewFiles] (`docs/specs/effective-view.md` §2), called
 * with no command.
 */
class EffectiveViewFilesSpec : FunSpec({

    /**
     * A sidecar of [renderedText] whose header names [sourceUri], as the server writes it. [EffectiveViewFiles] reads
     * the header's source URI to find the source that owns a file name.
     */
    fun sidecarFor(sourceUri: String, renderedText: String, contextId: String = "ctx"): String =
        EffectiveViewSidecarCodec.write(
            EffectiveViewSidecarHeader(sourceUri, sourceGeneration = 1, EffectiveViewSidecarCodec.sha256(renderedText), contextId),
            emptyList(),
        )

    test("materialize writes the text + sidecar pair at <root>/.gradle/xdl/lsp/effective/<stem>.effective.{xdl,json}") {
        val ws = tempdir().realpathed()
        val sourceUri = "file:///ws/app.gradle.xdl"
        val renderedText = "app { name \"x\" }\n"
        val paths = EffectiveViewFiles.materialize(ws.toPath(), sourceUri, renderedText, sidecarFor(sourceUri, renderedText))

        paths.shouldNotBeNull()
        paths.textFile shouldBe ws.toPath().resolve(".gradle/xdl/lsp/effective/app.effective.xdl")
        paths.sidecarFile shouldBe ws.toPath().resolve(".gradle/xdl/lsp/effective/app.effective.json")
        Files.readString(paths.textFile) shouldBe renderedText
        Files.readString(paths.sidecarFile) shouldBe sidecarFor(sourceUri, renderedText)
    }

    test("a bare (non-.gradle.xdl) source strips just the .xdl suffix") {
        val ws = tempdir().realpathed()
        val sourceUri = "file:///ws/plugin.xdl"
        val paths = EffectiveViewFiles.materialize(ws.toPath(), sourceUri, "plugin {}\n", sidecarFor(sourceUri, "plugin {}\n"))

        paths.shouldNotBeNull()
        paths.textFile shouldBe ws.toPath().resolve(".gradle/xdl/lsp/effective/plugin.effective.xdl")
    }

    test("re-materializing byte-identical text/sidecar does not touch either file (idempotent — no watcher churn)") {
        val ws = tempdir().realpathed()
        val sourceUri = "file:///ws/app.gradle.xdl"
        val renderedText = "app { name \"x\" }\n"
        val sidecar = sidecarFor(sourceUri, renderedText)
        EffectiveViewFiles.materialize(ws.toPath(), sourceUri, renderedText, sidecar)
        val textFile = ws.toPath().resolve(".gradle/xdl/lsp/effective/app.effective.xdl")
        val jsonFile = ws.toPath().resolve(".gradle/xdl/lsp/effective/app.effective.json")
        val textMtime = Files.getLastModifiedTime(textFile)

        // Both modification times move back a minute, so that a coarse clock of the file system does not hide a
        // rewrite.
        val backdated = FileTime.fromMillis(textMtime.toMillis() - 60_000)
        Files.setLastModifiedTime(textFile, backdated)
        Files.setLastModifiedTime(jsonFile, backdated)

        EffectiveViewFiles.materialize(ws.toPath(), sourceUri, renderedText, sidecar)

        Files.getLastModifiedTime(textFile) shouldBe backdated
        Files.getLastModifiedTime(jsonFile) shouldBe backdated
    }

    test("materializing a DIFFERENT rendering does rewrite the text file") {
        val ws = tempdir().realpathed()
        val sourceUri = "file:///ws/app.gradle.xdl"
        EffectiveViewFiles.materialize(
            ws.toPath(), sourceUri, "app { name \"x\" }\n", sidecarFor(sourceUri, "app { name \"x\" }\n"),
        )
        EffectiveViewFiles.materialize(
            ws.toPath(), sourceUri, "app { name \"y\" }\n", sidecarFor(sourceUri, "app { name \"y\" }\n"),
        )

        val textFile = ws.toPath().resolve(".gradle/xdl/lsp/effective/app.effective.xdl")
        Files.readString(textFile) shouldBe "app { name \"y\" }\n"
    }

    test("two different sources sharing a basename disambiguate with a -<sha256[:8]> suffix") {
        val ws = tempdir().realpathed()
        val uriA = "file:///ws/a/app.gradle.xdl"
        val uriB = "file:///ws/b/app.gradle.xdl"

        val pathsA = EffectiveViewFiles.materialize(
            ws.toPath(), uriA, "app { name \"a\" }\n", sidecarFor(uriA, "app { name \"a\" }\n"),
        )
        pathsA.shouldNotBeNull()
        pathsA.textFile shouldBe ws.toPath().resolve(".gradle/xdl/lsp/effective/app.effective.xdl")

        val pathsB = EffectiveViewFiles.materialize(
            ws.toPath(), uriB, "app { name \"b\" }\n", sidecarFor(uriB, "app { name \"b\" }\n"),
        )
        pathsB.shouldNotBeNull()

        val suffix = EffectiveViewSidecarCodec.sha256(uriB).take(8)
        pathsB.textFile shouldBe ws.toPath().resolve(".gradle/xdl/lsp/effective/app-$suffix.effective.xdl")
        pathsB.sidecarFile shouldBe ws.toPath().resolve(".gradle/xdl/lsp/effective/app-$suffix.effective.json")

        // B's write leaves A's pair at the plain name.
        Files.readString(pathsA.textFile) shouldBe "app { name \"a\" }\n"
        // A owns the plain name, and writes there again.
        val pathsAAgain = EffectiveViewFiles.materialize(
            ws.toPath(), uriA, "app { name \"a2\" }\n", sidecarFor(uriA, "app { name \"a2\" }\n"),
        )
        pathsAAgain.shouldNotBeNull()
        pathsAAgain.textFile shouldBe pathsA.textFile
    }

    test("isEffectiveViewPath recognizes exactly the effective-view directory shape") {
        val root = java.nio.file.Path.of("/ws")
        EffectiveViewFiles.isEffectiveViewPath(root.resolve(".gradle/xdl/lsp/effective/app.effective.xdl")) shouldBe true
        EffectiveViewFiles.isEffectiveViewPath(root.resolve(".gradle/xdl/lsp/plugin-defaults/com.example.xdl")) shouldBe false
        EffectiveViewFiles.isEffectiveViewPath(root.resolve("app.gradle.xdl")) shouldBe false
    }
})
