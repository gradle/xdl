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
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.DiagnosticCodes
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.lsp.support.ServerFixture
import java.util.concurrent.TimeUnit

/**
 * The missing-property quick fix at the cursor, whatever the layout of the record's literal
 * ([MissingPropertyQuickFix.cursorActionsFor]). The diagnostic of an anonymous block covers only its `{…}`. With the
 * cursor on the property of a one-line `r {}`, a client then sends no diagnostic in the context of `codeAction`, and
 * the fix is offered from the range of the request.
 */
class MissingPropertyCursorQuickFixSpec : FunSpec({

    val schema = "root T { t { r: R } }\nrecord R { p: String }\n"

    fun titlesForCursor(config: String, line: Int, character: Int, schemaText: String = schema): List<String> {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem("file:///s.xdls", "xdls", 1, schemaText))
            )
            fx.client.awaitPublishCount("file:///s.xdls", 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, config))
            )
            fx.client.awaitPublishCount(xdlUri, 1) // the diagnostic of the missing `p` of `R`

            // An editor whose cursor is on `r`, which the diagnostic of `{}` does not cover. The client sends the range
            // of the cursor and no diagnostic.
            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                Range(Position(line, character), Position(line, character)),
                CodeActionContext(emptyList()),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)
            return actions.map { it.right.title }
        }
    }

    test("single-line `r {}` offers the fix with the cursor on the property name") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem("file:///s.xdls", "xdls", 1, schema))
            )
            fx.client.awaitPublishCount("file:///s.xdls", 1) shouldBe emptyList()
            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "t {\n  r {}\n}\n"))
            )
            fx.client.awaitPublishCount(xdlUri, 1)

            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                Range(Position(1, 2), Position(1, 2)),
                CodeActionContext(emptyList()),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)
            actions.size shouldBe 1
            val action = actions.single().right
            action.title shouldBe "Add missing 'p'"
            val edit = action.edit.changes[xdlUri]!!.single()
            // In an empty block, the fix replaces `{}` with an indented body.
            edit.range shouldBe Range(Position(1, 4), Position(1, 6))
            edit.newText shouldBe "{\n    p \"\"\n  }"
        }
    }

    test("single-line `r {}` offers the fix with the cursor between the braces") {
        titlesForCursor("t {\n  r {}\n}\n", line = 1, character = 5) shouldBe listOf("Add missing 'p'")
    }

    test("multi-line nested block offers the fix with the cursor on the property name") {
        titlesForCursor("t {\n  r {\n  }\n}\n", line = 1, character = 2) shouldBe listOf("Add missing 'p'")
    }

    test("cursor away from the offending record offers no missing-property fix") {
        // On the block name `t`, whose only property `r` is written.
        titlesForCursor("t {\n  r {}\n}\n", line = 0, character = 0) shouldBe emptyList()
    }

    context("the innermost record the cursor is on wins, with no enclosing or sibling bleed") {
        val nestedSchema =
            "root T { t { outer: Outer } }\nrecord Outer { p: Int\n  inner: Inner }\nrecord Inner { q: Int }\n"
        val nestedConfig = "t {\n  outer {\n    inner {}\n  }\n}\n"

        test("cursor inside an inner record offers only the inner fix, not the enclosing record's") {
            // `outer` lacks `p` and `inner` lacks `q`, and the cursor is on `inner`.
            titlesForCursor(nestedConfig, line = 2, character = 4, schemaText = nestedSchema) shouldBe
                listOf("Add missing 'q'")
        }

        test("cursor in the enclosing record but outside the inner offers only the enclosing fix") {
            // On `outer`, which lacks `p`, outside `inner`, which lacks `q`.
            titlesForCursor(nestedConfig, line = 1, character = 2, schemaText = nestedSchema) shouldBe
                listOf("Add missing 'p'")
        }

        test("cursor on one list element offers only that element's missing-property fix, not its siblings'") {
            val listSchema = "root T { t { items: [R] } }\nrecord R { x: Int }\n"
            // Two elements, each lacking `x`, with the cursor on the first `{}`. The refactor of `ComposeAsRefactor` is
            // offered there too, for the literal of `items` around the element, as an action of another kind.
            titlesForCursor("t {\n  items [\n    {},\n    {}\n  ]\n}\n", line = 2, character = 5, schemaText = listSchema) shouldBe
                listOf("Add missing 'x'", "Compose as 'append'", "Compose as 'prepend'")
        }
    }

    test("single-line extension activation `deps {}` offers the fix with the cursor on the block name") {
        // A one-line extension activation, where the fix is offered on the block name `deps` and not only on `{}`.
        val extSchema =
            "root T with Cap { t {} }\ntrait Cap\nextension Deps for Cap { deps { lib: String } }\n"
        titlesForCursor("t {\n  deps {}\n}\n", line = 1, character = 2, schemaText = extSchema) shouldBe
            listOf("Add missing 'lib'")
    }

    context("container elements") {
        // The record of a list element or a map entry gets the diagnostic of a missing property with its code and its
        // data, as a root's body does.

        test("cursor on a map element offers that element's missing-property fix") {
            val mapSchema = "root T { t { libs: [String: R] } }\nrecord R { x: Int }\n"
            titlesForCursor("t {\n  libs [\n    k: {}\n  ]\n}\n", line = 2, character = 8, schemaText = mapSchema) shouldBe
                listOf("Add missing 'x'", "Compose as 'put'")
        }

        test("the diagnostic-driven path (MissingPropertyQuickFix.actionsFor, not cursorActionsFor) finds a list element's fix") {
            // The error of a list element's record from `Evaluator.evaluate`, as `Diagnostics.fromEvalError` publishes
            // it, read by `actionsFor`, the path of a request whose context holds the diagnostic.
            val build = SchemaRegistry.build(
                listOf(NamedSchema("s.xdls", "root T { t { items: [R] } }\nrecord R { x: Int }\n"))
            )
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            val text = "t {\n  items [\n    {\n    }\n  ]\n}\n"
            val parsed = Parser.parse("app.xdl", text)
            check(parsed is ParseResult.Valid) { "parse failed: $parsed" }
            val result = Evaluator.evaluate(build.registry, parsed.file, parsed.sourceMap)
            val definition = result.definition!!
            val error = result.errors.single { it.code == DiagnosticCodes.C_MISSING_PROPERTY }
            val diagnostic = Diagnostics.fromEvalError(error, parsed.sourceMap)

            val actions = MissingPropertyQuickFix.actionsFor("file:///app.xdl", diagnostic, text, parsed.sourceMap, definition)
            actions.map { it.title } shouldBe listOf("Add missing 'x'")
        }
    }
})
