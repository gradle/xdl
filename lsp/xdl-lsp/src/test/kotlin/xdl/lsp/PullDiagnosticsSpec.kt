package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentDiagnosticParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceFolder
import xdl.lsp.support.ServerFixture
import xdl.lsp.support.WebAppFixture
import xdl.lsp.support.uriOf
import java.io.File

/**
 * Pull diagnostics (`textDocument/diagnostic`) over an LSP connection to the server. A pull right after a `didOpen`
 * reports the text that the `didOpen` sent, with no wait between the two. The server checks a configuration against
 * the schema that the scan of the workspace folder finds beside it.
 */
class PullDiagnosticsSpec : FunSpec({

    /** A server with [ws] as its workspace folder, after its initialization has settled. */
    fun boot(ws: File): ServerFixture {
        val fx = ServerFixture()
        val init = InitializeParams().apply {
            workspaceFolders = listOf(WorkspaceFolder(uriOf(ws), "ws"))
            // No `processId`, as a client of the warm socket server sends none.
        }
        fx.serverProxy.initialize(init).get()
        fx.serverProxy.initialized(InitializedParams())
        check(fx.awaitIdle()) { "server did not settle after init" }
        return fx
    }

    fun open(fx: ServerFixture, uri: String, languageId: String, text: String) {
        fx.serverProxy.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, languageId, 1, text))
        )
    }

    fun pull(fx: ServerFixture, uri: String) =
        fx.serverProxy.textDocumentService
            .diagnostic(DocumentDiagnosticParams(TextDocumentIdentifier(uri)))
            .get()
            .relatedFullDocumentDiagnosticReport
            .items

    fun workspace(): File = WebAppFixture.writeSchema(tempdir())

    test("valid .xdl pulls CLEAN (resolved against sibling schema)") {
        val ws = workspace()
        boot(ws).use { fx ->
            val uri = uriOf(File(ws, "good.xdl"))
            open(fx, uri, "xdl", WebAppFixture.goodConfig)
            pull(fx, uri).shouldBeEmpty()
        }
    }

    test("invalid .xdl pulls a diagnostic IMMEDIATELY after didOpen (freshness)") {
        val ws = workspace()
        boot(ws).use { fx ->
            val uri = uriOf(File(ws, "bad.xdl"))
            // `badConfig` gives the `Int` property `javaVersion` a string.
            open(fx, uri, "xdl", WebAppFixture.badConfig)
            val items = pull(fx, uri)
            items.size shouldBeGreaterThan 0
            items.joinToString("\n") { it.message.left ?: "" } shouldContain "type mismatch"
        }
    }

    test("invalid .xdls pulls a diagnostic") {
        val ws = tempdir()
        val uri = uriOf(File(ws, "bad.xdls"))
        boot(ws).use { fx ->
            open(fx, uri, "xdls", WebAppFixture.badSchema)
            check(fx.awaitIdle()) { "schema rebuild did not settle" }
            val items = pull(fx, uri)
            items.size shouldBeGreaterThan 0
            items.joinToString("\n") { it.message.left ?: "" } shouldContain "optional property"
        }
    }

    test("a .xdls pulled under the CLIENT's URI spelling still reports its registry error") {
        // The client spells the URI with `File.toURI()`, as `file:/tmp/…`, and the scan of the folder with
        // `Path.toUri()`, as `file:///tmp/…`. The scan builds the registry, which keys the error by its spelling. The
        // `didOpen` of the same text starts no rebuild.
        val ws = tempdir()
        val broken = File(ws, "broken.xdls")
        broken.writeText(WebAppFixture.brokenSchema)
        boot(ws).use { fx ->
            val clientSpelling = broken.toURI().toString()
            check(clientSpelling != uriOf(broken)) { "expected the two spellings to differ" }
            open(fx, clientSpelling, "xdls", broken.readText())
            check(fx.awaitIdle()) { "schema rebuild did not settle" }
            val items = pull(fx, clientSpelling)
            items.size shouldBeGreaterThan 0
            items.joinToString("\n") { it.message.left ?: "" } shouldContain "unresolved reference"
        }
    }

    test("valid .xdls pulls CLEAN") {
        val ws = workspace()
        boot(ws).use { fx ->
            val uri = uriOf(File(ws, "schema.xdls"))
            open(fx, uri, "xdls", WebAppFixture.schema)
            check(fx.awaitIdle()) { "schema rebuild did not settle" }
            pull(fx, uri).shouldBeEmpty()
        }
    }

    test("an unopened URI pulls a CLEAN (empty) report, not an error") {
        val ws = workspace()
        boot(ws).use { fx ->
            pull(fx, uriOf(File(ws, "never-opened.xdl"))).shouldBeEmpty()
        }
    }
})
