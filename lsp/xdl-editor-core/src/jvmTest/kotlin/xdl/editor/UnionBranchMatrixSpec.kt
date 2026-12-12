package xdl.editor

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.editor.EditSession.Companion.op
import xdl.editor.model.ContainerShape
import xdl.editor.model.Control
import xdl.editor.model.EditOp
import xdl.editor.model.NodeState

/**
 * Each kind of union branch switched to each other kind and back, at each position of a value
 * (`docs/specs/visual-editor-edits.md` §6.2, §7 and §8.3a). The scalar kinds are a refined `Int`, a `Float`, a
 * `String`, a `Symbol` set and a `Bool`. The other kinds are a record with defaults, a record with a required
 * property, a record of another package, a list and a map. The positions are a property, a list element, a map
 * entry and an item of a rule payload. [EditSequenceSpec] switches a few branches, and this spec switches all of
 * them.
 */
class UnionBranchMatrixSpec : FunSpec({

    val lib = """
        package lib

        record Rec {
          v: Int = 1
        }
    """.trimIndent()

    val schema = """
        import lib

        type Port = Int where it in 8..25
        type Sym = Symbol where it in [:a, :b]

        record Res {
          cpu: Int = 1
        }

        record Need {
          path: String
        }

        record Big {
          n: Int = 1
        }

        record Small {
          n: Int = 1
        }

        type Wide = Port | Float | String | Sym | Bool | Res | Need | lib.Rec | [Int] | [String: Int]
        type Twin = Big | Small

        root App {
          app {
            w: Wide?
            ws: [Wide]?
            wm: [String: Wide]?
            twin: Twin?
            defaults: [default]?
          }
        }
    """.trimIndent()

    /** The literal of each branch that a client sends with a switch, or null when the planner writes the scaffold. */
    val literals = mapOf(
        "Port" to "9", "Float" to "1.5", "String" to "\"s\"", "Sym" to ":b", "Bool" to "true",
        "Res" to null, "Need" to null, "Rec" to null, "[]" to null, "[:]" to null,
    )
    val branches = literals.keys.toList()

    fun session() = EditSession(listOf("lib.xdls" to lib, "app.xdls" to schema), "app {}\n")

    /**
     * Fails the test unless the node [id] holds a value of [branch]: a scalar's literal, a record's block, or an
     * empty container.
     */
    fun EditSession.check(id: String, branch: String) {
        val n = node(id).shouldNotBeNull()
        val payloadItem = "{" in id
        withClue("$id after switching to $branch:\n$text") {
            n.branch shouldBe branch
            when (branch) {
                "[]", "[:]" -> {
                    // See `docs/specs/visual-editor-model.md` §6 for a payload item in a container branch.
                    n.container shouldBe if (payloadItem) null else ContainerShape.VALUE
                    n.children shouldBe emptyList()
                }
                "Need" -> {
                    // See `docs/specs/visual-editor-edits.md` §6.2, "Branch switch and reuse", for the required
                    // property.
                    n.state shouldBe NodeState.SET_HERE
                    // See `docs/specs/visual-editor-model.md` §8.3 for a leaf of a payload item.
                    node("$id.path")!!.state shouldBe if (payloadItem) NodeState.NOT_SET else NodeState.MISSING
                    if (!payloadItem) n.diagnostics.first() shouldContain "missing required property 'path'"
                }
                "Res", "Rec" -> n.state shouldBe NodeState.SET_HERE
                else -> {
                    n.state shouldBe NodeState.SET_HERE
                    n.value shouldBe literals.getValue(branch)
                }
            }
        }
    }

    /** A position of a value: the op that first writes a value of a branch there, and the id of the node it writes. */
    class Position(val name: String, val first: (String) -> EditOp, val id: String) {
        val inRule: Boolean get() = id.startsWith("defaults")
    }

    val positions = listOf(
        Position("a property", { b -> op("switchBranch", "w", branch = b, literal = literals[b]) }, "w"),
        Position("a list element", { b -> op("addElement", "ws", branch = b, literal = literals[b]) }, "ws[0]"),
        Position("a map entry", { b -> op("addEntry", "wm", key = "\"k\"", branch = b, literal = literals[b]) }, "wm[\"k\"]"),
        Position("a rule-payload item", { b -> op("addElement", "defaults[0].ws", branch = b, literal = literals[b]) }, "defaults[0].ws{0}[0]"),
    )

    for (pos in positions) {
        context(pos.name) {
            for (from in branches) {
                test("from $from to every other branch and back") {
                    for (to in branches) {
                        if (to == from) continue
                        val s = session()
                        if (pos.inRule) s.apply(op("addRule", "defaults", head = "app"))
                        s.apply(pos.first(from))
                        s.check(pos.id, from)
                        s.refused(op("switchBranch", pos.id, branch = from)) shouldContain "is already $from"
                        s.apply(op("switchBranch", pos.id, branch = to, literal = literals[to]))
                        s.check(pos.id, to)
                        s.apply(op("switchBranch", pos.id, branch = from, literal = literals[from]))
                        s.check(pos.id, from)
                    }
                }
            }

            test("a branch the union lacks, and a literal of another branch, are refused") {
                val s = session()
                if (pos.inRule) s.apply(op("addRule", "defaults", head = "app"))
                s.apply(pos.first("Bool"))
                s.refused(op("switchBranch", pos.id, branch = "Int")) shouldContain "has no branch 'Int'"
                s.refused(op("switchBranch", pos.id, branch = "Float", literal = "\"x\"")) shouldContain "is String, not Float"
                s.refused(op("switchBranch", pos.id, branch = "Port", literal = "99")) shouldContain "Port"
            }
        }
    }

    context("what a switch keeps") {
        test("two records with the same keys: the value is kept and the head spells the branch") {
            val s = session()
            s.apply(op("set", "twin", literal = "{ n 2 }"))
            s.text shouldBe "app {\n  twin { n 2 }\n}\n"
            s.node("twin")!!.state shouldBe NodeState.INVALID
            s.node("twin")!!.diagnostics.first() shouldContain "ambiguous"
            s.node("twin")!!.branch shouldBe null
            // A switch from the ambiguous value. What it should keep is an open question of
            // `docs/specs/visual-editor-edits.md` §6.2, "Branch switch and reuse".
            val pick = s.apply(op("switchBranch", "twin", branch = "Small"))
            pick.dropped shouldBe listOf("n")
            s.text shouldBe "app {\n  twin Small {}\n}\n"
            s.apply(op("set", "twin.n", literal = "2"))
            s.text shouldBe "app {\n  twin Small {\n    n 2\n  }\n}\n"
            // The value resolves now, to `Small`. The kept block of one item is on one line, and its shape is an open
            // question of `docs/specs/visual-editor-edits.md` §6.2, "Branch switch and reuse".
            val plan = s.apply(op("switchBranch", "twin", branch = "Big"))
            plan.dropped shouldBe null
            s.text shouldBe "app {\n  twin Big { n 2 }\n}\n"
        }

        test("a record from another package is spelled by its simple name, and keeps nothing across records") {
            val s = session()
            s.apply(op("switchBranch", "w", branch = "Rec"))
            s.text shouldBe "app {\n  w Rec {}\n}\n"
            s.apply(op("set", "w.v", literal = "5"))
            val plan = s.apply(op("switchBranch", "w", branch = "Res"))
            plan.dropped shouldBe listOf("v")
            s.text shouldBe "app {\n  w Res {}\n}\n"
        }

        test("a scalar's number and text carry across the branches that take them, and nothing else does") {
            val s = session()
            s.apply(op("set", "w", literal = "9"))
            s.node("w")!!.branch shouldBe "Port"
            s.apply(op("switchBranch", "w", branch = "Float"))
            s.node("w")!!.value shouldBe "9.0"
            s.apply(op("switchBranch", "w", branch = "Port"))
            s.node("w")!!.value shouldBe "9"
            // 9 is not a member of the `Symbol` set and not a `Bool` (`docs/specs/visual-editor-edits.md` §6.2,
            // "Branch switch and reuse").
            s.apply(op("switchBranch", "w", branch = "Sym"))
            s.node("w")!!.value shouldBe ":a"
            s.apply(op("switchBranch", "w", branch = "String"))
            s.node("w")!!.value shouldBe "\"a\""
            s.apply(op("switchBranch", "w", branch = "Bool"))
            s.node("w")!!.value shouldBe "false"
            // `Port` rejects the starting value 0.
            s.refused(op("switchBranch", "w", branch = "Port")) shouldBe "'w' needs a value for its Port branch; send a literal"
            s.apply(op("switchBranch", "w", branch = "Port", literal = "8"))
            s.node("w")!!.value shouldBe "8"
        }

        test("a property's switch to a record branch writes the scaffold and not the literal sent, unlike the payload item's") {
            val s = session()
            s.apply(op("set", "w", literal = "9"))
            s.apply(op("switchBranch", "w", branch = "Need", literal = "Need { path \"p\" }"))
            // The planner validates the literal and does not write it; see the second `TODO` of
            // `EditPlanner.switchBranch`. See `docs/specs/visual-editor-edits.md` §6.2 and §8.3a for the literal of a
            // switch.
            s.text shouldBe "app {\n  w Need {}\n}\n"
            s.node("w.path")!!.state shouldBe NodeState.MISSING
        }

        test("a union-typed element switched to a list branch takes the container ops") {
            val s = session()
            s.apply(op("addElement", "ws", branch = "[]"))
            s.apply(op("addElement", "ws[0]", literal = "1"))
            s.text shouldBe "app {\n  ws [[1]]\n}\n"
            s.node("ws[0]")!!.type.control.let { (it as Control.Union).branches.first { b -> b.label == "[]" }.control } shouldBe Control.ListOf(Control.Number(integral = true))
            s.apply(op("switchBranch", "ws[0]", branch = "[:]"))
            s.text shouldBe "app {\n  ws [[:]]\n}\n"
            s.apply(op("addEntry", "ws[0]", key = "\"a\"", literal = "2"))
            s.text shouldBe "app {\n  ws [[a: 2]]\n}\n"
        }
    }
})
