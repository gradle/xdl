package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.editor.EditSession.Companion.op
import xdl.editor.model.NodeState
import xdl.editor.model.Plane
import xdl.editor.model.SourceKind

/**
 * The edits of a container that several layers compose (`docs/specs/visual-editor-edits.md` §7), and the model
 * that they leave (`docs/specs/visual-editor-model.md` §6). The tests cross the layers with the order of the edits.
 * The `settings` host contributes to each container at the `settings` layer, and restricts `locked` and
 * `lockedMap`. Its preset `tagged` contributes an element of `tags`.
 */
class EditLayersSpec : FunSpec({

    val schema = """
        record Res {
          cpu: Int = 1
          memory: Int = 512
        }

        root Host {
          host {
            defaults: [default]?
            presets: [String: default]?
          }
        }

        root App {
          app {
            tags: [String]?
            ports: [Int]?
            env: [String: String]?
            pools: [String: Res]?
            locked: [String]?
            lockedMap: [String: Int]?
          }
        }
    """.trimIndent()

    val settings = Triple("settings.xdl", "settings", """
        host {
          defaults [
            app {
              tags { append ["p", "q"] }
              ports { append [1, 1] }
              env { put [A: "1"] }
              pools { put [main: { memory 1024 }] }
              locked { append ["a"], restrict ["a"] }
              lockedMap { put [k: 1], restrict [:] }
            }
          ]
          presets [
            tagged: app { tags { append ["t"] } }
          ]
        }
    """.trimIndent() + "\n")

    fun session(config: String) = EditSession(listOf("app.xdls" to schema), config, listOf(settings))

    fun EditSession.values(id: String) = node(id)!!.children.filter { it.state != NodeState.REMOVED }.map { it.value }
    fun EditSession.removedIds(id: String) = node(id)!!.children.filter { it.state == NodeState.REMOVED }.map { it.id }

    context("an element from settings, one from a preset, one own") {
        val start = "tagged {\n  tags { append [\"mine\"] }\n}\n"

        test("the fold shows them in layer order with their sources and planes") {
            val s = session(start)
            val tags = s.node("tags")!!
            tags.source!!.kind shouldBe SourceKind.COMPOSED
            tags.children.map { it.value } shouldContainExactly listOf("\"p\"", "\"q\"", "\"t\"", "\"mine\"")
            tags.children.map { it.source!!.kind } shouldContainExactly listOf(SourceKind.USER_DEFAULT, SourceKind.USER_DEFAULT, SourceKind.PRESET, SourceKind.CONFIG)
            tags.children.map { it.state } shouldContainExactly listOf(NodeState.INHERITED, NodeState.INHERITED, NodeState.INHERITED, NodeState.SET_HERE)
            tags.children.map { it.plane } shouldContainExactly List(4) { Plane.APPEND }
            tags.children.map { it.removable } shouldContainExactly List(4) { true }
        }

        test("the inherited ones removed in both orders, then restored in both orders, come back to the same fold") {
            for (order in listOf(listOf("\"p\"", "\"t\""), listOf("\"t\"", "\"p\""))) {
                val s = session(start)
                for (v in order) {
                    val id = s.node("tags")!!.children.first { it.value == v && it.state != NodeState.REMOVED }.id
                    // See `EditPlanner.afterRemove` for the node that a removal selects.
                    s.apply(op("removeElement", id)).select shouldBe id
                }
                s.values("tags") shouldContainExactly listOf("\"q\"", "\"mine\"")
                s.text shouldContain "remove [${order.joinToString(", ")}]"
                for (restoreOrder in listOf(order, order.reversed())) {
                    val t = s.at(s.text)
                    for (v in restoreOrder) {
                        val id = t.node("tags")!!.children.first { it.value == v && it.state == NodeState.REMOVED }.id
                        t.apply(op("restoreElement", id)).select shouldBe "tags"
                    }
                    t.values("tags") shouldContainExactly listOf("\"p\"", "\"q\"", "\"t\"", "\"mine\"")
                    t.text shouldBe start
                }
            }
        }

        test("the own element moves only among own elements; the inherited ones keep their fold position") {
            val s = session(start)
            s.refused(op("moveElement", "tags[3]", index = 0)) shouldContain "can move only among this document's append elements"
            s.refused(op("moveElement", "tags[2]", index = 3)) shouldContain "'tags[2]' is inherited; only this document's elements move"
            s.apply(op("addElement", "tags", literal = "\"two\"")).select shouldBe "tags[4]"
            s.apply(op("moveElement", "tags[4]", index = 3)).select shouldBe "tags[3]"
            s.values("tags") shouldContainExactly listOf("\"p\"", "\"q\"", "\"t\"", "\"two\"", "\"mine\"")
            s.text shouldContain "append [\"two\", \"mine\"]"
            // `tags[0]` is an inherited element (`docs/specs/visual-editor-edits.md` §7.3,
            // "Adding an element after another").
            s.apply(op("addElement", "tags", index = 0, literal = "\"first\"")).select shouldBe "tags[3]"
            s.node("tags[3]")!!.plane shouldBe Plane.APPEND
            s.text shouldContain "append [\"first\", \"two\", \"mine\"]"
            s.apply(op("addElement", "tags", at = "start", literal = "\"zero\"")).select shouldBe "tags[0]"
            s.node("tags[0]")!!.plane shouldBe Plane.PREPEND
            s.text shouldContain "prepend [\"zero\"]"
        }

        test("own takes the whole fold as this document's seed; reset gives the layers back") {
            val s = session(start)
            s.apply(op("own", "tags"))
            s.text shouldContain "reset [\"p\", \"q\", \"t\", \"mine\"]"
            s.node("tags")!!.children.map { it.state }.distinct() shouldContainExactly listOf(NodeState.SET_HERE)
            s.node("tags")!!.source!!.kind shouldBe SourceKind.CONFIG
            s.apply(op("moveElement", "tags[0]", index = 3))
            s.values("tags") shouldContainExactly listOf("\"q\"", "\"t\"", "\"mine\"", "\"p\"")
            s.apply(op("reset", "tags"))
            s.values("tags") shouldContainExactly listOf("\"p\"", "\"q\"", "\"t\"")
        }

        test("a removed inherited element survives an own element's removal and the own list emptied") {
            val s = session(start)
            s.apply(op("removeElement", "tags[0]"))
            s.apply(op("removeElement", "tags[2]"))
            s.text shouldBe "tagged {\n  tags { remove [\"p\"] }\n}\n"
            s.values("tags") shouldContainExactly listOf("\"q\"", "\"t\"")
            s.removedIds("tags") shouldContainExactly listOf("tags[removed:0]")
        }
    }

    context("map keys across layers") {
        test("a key renamed onto an inherited one, an inherited key added again, an own key overriding one renamed") {
            val s = session("app {\n  env { put [B: \"2\"] }\n}\n")
            s.refused(op("renameKey", "env[\"B\"]", key = "\"A\"")) shouldContain "already has the key \"A\""
            s.refused(op("addEntry", "env", key = "\"A\"", literal = "\"9\"")) shouldContain "already has the key \"A\"; set it instead"
            s.apply(op("set", "env[\"A\"]", literal = "\"9\""))
            s.text shouldBe "app {\n  env { put [B: \"2\", \"A\": \"9\"] }\n}\n"
            s.refused(op("renameKey", "env[\"A\"]", key = "\"C\"")) shouldContain "overrides an inherited entry"
            s.refused(op("renameKey", "env[\"B\"]", key = "\"B\"")) shouldContain "already under the key \"B\""
            s.apply(op("reset", "env[\"A\"]"))
            s.node("env[\"A\"]")!!.state shouldBe NodeState.INHERITED
            s.refused(op("reset", "env[\"B\"]")) shouldContain "has no inherited value to go back to; remove it instead"
        }

        test("a removed inherited key cannot be added again or renamed onto, only restored") {
            val s = session("app {}\n")
            s.apply(op("removeElement", "env[\"A\"]"))
            s.text shouldBe "app {\n  env { remove [\"A\"] }\n}\n"
            s.refused(op("addEntry", "env", key = "\"A\"")) shouldBe "the key \"A\" of 'env' is removed; restore it instead"
            s.apply(op("addEntry", "env", key = "\"B\"", literal = "\"2\""))
            s.refused(op("renameKey", "env[\"B\"]", key = "\"A\"")) shouldBe "'env' already has a removed entry under the key \"A\"; restore it instead"
            s.apply(op("restoreElement", "env[removed:\"A\"]"))
            s.text shouldBe "app {\n  env { put [B: \"2\"] }\n}\n"
        }

        test("an inherited record entry's leaf written through, then the entry removed and restored") {
            val s = session("app {}\n")
            s.node("pools[\"main\"].memory")!!.value shouldBe "1024"
            s.apply(op("set", "pools[\"main\"].cpu", literal = "4"))
            s.text shouldBe "app {\n  pools { put [\"main\": { cpu 4 }] }\n}\n"
            // The record of this entry merges the `memory` leaf of the settings default. Its source is an open
            // question of `docs/specs/visual-editor-model.md` §3. `editor-scenarios/containers.yaml` asserts `CONFIG`
            // too.
            s.node("pools[\"main\"]")!!.source!!.kind shouldBe SourceKind.CONFIG
            s.node("pools[\"main\"].memory")!!.value shouldBe "1024"
            s.node("pools[\"main\"].memory")!!.state shouldBe NodeState.INHERITED
            s.node("pools")!!.source!!.kind shouldBe SourceKind.COMPOSED
            // The entry of this document overrides an inherited one (`docs/specs/visual-editor-edits.md` §7.3,
            // "Removing").
            s.apply(op("removeElement", "pools[\"main\"]"))
            s.text shouldBe "app {\n  pools { remove [\"main\"] }\n}\n"
            s.apply(op("restoreElement", "pools[removed:\"main\"]"))
            s.text shouldBe "app {\n}\n"
            s.node("pools[\"main\"].memory")!!.value shouldBe "1024"
        }
    }

    context("twins and restrictions") {
        test("two identical inherited elements: neither is removable, and a remove is refused naming the twin") {
            val s = session("app {}\n")
            s.node("ports")!!.children.map { it.removable } shouldContainExactly listOf(false, false)
            s.refused(op("removeElement", "ports[0]")) shouldContain "'ports[0]' has the same value as 'ports[1]'; a remove drops both"
            // An element of this document with the value of the twins (`docs/specs/visual-editor-edits.md` §7.1).
            s.apply(op("addElement", "ports", literal = "1"))
            s.node("ports[2]")!!.removable shouldBe true
            s.apply(op("removeElement", "ports[2]"))
            s.values("ports") shouldContainExactly listOf("1", "1")
        }

        test("a restricted list refuses every container op, each naming the restriction") {
            val s = session("app {}\n")
            s.node("locked")!!.restriction.shouldNotBeNull()
            // One `"a"` is the seed that `restrict ["a"]` sets, and the other is the appended one
            // (`docs/specs/composable-defaults-spec.md` §0).
            s.node("locked")!!.children.map { it.value } shouldContainExactly listOf("\"a\"", "\"a\"")
            val reason = "'locked' is restricted by the settings default in settings.xdl: what this document adds to it is clipped; change the restriction there"
            for (o in listOf(
                op("addElement", "locked", literal = "\"b\""),
                op("addElement", "locked", literal = "\"b\"", at = "start"),
                op("addElement", "locked", literal = "\"b\"", index = 0),
                op("removeElement", "locked[0]"),
                op("own", "locked"),
            )) s.refused(o) shouldBe reason
            // The move of an inherited element, refused for being inherited. Its reason is an open question of
            // `docs/specs/visual-editor-edits.md` §8.3.
            s.refused(op("moveElement", "locked[0]", index = 1)) shouldBe "'locked[0]' is inherited; only this document's elements move"
            // A literal written in this document under the restriction.
            val t = session("app {\n  locked [\"b\"]\n}\n")
            t.node("locked")!!.restriction.shouldNotBeNull()
            t.refused(op("removeElement", "locked[0]")) shouldContain "restricted by the settings default"
            t.refused(op("addElement", "locked", literal = "\"c\"")) shouldContain "restricted by the settings default"
        }

        test("a restricted map refuses adding, setting and removing entries") {
            val s = session("app {}\n")
            s.node("lockedMap")!!.restriction.shouldNotBeNull()
            s.refused(op("addEntry", "lockedMap", key = "\"z\"", literal = "2")) shouldContain "'lockedMap' is restricted by the settings default"
            s.refused(op("removeElement", "lockedMap[\"k\"]")) shouldContain "restricted by the settings default"
            s.refused(op("own", "lockedMap")) shouldContain "restricted by the settings default"
            // An entry that this document puts under the restriction (`docs/specs/visual-editor-model.md` §6).
            val t = session("app {\n  lockedMap { put [z: 2] }\n}\n")
            t.node("lockedMap[\"z\"]") shouldBe null
            t.node("lockedMap")!!.children.map { it.name } shouldContainExactly listOf("[\"k\"]")
            t.refused(op("set", "lockedMap[\"k\"]", literal = "3")) shouldContain "restricted by the settings default"
            t.refused(op("override", "lockedMap[\"k\"]")) shouldContain "restricted by the settings default"
        }
    }
})
