package xdl.skills

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.ClientCapabilities
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceFolder
import xdl.lsp.support.ServerFixture
import xdl.lsp.support.WebAppFixture
import java.io.File
import java.nio.file.Files

/**
 * The push diagnostics of the language server, which [ServerFixture] runs in process. A configuration resolves against
 * the schema of its workspace. The server publishes diagnostics for a document with an error and none for a clean
 * one, and publishes again after an edit of a configuration.
 */
class LspDiagnosticsSpec : FunSpec({

    test("push-diagnostics resolve standalone config vs sibling schema and track edits") {
        // A schema, a configuration valid against it and one invalid against it, and a schema that does not parse
        // (`WebAppFixture`).
        val ws = WebAppFixture.writeWorkspace(Files.createTempDirectory("xdl-lsp-smoke").toFile())
        write(ws, "bad.xdls", WebAppFixture.badSchema)

        ServerFixture().use { fx ->
            fx.serverProxy.initialize(
                InitializeParams().apply {
                    rootUri = ws.toURI().toString()
                    workspaceFolders = listOf(WorkspaceFolder(ws.toURI().toString(), "smoke"))
                    capabilities = ClientCapabilities()
                },
            ).get()
            fx.serverProxy.initialized(InitializedParams())

            fun open(name: String, lang: String) =
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(
                        TextDocumentItem(uri(ws, name), lang, 1, File(ws, name).readText()),
                    ),
                )

            open("schema.xdls", "xdls")
            open("bad.xdls", "xdls")
            open("good.xdl", "xdl")
            open("bad.xdl", "xdl")
            fx.awaitIdle()

            fun diagnostics(name: String): List<Diagnostic> =
                fx.client.awaitPublishCount(uri(ws, name), atLeast = 1, timeoutMillis = PUBLISH_TIMEOUT_MILLIS)

            assertClean(diagnostics("schema.xdls"), "schema.xdls")
            assertHasDiagnostics(diagnostics("bad.xdls"), "bad.xdls")
            assertClean(diagnostics("good.xdl"), "good.xdl")
            assertHasDiagnostics(diagnostics("bad.xdl"), "bad.xdl")

            // An edit that breaks `good.xdl`, then one that fixes it.
            val goodUri = uri(ws, "good.xdl")
            var version = 1
            val baseline = fx.client.publishCount(goodUri)

            fun change(text: String) = fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(goodUri, ++version),
                    listOf(TextDocumentContentChangeEvent(text)), // the whole text, with no range
                ),
            )

            change("webApp {\n  javaVersion \"oops-not-an-int\"\n}\n")
            fx.awaitIdle()
            assertHasDiagnostics(
                fx.client.awaitPublishCount(goodUri, baseline + 1, timeoutMillis = PUBLISH_TIMEOUT_MILLIS),
                "good.xdl (after error edit)",
            )

            change("webApp {\n  javaVersion 21\n  hotReload {\n    reloadDelayMs 50\n  }\n}\n")
            fx.awaitIdle()
            assertClean(
                fx.client.awaitPublishCount(goodUri, baseline + 2, timeoutMillis = PUBLISH_TIMEOUT_MILLIS),
                "good.xdl (after fix edit)",
            )

            // A file that the workspace did not hold when the server started, which the server evaluates when the
            // client opens it.
            write(ws, "created.xdl", "webApp {\n  javaVersion 9\n  port \"nope\"\n}\n") // a string for an `Int`
            open("created.xdl", "xdl")
            fx.awaitIdle()
            assertHasDiagnostics(diagnostics("created.xdl"), "created.xdl")
        }
        ws.deleteRecursively()
    }
})

private const val PUBLISH_TIMEOUT_MILLIS = 8_000L

private fun write(dir: File, name: String, text: String) = File(dir, name).writeText(text)

private fun uri(dir: File, name: String): String = File(dir, name).toURI().toString()

private fun assertClean(diags: List<Diagnostic>, label: String) =
    withClue("$label expected CLEAN but got: ${diags.render()}") { diags.isEmpty() shouldBe true }

private fun assertHasDiagnostics(diags: List<Diagnostic>, label: String) =
    withClue("$label expected diagnostics but was clean") { diags.isNotEmpty() shouldBe true }

private fun List<Diagnostic>.render(): String =
    joinToString("; ") { "${it.range.start.line + 1}:${it.range.start.character + 1} ${it.message}" }
