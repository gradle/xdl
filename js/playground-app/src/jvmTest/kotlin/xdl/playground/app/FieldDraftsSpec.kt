package xdl.playground.app

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.editor.model.Control
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.presentation.FieldPhase

/**
 * The drafts and the refusals of the Visual pane ([FieldDrafts], `docs/specs/visual-editor-ux.md` §4), and the pending
 * entry past a refusal and an edit ([NewEntries]). It also covers the keys of a row and the line breaks of a field
 * ([VisualKeys.rowKey], [LineBreaks]).
 */
class FieldDraftsSpec : FunSpec({

    test("an idle draft takes the file's value as the field is rebuilt, a typed one keeps its text") {
        val drafts = FieldDrafts()
        drafts.record("port", "11").text shouldBe "11"
        drafts.record("port", "12").text shouldBe "12"
        drafts.typed("port", "1")
        drafts.held("port") shouldBe FieldPhase.TYPING
        drafts.record("port", "13").text shouldBe "1"
    }

    test("a commit sends the text, the file's answer accepts it, and the field is idle on it") {
        val drafts = FieldDrafts()
        drafts.record("port", "11")
        drafts.typed("port", "21")
        val sent = drafts.commit("port", "11")
        sent.send shouldBe true
        drafts.held("port") shouldBe FieldPhase.SENT
        // The rebuild during the edit shows the sent text, whatever the file holds meanwhile.
        drafts.record("port", "11").text shouldBe "21"
        drafts.accepted("port")
        drafts.held("port") shouldBe FieldPhase.IDLE
        drafts.record("port", "21").text shouldBe "21"
    }

    test("a refused value stays in its field with the refusal under its row until the field is left") {
        val drafts = FieldDrafts()
        drafts.record("port", "11")
        drafts.typed("port", "30")
        drafts.commit("port", "11")
        drafts.refused("port", "value does not satisfy refinement 'Port'")
        drafts.held("port") shouldBe FieldPhase.REFUSED
        drafts.refusal("port") shouldBe "value does not satisfy refinement 'Port'"
        // A refresh does not replace the text.
        drafts.record("port", "11").text shouldBe "30"
        val left = drafts.leave("port", "11")
        left.sync shouldBe true
        left.clearRefusal shouldBe true
        drafts.refusal("port") shouldBe null
        drafts.record("port", "11").text shouldBe "11"
    }

    test("typing after a refusal is the user's again, and the next commit clears the refusal") {
        val drafts = FieldDrafts()
        drafts.record("port", "11")
        drafts.typed("port", "30")
        drafts.commit("port", "11")
        drafts.refused("port", "no")
        drafts.typed("port", "20")
        drafts.held("port") shouldBe FieldPhase.TYPING
        drafts.refusal("port") shouldBe "no"
        drafts.commit("port", "11").send shouldBe true
        drafts.refusal("port") shouldBe null
    }

    test("escape puts the file's value back and drops a refusal") {
        val drafts = FieldDrafts()
        drafts.record("port", "11")
        drafts.typed("port", "30")
        drafts.commit("port", "11")
        drafts.refused("port", "no")
        val back = drafts.followFile("port", "11")
        back.sync shouldBe true
        drafts.held("port") shouldBe FieldPhase.IDLE
        drafts.refusal("port") shouldBe null
    }

    test("an undo or a redo of the file puts the file's value back into every field") {
        val drafts = FieldDrafts()
        drafts.record("port", "11")
        drafts.typed("port", "30")
        drafts.record("host", "a")
        drafts.typed("host", "b")
        drafts.commit("host", "a")
        drafts.refused("host", "no")
        drafts.record("name", "x")
        drafts.typed("name", "y")
        drafts.commit("name", "x")
        drafts.followFileAll()
        for (id in listOf("port", "host", "name")) drafts.held(id) shouldBe FieldPhase.IDLE
        drafts.refusal("host") shouldBe null
        drafts.record("port", "12").text shouldBe "12"
        drafts.record("host", "c").text shouldBe "c"
        drafts.record("name", "z").text shouldBe "z"
    }

    test("a key field's refusal shows under its node's row, a new item's parts under the item's row") {
        val drafts = FieldDrafts()
        drafts.record("env[\"A\"]#key", "A")
        drafts.refused("env[\"A\"]#key", "the map has a key 'B'")
        drafts.refusal("env[\"A\"]") shouldBe "the map has a key 'B'"
        drafts.record("env#new#value", "x")
        drafts.refused("env#new#value", "nope")
        drafts.refusal("env#new") shouldBe "nope"
        // An operation's refusal shows until the next operation on the node.
        drafts.refusedOperation("deps[0]", "cannot remove")
        drafts.refusal("deps[0]") shouldBe "cannot remove"
        drafts.operated("deps[0]")
        drafts.refusal("deps[0]") shouldBe null
    }

    test("drafts follow their nodes through the pane's own edits, and idle ones are pruned") {
        val drafts = FieldDrafts()
        drafts.record("deps[1]", "a")
        drafts.typed("deps[1]", "b")
        drafts.follow(EditOp(EditOpKind.ADD_ELEMENT, "deps", index = 0), "deps[1]")
        drafts.held("deps[1]") shouldBe null
        drafts.held("deps[2]") shouldBe FieldPhase.TYPING
        drafts.record("deps[2]", "a").text shouldBe "b"
        // The value draft of a new item becomes the draft of the written node.
        drafts.record("env#new#value", "v")
        drafts.typed("env#new#value", "w")
        drafts.follow(EditOp(EditOpKind.ADD_ENTRY, "env", key = "\"K\""), "env[\"K\"]")
        drafts.held("env[\"K\"]") shouldBe FieldPhase.TYPING
        drafts.record("gone", "x")
        drafts.prune { it != "gone" }
        drafts.held("gone") shouldBe null
        // The user's drafts survive a prune.
        drafts.prune { false }
        drafts.held("deps[2]") shouldBe FieldPhase.TYPING
    }

    test("a refusal reaching a pending entry not sent leaves it pending; an edit above it drops it") {
        val entries = NewEntries()
        entries.start("env")
        entries.refused()
        entries.current?.container shouldBe "env"
        entries.enter(Control.Text(symbol = false), 0) { it.copy(key = "\"A\"") }
        entries.current?.sent shouldBe true
        entries.refused()
        entries.current?.sent shouldBe false
        entries.current?.key shouldBe "\"A\""
        // An `add`, an `own` and a set elsewhere. Then resets of the container and of a node above it. Last, a reset of
        // `re`, a prefix of the id `res.env` that is not a node above it; see `NewEntries.edited`.
        entries.edited(EditOp(EditOpKind.ADD, "env"))
        entries.edited(EditOp(EditOpKind.OWN, "env"))
        entries.edited(EditOp(EditOpKind.SET, "other"))
        entries.current?.container shouldBe "env"
        entries.edited(EditOp(EditOpKind.RESET, "env"))
        entries.current shouldBe null
        entries.start("res.env")
        entries.edited(EditOp(EditOpKind.RESET, "res"))
        entries.current shouldBe null
        entries.start("res.env")
        entries.edited(EditOp(EditOpKind.RESET, "re"))
        entries.current?.container shouldBe "res.env"
    }

    test("the keys on a focused row, and a one-line field's view of line breaks") {
        VisualKeys.rowKey("Enter", false) shouldBe VisualKeys.RowKey.ENTER
        VisualKeys.rowKey("Delete", false) shouldBe VisualKeys.RowKey.DELETE
        VisualKeys.rowKey("Backspace", false) shouldBe VisualKeys.RowKey.DELETE
        VisualKeys.rowKey("F12", false) shouldBe VisualKeys.RowKey.DECLARATION
        VisualKeys.rowKey("b", true) shouldBe VisualKeys.RowKey.DECLARATION
        VisualKeys.rowKey("b", false) shouldBe null
        VisualKeys.rowKey("Enter", true) shouldBe null
        LineBreaks.show("a\nb") shouldBe "a⏎b"
        LineBreaks.read("a⏎b") shouldBe "a\nb"
    }
})
