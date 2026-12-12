package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CreateFile
import org.eclipse.lsp4j.TextDocumentEdit
import java.io.File
import java.nio.file.Files
import xdl.lsp.internal.Uris
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.RecordingClient
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf

/**
 * The delivery of the effective view's text by the client's write, when the client advertises `documentChanges` and
 * the `create` resource operation, and by the server's write when the client declines the edit or the request fails
 * (`docs/specs/effective-view.md` §2.1).
 */
class EffectiveViewClientWriteSpec : FunSpec({

    val schema = """
        root JavaLibrary {
          javaLib {
            name: String
            version: String?
          }
        }
    """.trimIndent() + "\n"

    /**
     * The fixture of `xdl.lsp.support.fixtureWithSchema`, with a [RecordingClient] that answers `workspace/applyEdit`
     * with [applyEditResult]. When [applyEditResult] is null, the request throws instead.
     */
    fun fixtureWithSchema(applyEditResult: Boolean? = true): Pair<CoordinatorFixture, File> =
        fixtureWithSchema(schema, withDefaultsHost = false, client = RecordingClient(applyEditResult))

    test(
        "capability-on: applyEdit carries CreateFile(overwrite)+full-text edit, the on-disk " +
            "sidecar's hash matches, and showDocument fires after",
    ) {
        val (fx, ws) = fixtureWithSchema()
        fx.coordinator.setCreateFileSupported(true)
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val text = fx.showEffectiveDefinition(appUri)

        val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl").toPath()
        val jsonFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.json").toPath()
        val textUri = Uris.toUri(textFile)

        fx.client.appliedEdits shouldHaveSize 1
        val edit = fx.client.appliedEdits.single()
        val changes = edit.documentChanges.shouldNotBeNull()
        changes shouldHaveSize 2

        val create = changes[0].right as CreateFile
        create.uri shouldBe textUri
        create.options.overwrite shouldBe true
        // Both options are set, and neither is null (see `effectiveViewCreateEdit` in `Coordinator.kt`).
        create.options.ignoreIfExists shouldBe false

        val fill = changes[1].left as TextDocumentEdit
        fill.textDocument.uri shouldBe textUri
        fill.edits shouldHaveSize 1
        val replace = fill.edits.single().left
        replace.newText shouldBe text
        // A replace of the whole document (see `effectiveViewCreateEdit` in `Coordinator.kt`).
        replace.range.start.line shouldBe 0
        replace.range.start.character shouldBe 0
        replace.range.end.line shouldBe Int.MAX_VALUE

        // The server writes the sidecar, whose hash matches the text handed to the client.
        Files.isRegularFile(jsonFile) shouldBe true
        val sidecar = EffectiveViewSidecarCodec.read(Files.readString(jsonFile), text)
        sidecar.shouldNotBeNull()

        // The client here answers `workspace/applyEdit` at once.
        fx.client.shownDocuments.count { it == textUri } shouldBe 1
    }

    test("applied == false falls back to the server-side write and still shows the document") {
        val (fx, ws) = fixtureWithSchema(applyEditResult = false)
        fx.coordinator.setCreateFileSupported(true)
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val text = fx.showEffectiveDefinition(appUri)

        fx.client.appliedEdits shouldHaveSize 1

        val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl").toPath()
        Files.isRegularFile(textFile) shouldBe true
        Files.readString(textFile) shouldBe text

        fx.client.shownDocuments shouldContain Uris.toUri(textFile)
    }

    test("a request that throws instead of resolving also falls back to the server-side write") {
        val (fx, ws) = fixtureWithSchema(applyEditResult = null)
        fx.coordinator.setCreateFileSupported(true)
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val text = fx.showEffectiveDefinition(appUri)

        fx.client.appliedEdits shouldHaveSize 1

        val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl").toPath()
        Files.isRegularFile(textFile) shouldBe true
        Files.readString(textFile) shouldBe text
        fx.client.shownDocuments shouldContain Uris.toUri(textFile)
    }

    test("capability-off: no applyEdit is sent; the server writes the text file directly, as today") {
        val (fx, ws) = fixtureWithSchema()
        // `setCreateFileSupported` stays at its default, false.
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val text = fx.showEffectiveDefinition(appUri)

        fx.client.appliedEdits.shouldBeEmpty()
        val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl").toPath()
        Files.isRegularFile(textFile) shouldBe true
        Files.readString(textFile) shouldBe text
        fx.client.shownDocuments shouldContain Uris.toUri(textFile)
    }
})
