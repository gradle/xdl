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
import xdl.lsp.support.ServerFixture
import java.util.concurrent.TimeUnit

/**
 * The missing-property quick fix on a record body of one line, in two shapes:
 *
 * - an empty block `c {}` whose record has a property with a default, which the tree holds as a ghost, where the fix
 *   reads the emptiness from the source and writes a body of several lines;
 * - a block `c { name "x" }` with an item, where the fix appends after its last item with a comma, on the same line.
 */
class MissingPropertyNonEmptySingleLineSpec : FunSpec({

    fun firstAction(schema: String, config: String, line: Int, character: Int, withContext: Boolean) =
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
            val diags = fx.client.awaitPublishCount(xdlUri, 1)
            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                Range(Position(line, character), Position(line, character)),
                if (withContext) CodeActionContext(diags) else CodeActionContext(emptyList()),
            )
            fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS).map { it.right }
        }

    /**
     * A schema where `C.name` has a default and `version`, from the trait `Bar`, is required. The source of `c {}` is
     * empty, and its tree holds `name` as a ghost.
     */
    val defaultedSchema = "root T { t { c: C } }\nrecord C with Bar { name: String = \"x\" }\ntrait Bar { version: Int }\n"

    test("empty `c {}` whose record has a defaulted property still offers the fix (cursor on name)") {
        firstAction(defaultedSchema, "t {\n  c {}\n}\n", line = 1, character = 2, withContext = false)
            .map { it.title } shouldBe listOf("Add missing 'version'")
    }

    test("empty `c {}` with a default ghost shapes a fresh multi-line body (not a stray comma)") {
        val action = firstAction(defaultedSchema, "t {\n  c {}\n}\n", line = 1, character = 2, withContext = false).single()
        val edit = action.edit.changes["file:///app.xdl"]!!.single()
        edit.range shouldBe Range(Position(1, 4), Position(1, 6)) // the `{}` span
        edit.newText shouldBe "{\n    version 0\n  }"
    }

    test("whitespace-only single-line body `c { }` (default ghost) is treated as empty") {
        // Spaces between the braces leave the source empty.
        val action = firstAction(defaultedSchema, "t {\n  c { }\n}\n", line = 1, character = 2, withContext = false).single()
        action.title shouldBe "Add missing 'version'"
        val edit = action.edit.changes["file:///app.xdl"]!!.single()
        edit.range shouldBe Range(Position(1, 4), Position(1, 7)) // the `{ }` span
        edit.newText shouldBe "{\n    version 0\n  }"
    }

    /** [defaultedSchema] with no default for `name`. */
    val plainSchema = "root T { t { c: C } }\nrecord C with Bar { name: String }\ntrait Bar { version: Int }\n"

    test("non-empty single-line `c { name \"x\" }` offers the fix with the cursor on the name") {
        firstAction(plainSchema, "t {\n  c { name \"x\" }\n}\n", line = 1, character = 2, withContext = false)
            .map { it.title } shouldBe listOf("Add missing 'version'")
    }

    test("non-empty single-line block appends after the last item with a comma, staying single-line") {
        val action = firstAction(plainSchema, "t {\n  c { name \"x\" }\n}\n", line = 1, character = 2, withContext = false).single()
        val edit = action.edit.changes["file:///app.xdl"]!!.single()
        edit.range shouldBe Range(Position(1, 14), Position(1, 14))
        edit.newText shouldBe ", version 0"
    }

    test("E2: a pre-existing trailing comma yields a doubled ',,' that still parses (tolerated, not a bug)") {
        // The last item ends with a comma, after which the fix appends `, version 0`. The doubled `,,` leaves the
        // edited document valid, since a run of separators may stand wherever a separator may (`README.md`,
        // "Separators And Newlines").
        val config = "t {\n  c { name \"x\", }\n}\n"
        val action = firstAction(plainSchema, config, line = 1, character = 2, withContext = false).single()
        val edit = action.edit.changes["file:///app.xdl"]!!.single()
        // Right after the trailing comma, which is at character 14.
        edit.range shouldBe Range(Position(1, 15), Position(1, 15))
        edit.newText shouldBe ", version 0"

        // The edit applied at its offset, where line 1 starts at offset 4.
        val insertionOffset = 4 + 15
        val edited = config.substring(0, insertionOffset) + edit.newText + config.substring(insertionOffset)
        edited shouldBe "t {\n  c { name \"x\",, version 0 }\n}\n"

        val reparsed = Parser.parse("edited", edited)
        require(reparsed is ParseResult.Valid) { "expected the doubled-comma edit to still parse; got $reparsed" }
    }
})
