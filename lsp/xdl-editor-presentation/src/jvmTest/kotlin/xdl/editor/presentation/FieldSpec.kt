package xdl.editor.presentation

import io.kotest.core.spec.style.FunSpec
import xdl.editor.model.Control
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.HeadKind
import xdl.editor.model.Location
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Range
import xdl.editor.model.RuleInfo
import xdl.editor.model.RuleTarget
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.TypeInfo
import xdl.editor.presentation.FieldPhase.IDLE
import xdl.editor.presentation.FieldPhase.REFUSED
import xdl.editor.presentation.FieldPhase.SENT
import xdl.editor.presentation.FieldPhase.TYPING

/**
 * The rules of a text field, [FieldState], [FieldKeys] and [FieldInput], and where Go to Declaration starts
 * ([NodeNavigation]).
 */
class FieldSpec : FunSpec({

    context("FieldState") {
        /** A text field as a client drives it, with [FieldState] giving each transition. */
        class Field(initial: String) {
            var text = initial
            var committed = initial
            var file = initial
            var phase = IDLE
            var sent = 0
            var refusalShown = false

            fun type(typed: String) {
                text = typed
                phase = FieldState.typed(phase, text, committed)
            }

            fun commit() = apply(FieldState.commit(phase, text, committed, file))
            fun leave() = apply(FieldState.leave(phase, text, committed, file))
            fun followFile() = apply(FieldState.followFile())

            fun fileValue(value: String) {
                file = value
                if (FieldState.takesFileValue(phase)) { text = value; committed = value }
            }

            fun accepted() { phase = FieldState.accepted(phase) }
            fun refused() { phase = FieldState.refused(phase); refusalShown = true }

            private fun apply(o: FieldState.Outcome) {
                phase = o.phase
                if (o.send) { committed = text; sent++ }
                if (o.sync) { text = file; committed = file }
                if (o.clearRefusal) refusalShown = false
            }
        }

        test("an idle field takes the file's new value, focused or not") {
            val field = Field("test")
            field.fileValue("name")
            assertEquals("name", field.text)
            assertEquals(IDLE, field.phase)
        }

        test("typing wins over the file until committed") {
            val field = Field("test")
            field.type("tes")
            assertEquals(TYPING, field.phase)
            field.fileValue("name")
            assertEquals("tes", field.text)
        }

        test("a committed value is sent, survives the file's older value, and the field is idle once the file has it") {
            val field = Field("11")
            field.type("21")
            field.commit()
            assertEquals(SENT, field.phase)
            assertEquals(1, field.sent)
            field.fileValue("11")
            assertEquals("21", field.text)
            field.accepted()
            field.fileValue("21")
            assertEquals(IDLE, field.phase)
            assertEquals("21", field.text)
        }

        test("the model echoing the sent value is no answer, so a refusal after it still finds the text") {
            val field = Field("11")
            field.type("30")
            field.commit()
            field.fileValue("30")
            assertEquals(SENT, field.phase)
            field.refused()
            field.fileValue("11")
            assertEquals(REFUSED, field.phase)
            assertEquals("30", field.text)
        }

        test("a refused value stays in the field, whatever the file says meanwhile") {
            val field = Field("11")
            field.type("30")
            field.commit()
            field.refused()
            assertEquals(REFUSED, field.phase)
            field.fileValue("11")
            assertEquals("30", field.text)
            assertFalse(FieldState.takesFileValue(field.phase))
        }

        test("leaving a refused field shows the file's value and clears the refusal") {
            val field = Field("11")
            field.type("30")
            field.commit()
            field.refused()
            field.leave()
            assertEquals(IDLE, field.phase)
            assertEquals("11", field.text)
            assertFalse(field.refusalShown)
        }

        test("typing after a refusal is the user's again, and its commit clears the refusal") {
            val field = Field("11")
            field.type("30")
            field.commit()
            field.refused()
            field.type("20")
            assertEquals(TYPING, field.phase)
            assertTrue(field.refusalShown)
            field.commit()
            assertEquals(SENT, field.phase)
            assertEquals(2, field.sent)
            assertFalse(field.refusalShown)
        }

        test("typing a refused value back to the file's value clears the refusal without an edit") {
            val field = Field("11")
            field.type("30")
            field.commit()
            field.refused()
            field.type("11")
            field.commit()
            assertEquals(IDLE, field.phase)
            assertEquals(1, field.sent)
            assertFalse(field.refusalShown)
        }

        test("a refusal reaching a field typed into since keeps the typing") {
            val field = Field("11")
            field.type("30")
            field.commit()
            field.type("3")
            field.refused()
            assertEquals(TYPING, field.phase)
            assertEquals("3", field.text)
        }

        test("leaving a field with nothing new shows what the file says now") {
            val field = Field("11")
            field.file = "12"
            field.leave()
            assertEquals("12", field.text)
            assertEquals(IDLE, field.phase)
        }

        test("leaving a field with new text commits it, and a sent one waits for the answer") {
            val field = Field("11")
            field.type("21")
            field.leave()
            assertEquals(SENT, field.phase)
            field.leave()
            assertEquals(SENT, field.phase)
            assertEquals(1, field.sent)
        }

        test("following the file drops typing and any refusal") {
            val field = Field("11")
            field.type("30")
            field.commit()
            field.refused()
            field.followFile()
            assertEquals(IDLE, field.phase)
            assertEquals("11", field.text)
        }
    }

    context("FieldKeys") {
        fun op(kind: EditOpKind, node: String, key: String? = null, index: Int? = null) = EditOp(kind, node, key = key, index = index)

        test("an element added before shifts the drafts after it, those before stay") {
            val add = op(EditOpKind.ADD_ELEMENT, "deps", index = 0)
            assertEquals("deps[0]", FieldKeys.translate(add, "deps[1]", "deps[0]"))
            assertEquals("deps[2]", FieldKeys.translate(add, "deps[1]", "deps[1]"))
            assertEquals("deps[3].version", FieldKeys.translate(add, "deps[1]", "deps[2].version"))
            assertEquals("other[1]", FieldKeys.translate(add, "deps[1]", "other[1]"))
        }

        test("a removed element drops its own drafts and shifts those after it") {
            val remove = op(EditOpKind.REMOVE_ELEMENT, "deps[1]")
            assertNull(FieldKeys.translate(remove, null, "deps[1]"))
            assertNull(FieldKeys.translate(remove, null, "deps[1].version"))
            assertEquals("deps[0]", FieldKeys.translate(remove, null, "deps[0]"))
            assertEquals("deps[1]", FieldKeys.translate(remove, null, "deps[2]"))
            assertEquals("deps[9]", FieldKeys.translate(remove, null, "deps[10]"))
        }

        test("a moved element takes its target index and the ones it passes shift by one") {
            val down = op(EditOpKind.MOVE_ELEMENT, "deps[0]", index = 2)
            assertEquals("deps[2]", FieldKeys.translate(down, "deps[2]", "deps[0]"))
            assertEquals("deps[0]", FieldKeys.translate(down, "deps[2]", "deps[1]"))
            assertEquals("deps[1]", FieldKeys.translate(down, "deps[2]", "deps[2]"))
            assertEquals("deps[3]", FieldKeys.translate(down, "deps[2]", "deps[3]"))
            val up = op(EditOpKind.MOVE_ELEMENT, "deps[2]", index = 0)
            assertEquals("deps[0]", FieldKeys.translate(up, "deps[0]", "deps[2]"))
            assertEquals("deps[1]", FieldKeys.translate(up, "deps[0]", "deps[0]"))
            assertEquals("deps[2]", FieldKeys.translate(up, "deps[0]", "deps[1]"))
        }

        test("a renamed key moves the entry's drafts under the new key") {
            val rename = op(EditOpKind.RENAME_KEY, "env[\"A\"]", key = "\"B\"")
            assertEquals("env[\"B\"]", FieldKeys.translate(rename, null, "env[\"A\"]"))
            assertEquals("env[\"B\"].x", FieldKeys.translate(rename, null, "env[\"A\"].x"))
            assertEquals("env[\"AA\"]", FieldKeys.translate(rename, null, "env[\"AA\"]"))
        }

        test("a new item's value draft becomes the written node's, its key draft is done with") {
            val entry = op(EditOpKind.ADD_ENTRY, "env", key = "\"A\"")
            assertEquals("env[\"A\"]", FieldKeys.translate(entry, "env[\"A\"]", "env#new#value"))
            assertNull(FieldKeys.translate(entry, "env[\"A\"]", "env#new#key"))
            assertEquals("env[\"Z\"]", FieldKeys.translate(entry, "env[\"A\"]", "env[\"Z\"]"))
            assertEquals("deps[3]", FieldKeys.translate(op(EditOpKind.ADD_ELEMENT, "deps"), "deps[3]", "deps#new#value"))
            assertEquals("presets[\"java17\"]#key", FieldKeys.translate(op(EditOpKind.ADD_PRESET, "presets", key = "java17"), "presets[\"java17\"]", "presets#new#key"))
        }

        test("other operations change no key") {
            assertEquals("port", FieldKeys.translate(op(EditOpKind.SET, "port"), null, "port"))
            assertEquals("deps[1]", FieldKeys.translate(op(EditOpKind.RESET, "deps"), null, "deps[1]"))
        }
    }

    context("FieldInput") {
        test("a field takes a literal's characters only") {
            assertEquals("123", FieldInput.filtered(FieldInputKind.INTEGRAL, "1a2-3."))
            assertEquals("12.34", FieldInput.filtered(FieldInputKind.DECIMAL, "1x2.3.4"))
            assertEquals("a.b-c_1", FieldInput.filtered(FieldInputKind.SYMBOL, ":a.b-c_1 !"))
            assertEquals("any thing\n", FieldInput.filtered(FieldInputKind.FREE, "any thing\n"))
            assertEquals(FieldInputKind.INTEGRAL, FieldInput.kindOf(Control.Number(integral = true)))
            assertEquals(FieldInputKind.DECIMAL, FieldInput.kindOf(Control.Number(integral = false)))
            assertEquals(FieldInputKind.SYMBOL, FieldInput.kindOf(Control.Text(symbol = true)))
            assertEquals(FieldInputKind.FREE, FieldInput.kindOf(Control.Text(symbol = false)))
            assertEquals(FieldInputKind.INTEGRAL, FieldInput.kindOf(null, branch = "Int"))
            assertEquals(FieldInputKind.FREE, FieldInput.kindOf(Control.Number(integral = true), branch = "String"))
        }
    }

    context("NodeNavigation") {
        val schema = Location("file:///app.xdls", Range(40, 44))
        val ruleAt = Location("file:///settings.gradle.xdl", Range(100, 120))

        fun nav(
            kind: NodeKind = NodeKind.PROPERTY, state: NodeState = NodeState.SET_HERE, written: Range? = null,
            declaredAt: Location? = null, source: Source? = null, rule: RuleInfo? = null,
        ) = Node(
            id = "n", kind = kind, name = "n", state = state, type = TypeInfo("Int", Control.Number(integral = true)),
            written = written, writtenValue = written, declaredAt = declaredAt, source = source, rule = rule,
        )

        test("a written name is asked at its name, a rule at its head, an unwritten one goes to the model's location") {
            assertEquals(NodeNavigation.Declaration.AtName(10), NodeNavigation.declaration(nav(written = Range(10, 20), declaredAt = schema, source = Source(SourceKind.CONFIG))))
            val info = RuleInfo("javaLib", Range(33, 40), preset = "fast", target = RuleTarget(HeadKind.ROOT, "a.JavaLibrary"))
            assertEquals(NodeNavigation.Declaration.AtName(33), NodeNavigation.declaration(nav(kind = NodeKind.RULE, written = Range(25, 60), rule = info)))
            assertEquals(NodeNavigation.Declaration.At(schema), NodeNavigation.declaration(nav(state = NodeState.NOT_SET, declaredAt = schema)))
            val inherited = Source(SourceKind.USER_DEFAULT, layer = "settings", at = ruleAt)
            assertEquals(NodeNavigation.Declaration.At(schema), NodeNavigation.declaration(nav(state = NodeState.INHERITED, declaredAt = schema, source = inherited)))
            assertEquals(NodeNavigation.Declaration.At(ruleAt), NodeNavigation.declaration(nav(kind = NodeKind.ELEMENT, state = NodeState.INHERITED, source = inherited)))
            assertNull(NodeNavigation.declaration(nav(state = NodeState.NOT_SET)))
            assertEquals(schema, NodeNavigation.knownDeclaration(nav(written = Range(10, 20), declaredAt = schema)))
            assertEquals(ruleAt, NodeNavigation.knownDeclaration(nav(source = inherited)))
            assertNull(NodeNavigation.knownDeclaration(nav()))
        }
    }
})
