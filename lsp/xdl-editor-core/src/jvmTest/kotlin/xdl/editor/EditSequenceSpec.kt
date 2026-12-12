package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.editor.EditSession.Companion.op
import xdl.editor.model.EditPlan
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState

/**
 * The operations of the visual editor in the order that a user runs them (`docs/specs/visual-editor-edits.md` §1
 * to §9). A flow asserts what the operations make together, where a golden asserts one operation. Each flow plans,
 * applies and models again, step by step, through `step`.
 */
class EditSequenceSpec : FunSpec({

    val schema = """
        type Port = Int where it in 8..25

        record Res {
          cpu: Int = 1
          memory: Int = 512
        }

        record Disk {
          size: Int = 10
        }

        type Storage = Res | Disk | Int

        trait Named {
          name: String?
        }

        root App with Named {
          app {
            port: Port = 8
            debug: Bool = false
            res: Res?
            store: Storage?
            env: [String: String]?
            ports: [Port: Bool]?
            tags: [String]?
            pools: [String: Res]?
            deps: [Storage]?
            stores: [String: Storage]?
            defaults: [default]?
            presets: [String: default]?
          }
        }

        extension Hot for App {
          hot {
            interval: Int = 5
          }
        }
    """.trimIndent()

    fun session(config: String, hosts: List<Triple<String, String, String>> = emptyList()) =
        EditSession(listOf("app.xdls" to schema), config, hosts)

    /** The plan of [op], applied. Fails the test when the node it selects is not in the next model. */
    fun EditSession.step(op: xdl.editor.model.EditOp): EditPlan.Planned {
        val plan = apply(op)
        val select = plan.select ?: op.node
        node(select).shouldNotBeNull()
        return plan
    }

    context("a map entry's life") {
        test("add, set, rename, add another, remove, empty, add again") {
            val s = session("app {}\n")
            s.step(op("addEntry", "env", key = "\"A\"")).select shouldBe "env[\"A\"]"
            s.text shouldBe "app {\n  env [A: \"\"]\n}\n"
            s.step(op("set", "env[\"A\"]", literal = "\"1\""))
            s.step(op("renameKey", "env[\"A\"]", key = "\"B\"")).select shouldBe "env[\"B\"]"
            s.node("env[\"A\"]") shouldBe null
            s.step(op("addEntry", "env", key = "\"C\"", literal = "\"3\""))
            s.text shouldBe "app {\n  env [B: \"1\", C: \"3\"]\n}\n"
            s.step(op("removeElement", "env[\"B\"]"))
            s.step(op("removeElement", "env[\"C\"]"))
            s.text shouldBe "app {\n  env [:]\n}\n"
            s.node("env")!!.state shouldBe NodeState.SET_HERE
            s.step(op("addEntry", "env", key = "\"D\"", literal = "\"4\""))
            s.text shouldBe "app {\n  env [D: \"4\"]\n}\n"
        }

        test("a refused key leaves the map as it was, and the next key goes in") {
            val s = session("app {\n  env [A: \"1\"]\n}\n")
            s.refused(op("addEntry", "env", key = "\"A\"", literal = "\"2\"")) shouldContain "already has the key \"A\""
            s.text shouldBe "app {\n  env [A: \"1\"]\n}\n"
            s.step(op("addEntry", "env", key = "\"B\"", literal = "\"2\""))
            s.refused(op("renameKey", "env[\"B\"]", key = "\"A\"")) shouldContain "already has the key \"A\""
            s.node("env")!!.children.map { it.name } shouldContainExactly listOf("[\"A\"]", "[\"B\"]")
        }

        test("a refined numeric key: add, rename by slider value, a key out of range refused") {
            val s = session("app {}\n")
            s.step(op("addEntry", "ports", key = "14")).select shouldBe "ports[14]"
            s.text shouldBe "app {\n  ports [14: false]\n}\n"
            s.step(op("set", "ports[14]", literal = "true"))
            s.step(op("renameKey", "ports[14]", key = "15")).select shouldBe "ports[15]"
            s.refused(op("renameKey", "ports[15]", key = "99")) shouldContain "Port"
            s.refused(op("addEntry", "ports", key = "15")) shouldContain "already has the key 15"
            s.text shouldBe "app {\n  ports [15: true]\n}\n"
        }

        test("a record-valued entry is added empty, its leaves set, and removed") {
            val s = session("app {}\n")
            s.step(op("addEntry", "pools", key = "\"main\"")).select shouldBe "pools[\"main\"]"
            s.node("pools[\"main\"].cpu").shouldNotBeNull()
            s.step(op("set", "pools[\"main\"].cpu", literal = "4"))
            s.step(op("set", "pools[\"main\"].memory", literal = "1024"))
            // See `docs/specs/visual-editor-edits.md` §3 for the shape of the record value that `addEntry` wrote.
            s.text shouldBe "app {\n  pools [main: {\n    cpu 4\n    memory 1024\n  }]\n}\n"
            s.step(op("reset", "pools[\"main\"].cpu"))
            s.node("pools[\"main\"].cpu")!!.state shouldBe NodeState.INHERITED
            s.step(op("removeElement", "pools[\"main\"]"))
            s.text shouldBe "app {\n  pools [:]\n}\n"
        }
    }

    context("a list's life") {
        test("add with starting values, set, add after, move both ways, remove down to none, add again") {
            val s = session("app {}\n")
            s.step(op("addElement", "tags")).select shouldBe "tags[0]"
            s.text shouldBe "app {\n  tags [\"\"]\n}\n"
            s.step(op("set", "tags[0]", literal = "\"a\""))
            s.step(op("addElement", "tags", index = 0, literal = "\"b\"")).select shouldBe "tags[1]"
            s.step(op("addElement", "tags", at = "start", literal = "\"z\"")).select shouldBe "tags[0]"
            s.text shouldBe "app {\n  tags [\"z\", \"a\", \"b\"]\n}\n"
            s.step(op("moveElement", "tags[0]", index = 2)).select shouldBe "tags[2]"
            s.text shouldBe "app {\n  tags [\"a\", \"b\", \"z\"]\n}\n"
            s.step(op("moveElement", "tags[2]", index = 0))
            s.step(op("removeElement", "tags[1]"))
            s.step(op("removeElement", "tags[0]"))
            s.step(op("removeElement", "tags[0]"))
            s.text shouldBe "app {\n  tags []\n}\n"
            s.step(op("addElement", "tags", literal = "\"again\""))
            s.text shouldBe "app {\n  tags [\"again\"]\n}\n"
        }

        test("a list the file writes with a rejected element: the model omits it, edits work around it") {
            val s = session("app {\n  tags [\"a\", 1, \"c\"]\n}\n")
            s.node("tags")!!.children.map { it.value } shouldContainExactly listOf("\"a\"", "\"c\"")
            s.step(op("set", "tags[1]", literal = "\"C\""))
            s.text shouldBe "app {\n  tags [\"a\", 1, \"C\"]\n}\n"
            s.step(op("removeElement", "tags[0]"))
            s.text shouldBe "app {\n  tags [1, \"C\"]\n}\n"
        }
    }

    context("a value's life") {
        test("set, a value the type rejects, its correction, reset") {
            val s = session("app {}\n")
            s.step(op("set", "port", literal = "9"))
            s.node("port")!!.state shouldBe NodeState.SET_HERE
            s.step(op("set", "port", literal = "99"))
            s.node("port")!!.state shouldBe NodeState.INVALID
            s.node("port")!!.diagnostics.first() shouldContain "Port"
            s.step(op("set", "port", literal = "10"))
            s.node("port")!!.state shouldBe NodeState.SET_HERE
            s.step(op("reset", "port"))
            s.node("port")!!.state shouldBe NodeState.INHERITED
            s.text shouldBe "app {\n}\n"
        }

        test("a record: add empty, set a leaf, reset the leaf, reset the record") {
            val s = session("app {}\n")
            s.step(op("add", "res"))
            s.node("res.cpu")!!.state shouldBe NodeState.INHERITED
            s.step(op("set", "res.cpu", literal = "2"))
            s.text shouldBe "app {\n  res {\n    cpu 2\n  }\n}\n"
            s.step(op("reset", "res.cpu"))
            s.step(op("reset", "res"))
            s.node("res")!!.state shouldBe NodeState.NOT_SET
        }

        test("a union: a record branch scaffolded, its leaf set, a scalar branch with a literal, back to a record") {
            val s = session("app {}\n")
            s.step(op("switchBranch", "store", branch = "Res"))
            s.node("store")!!.branch shouldBe "Res"
            s.step(op("set", "store.cpu", literal = "3"))
            s.step(op("switchBranch", "store", branch = "Int", literal = "7"))
            s.node("store")!!.branch shouldBe "Int"
            s.node("store")!!.value shouldBe "7"
            s.step(op("switchBranch", "store", branch = "Disk"))
            s.node("store")!!.branch shouldBe "Disk"
            s.node("store.size").shouldNotBeNull()
        }
    }

    context("an extension's life") {
        test("activate, set inside, deactivate, activate again") {
            val s = session("app {}\n")
            s.step(op("activate", "hot"))
            s.node("hot")!!.state shouldBe NodeState.ACTIVE
            s.step(op("set", "hot.interval", literal = "9"))
            s.text shouldBe "app {\n  hot {\n    interval 9\n  }\n}\n"
            s.step(op("deactivate", "hot"))
            s.node("hot")!!.state shouldBe NodeState.AVAILABLE
            s.step(op("activate", "hot"))
            s.text shouldBe "app {\n  hot {}\n}\n"
        }
    }

    context("rules and their containers") {
        test("a rule, its container's ops and items, ops removed down to none, the container written again") {
            val s = session("app {}\n")
            s.step(op("addRule", "defaults", head = "app")).select shouldBe "defaults[0]"
            s.step(op("addOp", "defaults[0].tags", opName = "append")).select shouldBe "defaults[0].tags{0}"
            s.step(op("addElement", "defaults[0].tags{0}", literal = "\"x\"")).select shouldBe "defaults[0].tags{0}[0]"
            s.step(op("addElement", "defaults[0].tags", literal = "\"y\"")).select shouldBe "defaults[0].tags{0}[1]"
            s.step(op("addOp", "defaults[0].tags", opName = "remove")).select shouldBe "defaults[0].tags{1}"
            s.step(op("moveOp", "defaults[0].tags{1}", index = 0)).select shouldBe "defaults[0].tags{0}"
            s.node("defaults[0].tags")!!.children.map { it.name } shouldContainExactly listOf("remove", "append")
            s.step(op("removeOp", "defaults[0].tags{0}"))
            s.step(op("set", "defaults[0].tags{0}[0]", literal = "\"X\""))
            s.step(op("removeOp", "defaults[0].tags{0}"))
            s.node("defaults[0].tags")!!.state shouldBe NodeState.NOT_SET
            s.step(op("addElement", "defaults[0].tags", literal = "\"z\"")).select shouldBe "defaults[0].tags{0}[0]"
            s.node("defaults[0].tags")!!.children.map { it.name } shouldContainExactly listOf("seed")
            s.step(op("removeRule", "defaults[0]"))
            s.node("defaults")!!.children.filter { it.kind == NodeKind.RULE } shouldBe emptyList()
        }

        test("a rule's map: entries through the op, a key renamed and removed, a seal beside the literal's seed refused") {
            val s = session("app {}\n")
            s.step(op("addRule", "defaults", head = "app"))
            s.step(op("addEntry", "defaults[0].env", key = "\"A\"", literal = "\"1\"")).select shouldBe "defaults[0].env{0}[\"A\"]"
            s.step(op("renameKey", "defaults[0].env{0}[\"A\"]", key = "\"B\"")).select shouldBe "defaults[0].env{0}[\"B\"]"
            // The literal is the seed of the container, a seed-setting op (`docs/specs/visual-editor-edits.md`
            // §8.3b).
            s.refused(op("addOp", "defaults[0].env", opName = "restrict")) shouldContain "cannot take 'restrict' now; it can take put, remove"
            s.step(op("addOp", "defaults[0].env", opName = "put")).select shouldBe "defaults[0].env{1}"
            s.text shouldContain "env { seed [B: \"1\"], put [:] }"
            s.step(op("removeElement", "defaults[0].env{0}[\"B\"]"))
            s.text shouldContain "env { seed [:], put [:] }"
            s.step(op("removeOp", "defaults[0].env{0}"))
            s.step(op("addOp", "defaults[0].env", opName = "restrict")).select shouldBe "defaults[0].env{1}"
            s.text shouldContain "env { put [:], restrict [:] }"
        }

        test("a rule's union-typed items: a branch chosen, switched to a record, a scalar with a literal, in a list and a map") {
            val s = session("app {}\n")
            s.step(op("addRule", "defaults", head = "app"))
            s.step(op("addOp", "defaults[0].deps", opName = "prepend")).select shouldBe "defaults[0].deps{0}"
            s.step(op("addElement", "defaults[0].deps{0}", branch = "Int")).select shouldBe "defaults[0].deps{0}[0]"
            s.node("defaults[0].deps{0}[0]")!!.branch shouldBe "Int"
            s.step(op("switchBranch", "defaults[0].deps{0}[0]", branch = "Res"))
            s.node("defaults[0].deps{0}[0]")!!.branch shouldBe "Res"
            s.node("defaults[0].deps{0}[0].cpu").shouldNotBeNull()
            s.step(op("switchBranch", "defaults[0].deps{0}[0]", branch = "Disk"))
            s.node("defaults[0].deps{0}[0]")!!.branch shouldBe "Disk"
            s.step(op("switchBranch", "defaults[0].deps{0}[0]", branch = "Int", literal = "7"))
            s.node("defaults[0].deps{0}[0]")!!.value shouldBe "7"
            s.refused(op("switchBranch", "defaults[0].deps{0}[0]", branch = "Int")) shouldContain "already Int"
            s.refused(op("switchBranch", "defaults[0].deps{0}[0]", branch = "Res", literal = "9")) shouldContain "is Int, not Res"
            s.step(op("addEntry", "defaults[0].stores", key = "\"a\"", branch = "Disk")).select shouldBe "defaults[0].stores{0}[\"a\"]"
            s.step(op("switchBranch", "defaults[0].stores{0}[\"a\"]", branch = "Int", literal = "3"))
            s.node("defaults[0].stores{0}[\"a\"]")!!.value shouldBe "3"
            s.text shouldContain "stores [a: 3]"
        }

        test("a preset: added, renamed, a leaf set in its body, removed") {
            val s = session("app {}\n")
            s.step(op("addPreset", "presets", key = "fast", head = "app")).select shouldBe "presets[\"fast\"]"
            s.step(op("renameKey", "presets[\"fast\"]", key = "\"faster\"")).select shouldBe "presets[\"faster\"]"
            s.step(op("set", "presets[\"faster\"].port", literal = "9"))
            s.text shouldBe "app {\n  presets [faster: app {\n    port 9\n  }]\n}\n"
            s.refused(op("addPreset", "presets", key = "faster", head = "app")) shouldContain "already has the preset"
            s.step(op("removePreset", "presets[\"faster\"]"))
            s.node("presets")!!.children.filter { it.kind == NodeKind.RULE } shouldBe emptyList()
        }
    }

    context("composed and restricted containers") {
        val settings = Triple("settings.xdl", "settings", """
            app {
              defaults [
                app {
                  tags { append ["p", "q"] }
                  env { put [A: "1"] }
                  ports { restrict [:] }
                }
              ]
            }
        """.trimIndent() + "\n")

        test("a composed list: an element added joins an append, an inherited one removed and restored, own moves") {
            val s = session("app {}\n", listOf(settings))
            s.node("tags")!!.children.map { it.value } shouldContainExactly listOf("\"p\"", "\"q\"")
            s.step(op("addElement", "tags", literal = "\"mine\"")).select shouldBe "tags[2]"
            s.text shouldContain "append [\"mine\"]"
            s.step(op("removeElement", "tags[0]"))
            s.text shouldContain "remove [\"p\"]"
            s.node("tags")!!.children.map { it.state } shouldContainExactly listOf(NodeState.INHERITED, NodeState.SET_HERE, NodeState.REMOVED)
            val removed = s.node("tags")!!.children.first { it.state == NodeState.REMOVED }.id
            s.step(op("restoreElement", removed))
            s.node("tags")!!.children.map { it.value } shouldContainExactly listOf("\"p\"", "\"q\"", "\"mine\"")
            s.step(op("addElement", "tags", literal = "\"two\""))
            s.step(op("moveElement", "tags[2]", index = 3))
            s.text shouldContain "append [\"two\", \"mine\"]"
        }

        test("a composed map: an inherited entry set, overridden back, a new key put, a put key renamed") {
            val s = session("app {}\n", listOf(settings))
            s.step(op("set", "env[\"A\"]", literal = "\"2\""))
            // The settings file spells the key `A` bare.
            s.text shouldContain "put [\"A\": \"2\"]"
            s.step(op("reset", "env[\"A\"]"))
            s.node("env[\"A\"]")!!.state shouldBe NodeState.INHERITED
            s.step(op("addEntry", "env", key = "\"B\"", literal = "\"3\""))
            s.step(op("renameKey", "env[\"B\"]", key = "\"C\"")).select shouldBe "env[\"C\"]"
            s.refused(op("renameKey", "env[\"C\"]", key = "\"A\"")) shouldContain "already has the key \"A\""
        }

        test("a restricted map refuses every container op up front, naming the restriction") {
            val s = session("app {}\n", listOf(settings))
            s.node("ports")!!.restriction.shouldNotBeNull()
            s.refused(op("addEntry", "ports", key = "9")) shouldContain "restricted by the settings default"
            s.refused(op("own", "ports")) shouldContain "restricted by the settings default"
        }
    }
})
