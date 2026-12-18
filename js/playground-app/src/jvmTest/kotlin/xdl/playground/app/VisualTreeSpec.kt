package xdl.playground.app

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditPlan
import xdl.editor.model.Node
import xdl.editor.model.TextEdit
import xdl.editor.presentation.ModelRows
import xdl.editor.presentation.NodeEdits
import xdl.playground.EditorModelResult
import xdl.playground.editorModel
import xdl.playground.planEdit

/**
 * The rules of the Visual pane, those of `:xdl-editor-presentation` and those of `VisualTree.kt`. A rule that reads a
 * model reads one that the facade of the page builds, and not nodes made by hand.
 */
class VisualTreeSpec : FunSpec({

    val schema = """
        type Level = Symbol where it in [:low, :high]
        type Version = Int where it in 8..25
        record Local {
          path: String
        }
        record Remote {
          url: String
        }
        type Source = Local | Remote | String
        trait Big
        trait Defaults {
          defaults: [default]?
        }
        root App with Big & Defaults {
          app {
            /// # Java version
            /// The release to compile for.
            version: Version = 17
            level: Level = :low
            name: String?
            debug: Bool = false
            source: Source?
            tags: [String]?
            env: [String: String]?
          }
        }
        extension Fast for Big {
          fast {
            delay: Int = 0
          }
        }
    """.trimIndent() + "\n"

    val config = """
        app {
          version 21
          defaults [app { name "demo" }]
          source "lib"
          tags ["a", "b"]
          env ["k": "v"]
        }
    """.trimIndent() + "\n"

    fun root(text: String = config): Node =
        editorModel(schema, text).shouldBeInstanceOf<EditorModelResult.Model>().model.root!!

    fun node(id: String, text: String = config): Node = ModelRows.find(root(text), id)!!

    fun expandedAll(r: Node) = ModelRows.expandableIds(r)

    test("rows follow the tree, a list ends in its add slot and the defaults slot comes last") {
        val r = root()
        val all = ModelRows.visible(r, expandedAll(r))
        all.first().depth shouldBe 0
        all.first { it.node.id == "tags[0]" }.depth shouldBe 2
        all.last().node.id shouldBe "defaults"
        val tagsAt = all.indexOfFirst { it.node.id == "tags" }
        all[tagsAt + 3].addSlot shouldBe true
        all[tagsAt + 3].key shouldBe "tags#add"
        val folded = ModelRows.visible(r, expandedAll(r) - "tags")
        folded.any { it.node.id == "tags[0]" } shouldBe false
        folded.first { it.node.id == "tags" }.expandable shouldBe true
        folded.any { it.node.id == "env[\"k\"]" } shouldBe true
    }

    test("titles, icons and source labels over a real model") {
        ModelRows.title(node("version")) shouldBe "Java version"
        ModelRows.title(node("level")) shouldBe "level"
        ModelRows.title(node("tags[1]")) shouldBe ModelRows.LIST_MARKER
        ModelRows.title(node("env[\"k\"]")) shouldBe "k"
        ModelRows.sourceLabel(node("version")) shouldBe null
        ModelRows.sourceLabel(node("level")) shouldBe "schema default"
        ModelRows.sourceIcon(node("level")) shouldBe "schema"
        ModelRows.sourceLabel(node("name")) shouldBe "playground default"
        ModelRows.kindIcon(node("fast")) shouldBe "extension"
        ModelRows.kindIcon(node("tags")) shouldBe "list"
        ModelRows.kindIcon(node("env")) shouldBe "map"
        ModelRows.docsLine(node("version"))?.text shouldBe "The release to compile for."
    }

    test("actions per state, with the moves an own list allows") {
        val r = root()
        val parents = ModelRows.parents(r)
        NodeEdits.actions(node("version")).map { it.op } shouldBe listOf("reset")
        NodeEdits.actions(node("name")).map { it.op } shouldBe listOf("override")
        NodeEdits.actions(node("tags[0]"), parents["tags[0]"]).map { it.label } shouldBe listOf("Move down", "Add after", "Remove")
        NodeEdits.actions(node("tags[1]"), parents["tags[1]"]).map { it.label } shouldBe listOf("Move up", "Add after", "Remove")
        NodeEdits.extensionToggle(node("fast")) shouldBe NodeEdits.Toggle(false, "activate")
        NodeEdits.extensionToggle(node("fast", config.replace("tags [", "fast {}\n  tags ["))) shouldBe
            NodeEdits.Toggle(true, "deactivate")
        NodeEdits.editable(node("debug")) shouldBe true
        NodeEdits.editable(node("source")) shouldBe false
        NodeEdits.branchSwitchable(node("source")) shouldBe true
        NodeEdits.scalarBranch(node("source")) shouldBe true
        NodeEdits.branchFieldText(node("source"), node("source").value) shouldBe "lib"
        NodeEdits.actions(node("tags", config.replace("  tags [\"a\", \"b\"]\n", ""))).map { it.op } shouldBe listOf("addElement")
    }

    test("tree keys and speed search map from the page's keys") {
        VisualKeys.treeKey("ArrowDown") shouldBe ModelRows.Key.DOWN
        VisualKeys.treeKey("End") shouldBe ModelRows.Key.END
        VisualKeys.treeKey("a") shouldBe null
        VisualKeys.search("", "v", shortcut = false) shouldBe "v"
        VisualKeys.search("v", "e", shortcut = false) shouldBe "ve"
        VisualKeys.search("v", "e", shortcut = true) shouldBe null
        VisualKeys.search("ve", "Backspace", shortcut = false) shouldBe "v"
        VisualKeys.search("", "Backspace", shortcut = false) shouldBe null
        VisualKeys.search("ve", "Escape", shortcut = false) shouldBe ""
        VisualKeys.search("", "Escape", shortcut = false) shouldBe null
        VisualKeys.search("", " ", shortcut = false) shouldBe null
        VisualKeys.search("a", " ", shortcut = false) shouldBe "a "
        VisualKeys.search("", "Enter", shortcut = false) shouldBe null
    }

    test("the name column fits the widest name with its indent, icon and bullet; a row with no name does not size it") {
        val measure = { s: String -> s.length * 10.0 }
        VisualLayout.cellWidth(ModelRows.NameCell("tags", 1, kindIcon = true), measure) shouldBe (8 + 16 + 12 + 6 + 40 + 6 + 16 + 8 + 4).toDouble()
        VisualLayout.cellWidth(ModelRows.NameCell("k", 2, kindIcon = false, bullet = true), measure) shouldBe (8 + 32 + 12 + 6 + 24 + 6 + 10 + 8 + 4).toDouble()
        VisualLayout.cellWidth(ModelRows.NameCell(null, 2, kindIcon = false), measure) shouldBe (8 + 32 + 12 + 6 + 24 + 8).toDouble()
        VisualLayout.widest(ModelRows.nameCells(root()), measure)!! shouldBe
            ModelRows.nameCells(root()).filter { it.text != null }.maxOf { VisualLayout.cellWidth(it, measure) }
        VisualLayout.widest(emptyList(), measure) shouldBe null
    }

    test("an edit flashes what it changed") {
        val plan = planEdit(schema, config, EditOp(EditOpKind.SET, "version", literal = "11")).shouldBeInstanceOf<EditPlan.Planned>()
        val span = coveringReplacement(config, plan.edits)!!
        val after = config.substring(0, span.start) + span.text + config.substring(span.end)
        ModelRows.changedIds(root(), root(after)) shouldBe setOf("version")
    }

    test("a plan's edits fold into one replacement that yields the planned text") {
        val text = "abcdef"
        val edits = listOf(TextEdit(1, 2, "X"), TextEdit(4, 4, "YY"))
        val span = coveringReplacement(text, edits)!!
        span shouldBe SpanReplacement(1, 4, "XcdYY")
        (text.substring(0, span.start) + span.text + text.substring(span.end)) shouldBe "aXcdYYef"
        coveringReplacement(text, emptyList()) shouldBe null
    }

    test("the caret goes to the first text a plan wrote") {
        writtenAfter(listOf(TextEdit(12, 12, "port 8080\n"))) shouldBe (12 until 21)
        // A property on a line of its own, inserted as a newline and its indent at the end of the line before it.
        writtenAfter(listOf(TextEdit(12, 12, "\n  port 8080"))) shouldBe (15 until 24)
        // A blank edit before an edit with text.
        writtenAfter(listOf(TextEdit(12, 12, "\n"), TextEdit(20, 20, "x"))) shouldBe (21 until 22)
        // A replacement before an insertion in the text, given after it in the list.
        writtenAfter(listOf(TextEdit(30, 30, "x"), TextEdit(4, 9, "name"))) shouldBe (4 until 8)
        // A deletion before the written text.
        writtenAfter(listOf(TextEdit(5, 10, ""), TextEdit(20, 20, "y 1"))) shouldBe (15 until 18)
        // A plan that only deletes.
        writtenAfter(listOf(TextEdit(5, 10, ""), TextEdit(20, 22, ""))) shouldBe (5 until 5)
        writtenAfter(emptyList()) shouldBe null
    }

    test("a planned set, applied as one replacement, changes only the value") {
        val plan = planEdit(schema, config, EditOp(EditOpKind.SET, "version", literal = "11"))
            .shouldBeInstanceOf<EditPlan.Planned>()
        val span = coveringReplacement(config, plan.edits)!!
        val after = config.substring(0, span.start) + span.text + config.substring(span.end)
        after shouldBe config.replace("version 21", "version 11")
    }

    test("every action a row offers plans: none is shown only to be refused") {
        val inheriting = """
            record Res {
              cpu: Int = 1
              mem: Int?
            }
            record Local {
              path: String
            }
            type Source = Local | Int
            type Place = Res | String
            trait Defaults {
              defaults: [default]?
            }
            root App with Defaults {
              app {
                port: Int = 8080
                res: Res?
                source: Source?
                place: Place?
                tags: [String]?
                env: [String: String]?
                deps: [String: Res]?
              }
            }
        """.trimIndent() + "\n"
        val text = """
            app {
              defaults [app {
                port 9090
                res { cpu 2 }
                source { path "p" }
                place "here"
                tags ["p"]
                env ["k": "v"]
                deps ["a": { cpu 3 }]
              }]
              tags ["own"]
            }
        """.trimIndent() + "\n"
        val r = editorModel(inheriting, text).shouldBeInstanceOf<EditorModelResult.Model>().model.root!!
        val parents = ModelRows.parents(r)
        val refused = buildList {
            fun walk(n: Node) {
                if (ModelRows.isRuleSlot(n)) return
                val parent = parents[n.id]
                val offered = NodeEdits.actions(n, parent).map { it to NodeEdits.actionTarget(n, parent, it) } +
                    listOfNotNull(NodeEdits.extensionToggle(n)?.op?.let { NodeEdits.Action(it, it) to n })
                for ((action, target) in offered) {
                    // The user types the key of an entry before the client sends the op.
                    if (action.op == "addEntry") continue
                    val kind = EditOpKind.ofWire(action.op) ?: continue
                    val plan = planEdit(inheriting, text, EditOp(kind, target.id, index = action.index))
                    if (plan is EditPlan.Refused) add("${action.op} on '${n.id}': ${plan.reason}")
                }
                n.children.forEach(::walk)
            }
            walk(r)
        }
        refused shouldBe emptyList()
        // The sweep above plans each of these. `res`, `source` and `deps["a"]` are inherited record values.
        NodeEdits.actions(ModelRows.find(r, "res")!!).map { it.op } shouldBe listOf("override")
        NodeEdits.actions(ModelRows.find(r, "source")!!).map { it.op } shouldBe listOf("override")
        NodeEdits.actions(ModelRows.find(r, "deps[\"a\"]")!!, ModelRows.find(r, "deps")).map { it.op } shouldBe listOf("override", "removeElement")
        NodeEdits.actions(ModelRows.find(r, "res.cpu")!!).map { it.op } shouldBe listOf("override")
        NodeEdits.actions(ModelRows.find(r, "place")!!).map { it.op } shouldBe listOf("override")
    }

    test("a plan that drops or adds asks first, naming both") {
        confirmText("Switch place to Coords", listOf("street"), listOf("lat", "lon")) shouldBe
            "Switch place to Coords removes: street; needs values for: lat, lon. Continue?"
        confirmText("Switch to Library", listOf("port"), emptyList()) shouldBe "Switch to Library removes: port. Continue?"
        confirmText("Switch size to Area", emptyList(), listOf("radius")) shouldBe null
        removedNames(listOf("port", "main"), listOf("Port", "Main class"), listOf("port")) shouldBe listOf("Port (incompatible type)", "Main class")
        confirmText("Set port", emptyList(), emptyList()) shouldBe null
    }
})
