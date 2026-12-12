package xdl.playground.app

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.editor.model.Control
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditPlan
import xdl.editor.model.Node
import xdl.editor.presentation.ModelRows
import xdl.playground.EditorModelResult
import xdl.playground.editorModel
import xdl.playground.planEdit

/**
 * How the Visual pane adds, switches and focuses values (`docs/specs/visual-editor-ux.md` §6), over the models and the
 * plans of the facade that the page calls.
 */
class VisualItemsSpec : FunSpec({

    val schema = """
        record Local {
          path: String
        }
        type Source = Local | String | Int
        root App {
          app {
            tags: [String]?
            ports: [Int]?
            sources: [Source]?
            env: [String: String]?
            hosts: [String: Source]?
            source: Source?
            count: Int?
          }
        }
    """.trimIndent() + "\n"

    val config = """
        app {
          tags ["a", "b"]
          sources ["x"]
          env ["k": "v"]
          hosts [:]
          source "lib"
        }
    """.trimIndent() + "\n"

    fun root(text: String = config): Node =
        editorModel(schema, text).shouldBeInstanceOf<EditorModelResult.Model>().model.root!!

    fun applied(text: String, plan: EditPlan.Planned): String {
        val span = coveringReplacement(text, plan.edits)!!
        return text.substring(0, span.start) + span.text + text.substring(span.end)
    }

    fun plan(op: EditOp, text: String = config) = planEdit(schema, text, op).shouldBeInstanceOf<EditPlan.Planned>()

    test("a new list element is written at once, its starting value in a field to replace") {
        // The `+` at the end and "Add after" on the first element, with no literal.
        val atEnd = plan(EditOp(EditOpKind.ADD_ELEMENT, "tags"))
        val after = root(applied(config, atEnd))
        val added = ModelRows.find(after, atEnd.select!!)!!
        added.value shouldBe "\"\""
        valueFieldRole(added) shouldBe "value"
        val inMiddle = plan(EditOp(EditOpKind.ADD_ELEMENT, "tags", index = 0))
        ModelRows.find(root(applied(config, inMiddle)), inMiddle.select!!)!!.value shouldBe "\"\""
        // "Add element" on an empty list, of a type with a zero.
        val port = plan(EditOp(EditOpKind.ADD_ELEMENT, "ports"))
        ModelRows.find(root(applied(config, port)), port.select!!)!!.value shouldBe "0"
    }

    test("a union list's element is written once its branch is picked, a scalar one focused in its literal") {
        planEdit(schema, config, EditOp(EditOpKind.ADD_ELEMENT, "sources")).shouldBeInstanceOf<EditPlan.Refused>()
        val scalar = plan(EditOp(EditOpKind.ADD_ELEMENT, "sources", branch = "Int"))
        valueFieldRole(ModelRows.find(root(applied(config, scalar)), scalar.select!!)!!) shouldBe "literal"
        // A record element, which has no field; see `FocusRequest`.
        val record = plan(EditOp(EditOpKind.ADD_ELEMENT, "sources", branch = "Local"))
        valueFieldRole(ModelRows.find(root(applied(config, record)), record.select!!)!!).shouldBeNull()
        FocusRequest(record.select!!, FocusRequest.VALUE_ROLES, selectText = true).keys shouldBe
            listOf("${record.select}|value", "${record.select}|literal")
    }

    test("a branch switch between scalars applies at once and drops nothing to confirm") {
        val switch = plan(EditOp(EditOpKind.SWITCH_BRANCH, "source", branch = "Int"))
        switch.dropped.orEmpty().shouldBeEmpty()
        confirmText(switch.label, switch.dropped.orEmpty(), switch.added.orEmpty()).shouldBeNull()
        valueFieldRole(ModelRows.find(root(applied(config, switch)), "source")!!) shouldBe "literal"
    }

    test("a new entry waits for its key, then is written with the value's starting value") {
        val entries = NewEntries()
        entries.start("env")
        val string = Control.Text(symbol = false)
        entries.current.shouldNotBeNull().key.shouldBeNull()
        val op = entries.enter(string, liveEntries = 1) { it.copy(key = "\"A\"", keyText = "A") }.shouldNotBeNull()
        op shouldBe EditOp(EditOpKind.ADD_ENTRY, "env", key = "\"A\"")
        entries.current!!.sent shouldBe true
        val written = applied(config, plan(op))
        written.contains("A: \"\"") shouldBe true
        // The count of entries before the map holds the entry, then the count of the written map.
        entries.settle(1)
        entries.current.shouldNotBeNull()
        entries.settle(NewEntryRows.liveEntries(root(written), "env"))
        entries.current.shouldBeNull()
    }

    test("a union-valued entry takes its branch and key in either order") {
        val union = (ModelRows.find(root(), "hosts")!!.type.control as Control.MapOf).value
        val entries = NewEntries()
        entries.start("hosts")
        entries.enter(union, 0) { it.copy(branch = "Local") }.shouldBeNull()
        entries.current!!.sent shouldBe false
        val op = entries.enter(union, 0) { it.copy(key = "\"web\"", keyText = "web") }.shouldNotBeNull()
        op shouldBe EditOp(EditOpKind.ADD_ENTRY, "hosts", key = "\"web\"", branch = "Local")
        plan(op)
        // Key first, then the branch.
        entries.start("hosts")
        entries.enter(union, 0) { it.copy(key = "\"db\"", keyText = "db") }.shouldBeNull()
        entries.enter(union, 0) { it.copy(branch = "Int") }!!.branch shouldBe "Int"
    }

    test("a preset is named on its own row once its head is picked, then written") {
        val sample = editorModel(SCHEMA_SAMPLE, CONFIG_SAMPLE).shouldBeInstanceOf<EditorModelResult.Model>().model.root!!
        val presets = ModelRows.find(sample, "presets")!!
        ModelRows.isRuleSlot(presets) shouldBe true
        val head = presets.heads.first { it.spelling == "hotReload" }.spelling
        val entries = NewEntries()
        entries.start("presets", head)
        val op = entries.enter((presets.type.control as Control.MapOf).value, 1) { it.copy(key = "\"slow\"", keyText = "slow") }.shouldNotBeNull()
        op shouldBe EditOp(EditOpKind.ADD_PRESET, "presets", key = "\"slow\"", head = "hotReload")
        val planned = planEdit(SCHEMA_SAMPLE, CONFIG_SAMPLE, op).shouldBeInstanceOf<EditPlan.Planned>()
        applied(CONFIG_SAMPLE, planned).contains("slow: hotReload {}") shouldBe true
    }

    test("a refused entry is the user's again, with what they entered; only a discard drops it") {
        val entries = NewEntries()
        entries.start("env")
        entries.enter(Control.Text(symbol = false), 1) { it.copy(key = "\"k\"", keyText = "k") }.shouldNotBeNull()
        planEdit(schema, config, EditOp(EditOpKind.ADD_ENTRY, "env", key = "\"k\"")).shouldBeInstanceOf<EditPlan.Refused>()
        entries.refused()
        entries.current!!.sent shouldBe false
        entries.current!!.keyText shouldBe "k"
        entries.close()
        entries.current.shouldBeNull()
        // A map that is gone.
        entries.start("gone")
        entries.settle(null)
        entries.current.shouldBeNull()
    }

    test("the new entry's row goes after the map's entries, or right under an empty map") {
        val r = root()
        val rows = ModelRows.visible(r, ModelRows.expandableIds(r))
        val env = NewEntryRows.position(rows, "env")!!
        rows[env].addSlot shouldBe true
        rows[env].node.id shouldBe "env"
        val hosts = NewEntryRows.position(rows, "hosts")!!
        rows[hosts - 1].node.id shouldBe "hosts"
        NewEntryRows.position(rows, "nothing").shouldBeNull()
        NewEntryRows.position(ModelRows.visible(r, emptySet()), "env").shouldBeNull()
    }

    test("an error shows once, on its deepest row or its nearest visible ancestor") {
        val bad = config.replace("sources [\"x\"]", "sources [Local { path 1 }]")
        val r = root(bad)
        val path = ModelRows.find(r, "sources")!!.children.single().children.single { it.name == "path" }
        val error = path.diagnostics.single()
        // The diagnostics of each ancestor hold it too, and only the property shows it.
        ModelRows.find(r, "sources")!!.diagnostics shouldBe listOf(error)
        val open = ModelRows.visible(r, ModelRows.expandableIds(r)).mapTo(HashSet()) { it.node.id }
        errorRows(r, open) shouldBe mapOf(path.id to listOf(error))
        val closed = ModelRows.visible(r, ModelRows.expandableIds(r) - "sources").mapTo(HashSet()) { it.node.id }
        errorRows(r, closed) shouldBe mapOf("sources" to listOf(error))
    }

    test("a field follows the file unless its draft is the user's") {
        // `tags[1]` takes the value of the element that an insert moves into its row, then holds typing.
        val drafts = FieldDrafts()
        drafts.record("tags[1]", "a").text shouldBe "a"
        drafts.record("tags[1]", "b").text shouldBe "b"
        drafts.typed("tags[1]", "bc")
        drafts.record("tags[1]", "c").text shouldBe "bc"
    }
})
