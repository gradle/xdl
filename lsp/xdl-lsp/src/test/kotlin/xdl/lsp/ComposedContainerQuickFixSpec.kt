package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import xdl.lsp.support.ServerFixture
import java.util.concurrent.TimeUnit

/**
 * The fix of a missing property, offered at the name of the property that holds a record inside a composed list, as
 * inside a plain list ([RecordPropertyInsertion.headStartFor]). An op record written in the configuration composes
 * the list with no defaults.
 */
class ComposedContainerQuickFixSpec : FunSpec({

    val schema = "root T { t { deps: [R]? } }\nrecord R { inner: I }\nrecord I { p: String }\n"

    fun actionTitles(config: String, line: Int, character: Int): List<String> {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem("file:///s.xdls", "xdls", 1, schema))
            )
            fx.client.awaitPublishCount("file:///s.xdls", 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, config))
            )
            fx.client.awaitPublishCount(xdlUri, 1)

            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                Range(Position(line, character), Position(line, character)),
                CodeActionContext(emptyList()),
            )
            return fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)
                .map { it.right.title }
        }
    }

    /** A configuration whose composed list holds `inner` at column 19 of line 1, and its `{}` at column 25. */
    val composed = "t {\n  deps { append [{ inner {} }] }\n}\n"

    /** A configuration whose plain list holds `inner` at column 10 of line 1. */
    val plain = "t {\n  deps [{ inner {} }]\n}\n"

    test("baseline: a plain list widens the span to the nested record's property name") {
        actionTitles(plain, 1, 11) shouldBe listOf("Add missing 'p'")
    }

    test("a composed list widens the span to the nested record's property name too") {
        actionTitles(composed, 1, 20) shouldBe listOf("Add missing 'p'")
    }

    test("the fix stays available with the cursor inside the composed record's own body") {
        actionTitles(composed, 1, 26) shouldBe listOf("Add missing 'p'")
    }
})
