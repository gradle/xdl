package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentItem
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import xdl.eval.EffectiveViewRenderer
import xdl.lsp.internal.Uris
import xdl.lsp.support.buildManifest
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf

/**
 * The `xdl.showEffectiveDefinition` command and the effective-view file class (`docs/specs/effective-view.md` §2 and
 * §5). The command writes the rendered `.xdl` and its sidecar `.json`, and the server reads the rendered file as a
 * read-only document that it does not evaluate.
 */
class EffectiveViewCommandSpec : FunSpec({

    val schema = """
        root JavaLibrary {
          javaLib {
            name: String
            version: String?
          }
        }
    """.trimIndent() + "\n"

    fun fixtureWithSchema() = fixtureWithSchema(schema, withDefaultsHost = false)

    test("showEffectiveDefinition materializes the rendered .xdl + sidecar .json pair and shows the .xdl") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val text = fx.showEffectiveDefinition(appUri)

        val expected = EffectiveViewRenderer.render(fx.coordinator.getEffectiveDefinition(appUri)!!)
        text shouldBe expected.text

        val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl").toPath()
        val jsonFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.json").toPath()
        Files.isRegularFile(textFile) shouldBe true
        Files.isRegularFile(jsonFile) shouldBe true
        Files.readString(textFile) shouldBe expected.text

        val doc = EffectiveViewSidecarCodec.read(Files.readString(jsonFile), expected.text)
        doc.shouldNotBeNull()
        doc.header.sourceUri shouldBe Uris.canonicalUri(appUri)
        doc.header.sourceGeneration shouldBe 1 // the document's first version
        doc.header.contextId shouldBe "build:root"
        doc.header.formatVersion shouldBe EffectiveViewSidecarCodec.FORMAT_VERSION

        fx.client.shownDocuments shouldContain Uris.toUri(textFile)
        fx.client.shownDocuments.shouldNotContain(Uris.toUri(jsonFile))
    }

    test("re-running after an edit stamps the NEW document version as sourceGeneration") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n", version = 1)
        fx.awaitIdle()
        fx.showEffectiveDefinition(appUri)

        fx.coordinator.onDidChange(appUri, 2, "javaLib {\n  name \"app2\"\n}\n")
        fx.awaitIdle()
        fx.showEffectiveDefinition(appUri)

        val jsonFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.json").toPath()
        val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl").toPath()
        val doc = EffectiveViewSidecarCodec.read(Files.readString(jsonFile), Files.readString(textFile))
        doc.shouldNotBeNull()
        doc.header.sourceGeneration shouldBe 2
    }

    test("re-running the command over an unchanged tree does not touch either file's mtime") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()
        fx.showEffectiveDefinition(appUri)

        val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl").toPath()
        val jsonFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.json").toPath()
        val backdated = FileTime.fromMillis(Files.getLastModifiedTime(textFile).toMillis() - 60_000)
        Files.setLastModifiedTime(textFile, backdated)
        Files.setLastModifiedTime(jsonFile, backdated)

        fx.showEffectiveDefinition(appUri)

        Files.getLastModifiedTime(textFile) shouldBe backdated
        Files.getLastModifiedTime(jsonFile) shouldBe backdated
    }

    test("two different source files sharing a basename disambiguate with a -<sha256[:8]> suffix") {
        val (fx, ws) = fixtureWithSchema()

        val uri1 = uriOf(File(ws, "sub1/widget.gradle.xdl"))
        val uri2 = uriOf(File(ws, "sub2/widget.gradle.xdl"))
        fx.open(uri1, "javaLib {\n  name \"one\"\n}\n")
        fx.open(uri2, "javaLib {\n  name \"two\"\n}\n")
        fx.awaitIdle()

        fx.showEffectiveDefinition(uri1)
        fx.showEffectiveDefinition(uri2)

        val plainText = File(ws, ".gradle/xdl/lsp/effective/widget.effective.xdl").toPath()
        Files.isRegularFile(plainText) shouldBe true
        Files.readString(plainText) shouldContain "\"one\""

        val suffix = EffectiveViewSidecarCodec.sha256(Uris.canonicalUri(uri2)).take(8)
        val suffixedText = File(ws, ".gradle/xdl/lsp/effective/widget-$suffix.effective.xdl").toPath()
        val suffixedJson = File(ws, ".gradle/xdl/lsp/effective/widget-$suffix.effective.json").toPath()
        Files.isRegularFile(suffixedText) shouldBe true
        Files.isRegularFile(suffixedJson) shouldBe true
        Files.readString(suffixedText) shouldContain "\"two\""
    }

    test("an opened effective view is never claimed, never evaluated, and carries no diagnostics through any path") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()
        fx.showEffectiveDefinition(appUri)

        val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl").toPath()
        val viewUri = Uris.toUri(textFile)
        val pooledBefore = fx.pool.knownUris().toSet()

        fx.coordinator.onDidOpen(TextDocumentItem(viewUri, "xdl", 1, Files.readString(textFile)))
        fx.awaitIdle()

        (fx.pool.knownUris().toSet() - pooledBefore).shouldBeEmpty()
        (fx.client.published[viewUri]?.flatten() ?: emptyList()).shouldBeEmpty()

        // The manifest commit stands for a rebuild, whose follow-up evaluates the open configurations again (see
        // `followUpRebuilds` in `Coordinator.kt`).
        val extraSchema = File(ws, "schemas/extra.xdls").apply {
            writeText("package extra\nrecord Marker {\n  x: String\n}\n")
        }
        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                buildManifest(ws, File(ws, "schemas/s.xdls"), defaultsHosts = emptyList()).copy(
                    members = listOf(
                        MemberRef(uriOf(File(ws, "schemas/s.xdls")), readOnly = false),
                        MemberRef(uriOf(extraSchema), readOnly = false),
                    ),
                ),
            ),
        )
        fx.awaitIdle()

        (fx.client.published[viewUri]?.flatten() ?: emptyList()).shouldBeEmpty()
        fx.coordinator.getEffectiveDefinition(viewUri) shouldBe null
    }

    test("rename, code actions, and formatting all decline on an effective-view URI") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()
        fx.showEffectiveDefinition(appUri)

        val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl").toPath()
        val viewUri = Uris.toUri(textFile)
        fx.coordinator.onDidOpen(TextDocumentItem(viewUri, "xdl", 1, Files.readString(textFile)))
        fx.awaitIdle()

        fx.coordinator.computeRename(viewUri, Position(0, 0), "renamed").get().changes.isNullOrEmpty() shouldBe true
        fx.coordinator.computeCodeActions(viewUri, CodeActionContext(emptyList())).shouldBeEmpty()
        fx.coordinator.computeFormatting(viewUri).shouldBeEmpty()
    }

    test("semantic tokens still work on an opened effective view") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()
        fx.showEffectiveDefinition(appUri)

        val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl").toPath()
        val viewUri = Uris.toUri(textFile)
        fx.coordinator.onDidOpen(TextDocumentItem(viewUri, "xdl", 1, Files.readString(textFile)))
        fx.awaitIdle()

        fx.coordinator.computeSemanticTokens(viewUri).size shouldBeGreaterThan 0
    }
})
