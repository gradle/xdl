package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.editor.EditSession.Companion.op
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState

/**
 * The flows around roots, presets and rules (`docs/specs/visual-editor-edits.md` §6.2, §8 and §9), in the order
 * that a user runs them. [EditSequenceSpec] walks the flows of the other operations. The `settings` host defines
 * rules, and presets of each kind of head.
 */
class EditSequencePresetsSpec : FunSpec({

    val schema = """
        record Res {
          cpu: Int = 1
          memory: Int = 512
        }

        record Disk {
          size: Int = 10
        }

        type Storage = Res | Disk

        root Host {
          host {
            defaults: [default]?
            presets: [String: default]?
          }
        }

        root App {
          app {
            port: Int = 8080
            res: Res?
            store: Storage?
            tags: [String]?
            env: [String: String]?
            deps: [Storage]?
          }
        }

        root Lib {
          lib {
            name: String?
            port: Int?
          }
        }

        extension Hot for App {
          hot {
            interval: Int = 5
            mounts: [Storage]?
            byName: [String: Storage]?
          }
        }
    """.trimIndent()

    val settings = Triple("settings.xdl", "settings", """
        host {
          defaults [
            app { env { put [A: "1"] }, tags { append ["p"] } }
          ]
          presets [
            fast: app { port 7070 }
            faster: fast { port 7000 }
            full: app {
              port 7171
              res { cpu 4 }
              hot { interval 9 }
            }
            big: Res { cpu 8 }
            bigDisk: Disk { size 100 }
            quick: hot { interval 1 }
            mounted: hot { mounts { append [Disk {}] } }
            stacked: app { mounted {} }
          ]
        }
    """.trimIndent() + "\n")

    fun session(config: String) = EditSession(listOf("app.xdls" to schema), config, listOf(settings))

    /** The plan of [op], applied. Fails the test when the node it selects is not in the next model. */
    fun EditSession.step(op: xdl.editor.model.EditOp): xdl.editor.model.EditPlan.Planned {
        val plan = apply(op)
        node(plan.select ?: op.node).shouldNotBeNull()
        return plan
    }

    context("presets on the root") {
        test("apply, override a value under it, swap, clear into plain values, switch root and back") {
            val s = session("app {\n  port 1\n}\n")
            s.step(op("applyPreset", "", preset = "fast"))
            s.text shouldBe "fast {\n  port 1\n}\n"
            s.node("")!!.presetApplied shouldBe "fast"
            s.node("port")!!.state shouldBe NodeState.SET_HERE
            s.step(op("reset", "port"))
            s.node("port")!!.value shouldBe "7070"
            s.step(op("applyPreset", "", preset = "full"))
            s.text shouldBe "full {\n}\n"
            s.node("hot")!!.state shouldBe NodeState.ACTIVE
            s.step(op("clearPreset", ""))
            s.node("")!!.presetApplied shouldBe null
            s.node("port")!!.value shouldBe "7171"
            s.node("port")!!.state shouldBe NodeState.SET_HERE
            s.step(op("switchRoot", "", root = "lib"))
            s.text shouldContain "lib {"
            s.node("port")!!.state shouldBe NodeState.SET_HERE
            s.node("name")!!.state shouldBe NodeState.NOT_SET
            s.step(op("switchRoot", "", root = "app"))
            s.node("port")!!.value shouldBe "7171"
        }
    }

    context("presets on values and activations") {
        test("a record value's preset applied, a leaf overridden, swapped to another branch's preset, cleared") {
            val s = session("app {}\n")
            s.step(op("applyPreset", "res", preset = "big"))
            s.text shouldBe "app {\n  res big {}\n}\n"
            s.node("res.cpu")!!.value shouldBe "8"
            s.step(op("set", "res.memory", literal = "64"))
            s.text shouldBe "app {\n  res big {\n    memory 64\n  }\n}\n"
            s.step(op("applyPreset", "store", preset = "bigDisk"))
            s.node("store")!!.branch shouldBe "Disk"
            s.node("store.size")!!.value shouldBe "100"
            s.step(op("clearPreset", "res"))
            s.text shouldContain "res {\n    cpu 8\n    memory 64\n  }"
            s.node("res")!!.presetApplied shouldBe null
        }

        test("an activation's preset applied, the activation deactivated and activated plain again") {
            val s = session("app {}\n")
            s.step(op("applyPreset", "hot", preset = "quick"))
            s.text shouldBe "app {\n  quick {}\n}\n"
            s.node("hot")!!.state shouldBe NodeState.ACTIVE
            s.node("hot.interval")!!.value shouldBe "1"
            s.step(op("set", "hot.interval", literal = "2"))
            s.text shouldBe "app {\n  quick {\n    interval 2\n  }\n}\n"
            s.step(op("deactivate", "hot"))
            s.node("hot")!!.state shouldBe NodeState.AVAILABLE
            s.step(op("activate", "hot"))
            s.node("hot.interval")!!.value shouldBe "5"
        }
    }

    context("rules in a slot") {
        test("rules added at both ends and after one, moved, re-headed, a body set, removed down to none") {
            val s = session("host {}\n")
            s.step(op("addRule", "defaults", head = "app")).select shouldBe "defaults[0]"
            s.step(op("addRule", "defaults", head = "Res", at = "start")).select shouldBe "defaults[0]"
            s.step(op("addRule", "defaults", head = "lib", index = 0)).select shouldBe "defaults[1]"
            s.node("defaults")!!.children.filter { it.kind == NodeKind.RULE }.map { it.rule!!.head } shouldContainExactly listOf("Res", "lib", "app")
            s.step(op("moveRule", "defaults[2]", index = 0)).select shouldBe "defaults[0]"
            s.node("defaults")!!.children.filter { it.kind == NodeKind.RULE }.map { it.rule!!.head } shouldContainExactly listOf("app", "Res", "lib")
            s.step(op("set", "defaults[0].port", literal = "9"))
            s.step(op("setHead", "defaults[1]", head = "Disk"))
            s.node("defaults[1]")!!.rule!!.head shouldBe "Disk"
            s.refused(op("moveRule", "defaults[0]", index = 0)) shouldContain "already at 0"
            s.step(op("removeRule", "defaults[2]"))
            s.step(op("removeRule", "defaults[1]"))
            s.step(op("removeRule", "defaults[0]"))
            s.node("defaults")!!.children.filter { it.kind == NodeKind.RULE } shouldBe emptyList()
            s.step(op("addRule", "defaults", head = "app"))
            s.text shouldContain "defaults [app {}]"
        }

        test("a union item inside a preset, root-headed and extension-headed: branch chosen on add, switched, a literal checked") {
            val s = session("host {}\n")
            s.step(op("addPreset", "presets", key = "mine", head = "app"))
            s.step(op("addOp", "presets[\"mine\"].deps", opName = "prepend")).select shouldBe "presets[\"mine\"].deps{0}"
            val item = "presets[\"mine\"].deps{0}[0]"
            s.step(op("addElement", "presets[\"mine\"].deps{0}", branch = "Res")).select shouldBe item
            s.node(item)!!.branch shouldBe "Res"
            s.step(op("switchBranch", item, branch = "Disk"))
            s.node(item)!!.branch shouldBe "Disk"
            s.node("$item.size").shouldNotBeNull()
            s.step(op("switchBranch", item, branch = "Res", literal = "Res { cpu 4 }"))
            s.node("$item.cpu")!!.value shouldBe "4"
            s.refused(op("switchBranch", item, branch = "Disk", literal = "Res { cpu 4 }")) shouldContain "is Res, not Disk"
            s.refused(op("switchBranch", item, branch = "Int")) shouldContain "has no branch 'Int'"
            // An extension-headed preset gets the same steps, on an item of its union list and of its union map.
            s.step(op("addPreset", "presets", key = "fastHot", head = "hot"))
            s.step(op("addOp", "presets[\"fastHot\"].mounts", opName = "append")).select shouldBe "presets[\"fastHot\"].mounts{0}"
            val mount = "presets[\"fastHot\"].mounts{0}[0]"
            s.step(op("addElement", "presets[\"fastHot\"].mounts{0}", branch = "Disk")).select shouldBe mount
            s.node(mount)!!.branch shouldBe "Disk"
            s.step(op("switchBranch", mount, branch = "Res"))
            s.node(mount)!!.branch shouldBe "Res"
            s.node("$mount.cpu").shouldNotBeNull()
            s.step(op("addEntry", "presets[\"fastHot\"].byName", key = "\"m\"", branch = "Disk")).select shouldBe "presets[\"fastHot\"].byName{0}[\"m\"]"
            val entry = "presets[\"fastHot\"].byName{0}[\"m\"]"
            s.node(entry)!!.branch shouldBe "Disk"
            s.step(op("switchBranch", entry, branch = "Res", literal = "Res { cpu 2 }"))
            s.node("$entry.cpu")!!.value shouldBe "2"
            s.text shouldContain "mounts { append [Res {}] }"
            s.text shouldContain "byName [m: Res { cpu 2 }]"
        }

        test("a preset invoking presets: at a value, swapped, at an activation, its own name and a clear refused, a cycle refused") {
            val s = session("host {}\n")
            s.step(op("addPreset", "presets", key = "mine", head = "app"))
            s.node("presets[\"mine\"].res")!!.presets.map { it.name } shouldContainExactly listOf("big")
            s.step(op("applyPreset", "presets[\"mine\"].res", preset = "big")).select shouldBe "presets[\"mine\"].res"
            s.node("presets[\"mine\"].res")!!.presetApplied shouldBe "big"
            s.text shouldContain "res big {}"
            s.step(op("set", "presets[\"mine\"].res.memory", literal = "64"))
            s.text shouldContain "res big {\n      memory 64\n    }"
            s.refused(op("applyPreset", "presets[\"mine\"].res", preset = "big")) shouldContain "already applies"
            s.node("presets[\"mine\"].res.cpu")!!.state shouldBe NodeState.INHERITED
            s.node("presets[\"mine\"].res.cpu")!!.value shouldBe "8"
            s.step(op("clearPreset", "presets[\"mine\"].res"))
            s.node("presets[\"mine\"].res")!!.presetApplied shouldBe null
            s.node("presets[\"mine\"].res.cpu")!!.state shouldBe NodeState.SET_HERE
            s.node("presets[\"mine\"].res.memory")!!.value shouldBe "64"
            s.step(op("applyPreset", "presets[\"mine\"].res", preset = "big"))
            s.step(op("applyPreset", "presets[\"mine\"].hot", preset = "quick"))
            s.node("presets[\"mine\"].hot")!!.state shouldBe NodeState.ACTIVE
            s.node("presets[\"mine\"].hot")!!.presetApplied shouldBe "quick"
            s.text shouldContain "quick {}"
            s.node("presets[\"mine\"].hot.interval")!!.state shouldBe NodeState.INHERITED
            s.node("presets[\"mine\"].hot.interval")!!.value shouldBe "1"
            s.step(op("clearPreset", "presets[\"mine\"].hot"))
            s.node("presets[\"mine\"].hot")!!.presetApplied shouldBe null
            s.node("presets[\"mine\"].hot.interval")!!.state shouldBe NodeState.SET_HERE
            s.step(op("deactivate", "presets[\"mine\"].hot"))
            s.step(op("applyPreset", "presets[\"mine\"].hot", preset = "quick"))
            // The head of `stacked` is the root preset `full` (`docs/specs/presets-spec.md` §17.3).
            s.step(op("addPreset", "presets", key = "stacked", head = "full"))
            s.node("presets[\"stacked\"].res.cpu")!!.state shouldBe NodeState.INHERITED
            s.node("presets[\"stacked\"].hot")!!.state shouldBe NodeState.ACTIVE
            s.step(op("set", "presets[\"mine\"].hot.interval", literal = "4"))
            s.step(op("deactivate", "presets[\"mine\"].hot"))
            s.node("presets[\"mine\"].hot")!!.state shouldBe NodeState.AVAILABLE
            // See `docs/specs/visual-editor-edits.md` §8.3c for the name of the preset that a body defines.
            s.step(op("addPreset", "presets", key = "other", head = "Res"))
            s.node("presets[\"mine\"].res")!!.presets.map { it.name } shouldContainExactly listOf("big", "other")
            s.node("presets[\"other\"]")!!.children.none { it.presets.any { p -> p.name == "other" } } shouldBe true
            s.refused(op("applyPreset", "presets[\"mine\"].res", preset = "mine")) shouldContain "cannot invoke itself"
            // A head that would make a cycle of refinements (`docs/specs/visual-editor-edits.md` §8.3c).
            s.step(op("addPreset", "presets", key = "second", head = "mine"))
            s.refused(op("setHead", "presets[\"mine\"]", head = "second")) shouldContain "would form a cycle: mine → second → mine"
            s.step(op("setHead", "presets[\"mine\"]", head = "lib"))
            s.node("presets[\"second\"]")!!.rule!!.target!!.via shouldBe "mine"
        }

        test("a preset's head changed, a leaf set, the preset renamed and removed") {
            val s = session("host {}\n")
            s.step(op("addPreset", "presets", key = "mine", head = "app"))
            s.step(op("setHead", "presets[\"mine\"]", head = "lib"))
            s.node("presets[\"mine\"]")!!.rule!!.head shouldBe "lib"
            s.step(op("set", "presets[\"mine\"].name", literal = "\"n\""))
            s.step(op("renameKey", "presets[\"mine\"]", key = "ours")).select shouldBe "presets[\"ours\"]"
            s.refused(op("setHead", "presets[\"ours\"]", head = "ours")) shouldContain "cannot be its own head"
            s.step(op("removePreset", "presets[\"ours\"]"))
            s.node("presets")!!.children.filter { it.kind == NodeKind.RULE } shouldBe emptyList()
        }
    }

    context("the root presets a document is offered") {
        test("a preset refining another root preset is offered for the root it reaches, headed by that root") {
            val s = session("app {\n  port 1\n}\n")
            val offered = s.model().rootPresets.associate { it.name to it.head }
            offered["fast"] shouldBe "app"
            // The head of `faster` is the preset `fast`, not a root (`docs/specs/presets-spec.md` §17.3).
            offered["faster"] shouldBe "app"
            s.step(op("applyPreset", "", preset = "faster"))
            s.node("port")!!.state shouldBe NodeState.SET_HERE
            s.node("")!!.presetApplied shouldBe "faster"
        }
    }

    context("an activation a root preset's bundle makes") {
        test("names the nested preset that makes it, a container-only one included, and is not offered it again") {
            val s = session("stacked {}\n")
            s.node("hot")!!.state shouldBe NodeState.ACTIVE
            s.node("hot")!!.activatedBy!!.preset shouldBe "mounted"
            s.node("hot")!!.presets.map { it.name } shouldBe emptyList()
            s.refused(op("deactivate", "hot")) shouldContain "activated by preset 'mounted' through root preset 'stacked'"
            val t = session("stacked {\n  mounted { interval 4 }\n}\n")
            t.node("hot")!!.activatedBy!!.preset shouldBe "mounted"
            t.node("hot")!!.presets.map { it.name } shouldBe listOf("quick")
        }
    }

    context("inherited containers owned and overridden") {
        test("an inherited entry overridden, then a list owned, emptied and reset") {
            val s = session("app {}\n")
            s.node("env[\"A\"]")!!.state shouldBe NodeState.INHERITED
            s.step(op("override", "env[\"A\"]"))
            s.node("env[\"A\"]")!!.state shouldBe NodeState.SET_HERE
            s.text shouldContain "put [\"A\": \"1\"]"
            s.step(op("own", "tags"))
            s.text shouldContain "reset [\"p\"]"
            s.node("tags[0]")!!.state shouldBe NodeState.SET_HERE
            s.step(op("removeElement", "tags[0]"))
            s.text shouldContain "reset []"
            s.step(op("reset", "tags"))
            s.node("tags[0]")!!.state shouldBe NodeState.INHERITED
        }
    }
})
