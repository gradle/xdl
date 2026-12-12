package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The diagnostics of a schema that the scan of a workspace folder found, after its close and its reopen. A close
 * clears no diagnostic, and a rebuild publishes those of the schema's pool entry (see `settleClosedSchema` in
 * [Coordinator]). [SchemaClosePoolSpec] checks the pool entry of a schema that no scan found.
 */
class SchemaCloseDiagnosticsSpec : FunSpec({

    val broken = "record R {\n  x: Missing\n}\n"
    val clean = "record R {\n  x: String\n}\n"

    /** A server over one workspace folder whose scan found a schema with [text] on disk. */
    fun workspaceWith(text: String): Pair<CoordinatorFixture, File> {
        val ws = tempdir().realpathed()
        val file = File(ws, "s.xdls").apply { writeText(text) }
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        return fx to file
    }

    test("a schema closed unmodified keeps its errors, and so does its reopen") {
        val (fx, file) = workspaceWith(broken)
        val uri = uriOf(file)
        fx.openSchema(uri, broken)
        fx.awaitIdle()
        withClue("precondition") { fx.client.latestDiagnostics(uri).shouldNotBeEmpty() }

        fx.coordinator.onDidClose(uri)
        fx.evictClosedSchemasNow()
        withClue("after the close") { fx.client.latestDiagnostics(uri).shouldNotBeEmpty() }

        fx.openSchema(uri, broken)
        fx.evictClosedSchemasNow()
        withClue("after the reopen") { fx.client.latestDiagnostics(uri).shouldNotBeEmpty() }
    }

    test("a schema closed with an unsaved error is published from its disk text") {
        val (fx, file) = workspaceWith(clean)
        val uri = uriOf(file)
        fx.openSchema(uri, broken)
        fx.awaitIdle()
        withClue("precondition") { fx.client.latestDiagnostics(uri).shouldNotBeEmpty() }

        fx.coordinator.onDidClose(uri)
        fx.evictClosedSchemasNow()

        fx.client.latestDiagnostics(uri).shouldBeEmpty()
    }

    test("a schema closed after its file was deleted has its errors withdrawn") {
        val (fx, file) = workspaceWith(broken)
        val uri = uriOf(file)
        fx.openSchema(uri, broken)
        fx.awaitIdle()
        withClue("precondition") { fx.client.latestDiagnostics(uri).shouldNotBeEmpty() }

        file.delete()
        fx.coordinator.onDidClose(uri)
        fx.evictClosedSchemasNow()

        fx.client.latestDiagnostics(uri).shouldBeEmpty()
    }
})
