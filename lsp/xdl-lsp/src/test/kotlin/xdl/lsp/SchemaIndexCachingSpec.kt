package xdl.lsp

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import xdl.lsp.support.ServerFixture
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/**
 * The type names that completion offers in a schema after the open, change or close of another schema. The index
 * reads the last valid parse of each schema ([DocumentPool.lastValidParsedFor]).
 *
 * A test waits for a publish of diagnostics, not for an idle server, since the server can be idle while the publish
 * is still in the pipe of the connection. Where a rebuild publishes no new diagnostics, a test asks for the
 * completion until it changes.
 */
class SchemaIndexCachingSpec : FunSpec({

    fun typeCompletionLabels(fx: ServerFixture, uri: String, line: Int, column: Int): List<String> =
        fx.serverProxy.textDocumentService.completion(
            CompletionParams(TextDocumentIdentifier(uri), Position(line, column))
        ).get(5, TimeUnit.SECONDS).left.map { it.label }

    /** Opens [uri] and waits for its first publish of diagnostics. */
    fun openAndAwait(fx: ServerFixture, uri: String, languageId: String, text: String) {
        fx.serverProxy.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, languageId, 1, text))
        )
        fx.client.awaitPublishCount(uri, 1)
    }

    /** Changes [uri] and waits for its next publish of diagnostics. */
    fun changeAndAwait(fx: ServerFixture, uri: String, version: Int, text: String) {
        val before = fx.client.publishCount(uri)
        fx.serverProxy.textDocumentService.didChange(
            DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier(uri, version),
                listOf(TextDocumentContentChangeEvent(text))
            )
        )
        fx.client.awaitPublishCount(uri, before + 1)
    }

    // A text that does not parse and that ends at a type position with no partial name, where completion offers
    // every type name in scope.
    val targetText = "type X = "

    test("baseline: a clean .xdls's records appear in another file's type-position completion") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schema = "file:///a.xdls"
            val target = "file:///t.xdls"
            openAndAwait(fx, schema, "xdls", "record Foo {\n  x: String\n}\n")
            openAndAwait(fx, target, "xdls", targetText)

            typeCompletionLabels(fx, target, 0, targetText.length) shouldContain "Foo"
        }
    }

    test("a parse-breaking didChange preserves the doc's prior types in completion (cache is sticky)") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schema = "file:///a.xdls"
            val target = "file:///t.xdls"
            openAndAwait(fx, schema, "xdls", "record Foo {\n  x: String\n}\n")
            openAndAwait(fx, target, "xdls", targetText)
            typeCompletionLabels(fx, target, 0, targetText.length) shouldContain "Foo"

            // A declaration with no body, which does not parse.
            changeAndAwait(fx, schema, 2, "record Foo")
            (fx.client.lastDiagnosticsFor(schema) ?: emptyList()).isNotEmpty() shouldBe true

            typeCompletionLabels(fx, target, 0, targetText.length) shouldContain "Foo"
        }
    }

    test("a didChange to a different valid schema replaces the cache (prior types are gone)") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schema = "file:///a.xdls"
            val target = "file:///t.xdls"
            openAndAwait(fx, schema, "xdls", "record Foo {\n  x: String\n}\n")
            openAndAwait(fx, target, "xdls", targetText)

            // The new text parses. Its diagnostics stay empty, so no publish follows the rebuild.
            fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(schema, 2),
                    listOf(TextDocumentContentChangeEvent("record Bar {\n  y: Int\n}\n")),
                )
            )

            eventually(5.seconds) {
                val labels = typeCompletionLabels(fx, target, 0, targetText.length)
                labels shouldContain "Bar"
                labels shouldNotContain "Foo"
            }
        }
    }

    test("didClose evicts the cache entry when no on-disk source exists for the URI") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schema = "file:///nonexistent/a.xdls"
            val target = "file:///t.xdls"
            openAndAwait(fx, schema, "xdls", "record Foo {\n  x: String\n}\n")
            openAndAwait(fx, target, "xdls", targetText)
            typeCompletionLabels(fx, target, 0, targetText.length) shouldContain "Foo"

            fx.serverProxy.textDocumentService.didClose(
                DidCloseTextDocumentParams(TextDocumentIdentifier(schema))
            )

            // The URI names no file on disk, so the close leaves no text of it in the pool. The diagnostics of
            // the other schema do not change, so no publish follows the rebuild.
            eventually(5.seconds) {
                typeCompletionLabels(fx, target, 0, targetText.length) shouldNotContain "Foo"
            }
        }
    }

    test("breaking one .xdls leaves another file's types intact (cross-URI isolation)") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val a = "file:///a.xdls"
            val b = "file:///b.xdls"
            val target = "file:///t.xdls"
            openAndAwait(fx, a, "xdls", "record Foo {\n  x: String\n}\n")
            openAndAwait(fx, b, "xdls", "record Bar {\n  y: Int\n}\n")
            openAndAwait(fx, target, "xdls", targetText)

            changeAndAwait(fx, a, 2, "record Foo")

            val labels = typeCompletionLabels(fx, target, 0, targetText.length)
            labels shouldContain "Foo" // the last valid parse of `a.xdls`
            labels shouldContain "Bar" // the current parse of `b.xdls`
        }
    }
})
