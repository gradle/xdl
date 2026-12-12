package xdl.playground.app

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.editor.model.Control
import xdl.editor.model.Location
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Range
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.TypeInfo
import xdl.editor.presentation.ModelRows
import xdl.playground.CONFIG_DOC
import xdl.playground.Diagnostic
import xdl.playground.EditorModelResult
import xdl.playground.editorModel

/** The mark of the configuration pane for the row selected in the Visual pane ([TextMarks]), and its runs. */
class TextMarkSpec : FunSpec({

    fun node(written: Range? = null, source: Source? = null) =
        Node("p", NodeKind.PROPERTY, "p", state = NodeState.SET_HERE, type = TypeInfo("Int", Control.Number(true)), written = written, source = source)

    test("a written node marks its whole written range") {
        TextMarks.forNode(node(written = Range(4, 12)), CONFIG_DOC, 40) shouldBe TextMark(4, 12, TextMark.Kind.WRITTEN)
    }

    test("a value from a rule in this file marks the rule as its source, one from elsewhere nothing") {
        val here = Source(SourceKind.USER_DEFAULT, layer = "playground", at = Location(CONFIG_DOC, Range(20, 30)))
        TextMarks.forNode(node(source = here), CONFIG_DOC, 40) shouldBe TextMark(20, 30, TextMark.Kind.SOURCE)
        TextMarks.forNode(node(source = here.copy(at = Location("schema.xdls", Range(1, 5)))), CONFIG_DOC, 40) shouldBe null
        TextMarks.forNode(node(source = Source(SourceKind.SCHEMA_DEFAULT)), CONFIG_DOC, 40) shouldBe null
        TextMarks.forNode(node(), CONFIG_DOC, 40) shouldBe null
    }

    test("a range is clamped into the text, an empty one marks nothing") {
        TextMarks.forNode(node(written = Range(30, 60)), CONFIG_DOC, 40) shouldBe TextMark(30, 40, TextMark.Kind.WRITTEN)
        TextMarks.forNode(node(written = Range(50, 60)), CONFIG_DOC, 40) shouldBe null
    }

    test("over a real model: a written property, and the defaults rule that supplies a value") {
        val schema = """
            trait Defaults {
              defaults: [default]?
            }
            root App with Defaults {
              app {
                port: Int = 1
                name: String?
              }
            }
        """.trimIndent() + "\n"
        val config = "app {\n  port 8080\n  defaults [app { name \"demo\" }]\n}\n"
        val root = editorModel(schema, config).shouldBeInstanceOf<EditorModelResult.Model>().model.root!!
        val port = TextMarks.forNode(ModelRows.find(root, "port")!!, CONFIG_DOC, config.length)!!
        config.substring(port.start, port.end) shouldBe "port 8080"
        val name = TextMarks.forNode(ModelRows.find(root, "name")!!, CONFIG_DOC, config.length)!!
        name.kind shouldBe TextMark.Kind.SOURCE
        config.substring(name.start, name.end).contains("\"demo\"") shouldBe true
    }

    test("the mark cuts the highlight and rides along with tokens and squiggles") {
        val text = "abcdefgh"
        val diag = Diagnostic(severity = "error", message = "x", startOffset = 2, endOffset = 4, line = 1, column = 3)
        val segs = highlightSegments(text, emptyList(), listOf(diag), TextMark(3, 6, TextMark.Kind.WRITTEN))
        segs shouldBe listOf(
            Segment("ab", emptyList()),
            Segment("c", listOf("pg-sq-error")),
            Segment("d", listOf("pg-sq-error", "pg-mark")),
            Segment("ef", listOf("pg-mark")),
            Segment("gh", emptyList()),
        )
        highlightSegments(text, emptyList(), emptyList(), TextMark(6, 99, TextMark.Kind.SOURCE)).last() shouldBe Segment("gh", listOf("pg-mark-source"))
        highlightSegments(text, emptyList(), emptyList(), null) shouldBe listOf(Segment(text, emptyList()))
    }
})
