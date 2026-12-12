package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.editor.EditSession.Companion.op
import xdl.editor.model.EditOp
import xdl.editor.model.NodeState

/**
 * Each operation followed by its inverse (`docs/specs/visual-editor-edits.md` §2 and §6 to §9), which is what a
 * user gets back with a second click. The inverse restores the text, or leaves a form that a test states, such as
 * an emptied literal that stays `[]`.
 */
class EditRoundTripSpec : FunSpec({

    val schema = """
        record Res {
          cpu: Int = 1
          memory: Int = 512
        }

        record Disk {
          size: Int = 10
        }

        type Storage = Res | Disk
        type Num = Int | Float
        type Word = String | Symbol

        root Host {
          host {
            defaults: [default]?
            presets: [String: default]?
          }
        }

        root App {
          app {
            port: Int = 8080
            debug: Bool = false
            res: Res?
            store: Storage?
            num: Num?
            word: Word?
            env: [String: String]?
            tags: [String]?
            defaults: [default]?
            presets: [String: default]?
          }
        }

        root Svc {
          svc {
            port: Int = 8080
            debug: Bool = false
          }
        }

        root Lib {
          lib {
            port: Int = 1
            name: String?
          }
        }

        extension Hot for App {
          hot {
            interval: Int = 5
          }
        }
    """.trimIndent()

    val settings = Triple("settings.xdl", "settings", """
        host {
          defaults [
            app { env { put [A: "1"] }, tags { append ["p", "q"] } }
          ]
          presets [
            fast: app { port 7070 }
            fastSvc: svc { port 7070 }
            big: Res { cpu 8 }
            quick: hot { interval 1 }
          ]
        }
    """.trimIndent() + "\n")

    fun session(config: String, composed: Boolean = false) = EditSession(listOf("app.xdls" to schema), config, if (composed) listOf(settings) else emptyList())

    /** The text after each of [ops]. */
    fun EditSession.run(vararg ops: EditOp): List<String> = ops.map { apply(it); text }

    context("exact round trips: the inverse restores the text byte for byte") {
        test("set then reset in a multi-line block with a sibling") {
            val s = session("app {\n  debug true\n}\n")
            s.run(op("set", "port", literal = "9"), op("reset", "port")).last() shouldBe "app {\n  debug true\n}\n"
        }

        test("set then reset in a one-line block") {
            val s = session("app { debug true }\n")
            s.run(op("set", "port", literal = "9")).last() shouldBe "app { port 9, debug true }\n"
            s.run(op("reset", "port")).last() shouldBe "app { debug true }\n"
        }

        test("set then reset of a property written between two others, with comments around it") {
            val original = "app {\n  // before\n  debug true // trailing\n  /// doc\n  port 1\n  res {}\n}\n"
            val s = session(original)
            s.run(op("set", "port", literal = "2")).last() shouldBe "app {\n  // before\n  debug true // trailing\n  /// doc\n  port 2\n  res {}\n}\n"
            s.run(op("set", "port", literal = "1")).last() shouldBe original
        }

        test("override then reset") {
            val s = session("app {\n  debug true\n}\n")
            s.run(op("override", "port")).last() shouldBe "app {\n  port 8080\n  debug true\n}\n"
            s.run(op("reset", "port")).last() shouldBe "app {\n  debug true\n}\n"
        }

        test("activate then deactivate beside a sibling") {
            val s = session("app {\n  port 9\n}\n")
            s.run(op("activate", "hot")).last() shouldBe "app {\n  port 9\n  hot {}\n}\n"
            s.run(op("deactivate", "hot")).last() shouldBe "app {\n  port 9\n}\n"
        }

        test("add a record then reset it") {
            val s = session("app {\n  port 9\n}\n")
            s.run(op("add", "res")).last() shouldBe "app {\n  port 9\n  res {}\n}\n"
            s.run(op("reset", "res")).last() shouldBe "app {\n  port 9\n}\n"
        }

        test("addElement then removeElement on a written list, at the end and at the start") {
            val s = session("app {\n  tags [\"a\"]\n}\n")
            s.run(op("addElement", "tags", literal = "\"b\""), op("removeElement", "tags[1]")).last() shouldBe "app {\n  tags [\"a\"]\n}\n"
            s.run(op("addElement", "tags", literal = "\"z\"", at = "start"), op("removeElement", "tags[0]")).last() shouldBe "app {\n  tags [\"a\"]\n}\n"
        }

        test("addElement after an element then removeElement, in a multi-line list with comments") {
            val original = "app {\n  tags [\n    // first\n    \"a\",\n    /// second\n    \"b\",\n  ]\n}\n"
            val s = session(original)
            s.run(op("addElement", "tags", index = 0, literal = "\"x\"")).last() shouldBe
                "app {\n  tags [\n    // first\n    \"a\",\n    \"x\"\n    /// second\n    \"b\",\n  ]\n}\n"
            s.run(op("removeElement", "tags[1]")).last() shouldBe original
        }

        test("addEntry then removeElement on a written map") {
            val s = session("app {\n  env [A: \"1\"]\n}\n")
            s.run(op("addEntry", "env", key = "\"B\"", literal = "\"2\""), op("removeElement", "env[\"B\"]")).last() shouldBe "app {\n  env [A: \"1\"]\n}\n"
        }

        test("moveElement i→j→i, inline and across lines with comments") {
            val s = session("app {\n  tags [\"a\", \"b\", \"c\"]\n}\n")
            s.run(op("moveElement", "tags[0]", index = 2)).last() shouldBe "app {\n  tags [\"b\", \"c\", \"a\"]\n}\n"
            s.run(op("moveElement", "tags[2]", index = 0)).last() shouldBe "app {\n  tags [\"a\", \"b\", \"c\"]\n}\n"
            val lines = "app {\n  tags [\n    // a's\n    \"a\",\n    \"b\",\n    // c's\n    \"c\",\n  ]\n}\n"
            val t = session(lines)
            t.run(op("moveElement", "tags[0]", index = 2)).last() shouldBe "app {\n  tags [\n    \"b\",\n    // c's\n    \"c\",\n    // a's\n    \"a\",\n  ]\n}\n"
            t.run(op("moveElement", "tags[2]", index = 0)).last() shouldBe lines
        }

        test("renameKey a→b→a in a literal and in a put payload") {
            val s = session("app {\n  env [A: \"1\", B: \"2\"]\n}\n")
            s.run(op("renameKey", "env[\"A\"]", key = "\"C\"")).last() shouldBe "app {\n  env [C: \"1\", B: \"2\"]\n}\n"
            s.run(op("renameKey", "env[\"C\"]", key = "\"A\"")).last() shouldBe "app {\n  env [A: \"1\", B: \"2\"]\n}\n"
            val t = session("app {\n  env { put [B: \"2\"] }\n}\n", composed = true)
            t.run(op("renameKey", "env[\"B\"]", key = "\"C\""), op("renameKey", "env[\"C\"]", key = "\"B\"")).last() shouldBe "app {\n  env { put [B: \"2\"] }\n}\n"
        }

        test("removeElement of an inherited element then restoreElement") {
            val s = session("app {\n  port 9\n}\n", composed = true)
            s.run(op("removeElement", "tags[0]")).last() shouldBe "app {\n  port 9\n  tags { remove [\"p\"] }\n}\n"
            val removed = s.node("tags")!!.children.first { it.state == NodeState.REMOVED }.id
            s.run(op("restoreElement", removed)).last() shouldBe "app {\n  port 9\n}\n"
        }

        test("removeElement of an inherited element from a written literal then restoreElement") {
            val s = session("app {\n  tags [\"mine\"]\n}\n", composed = true)
            s.node("tags")!!.children.map { it.value } shouldContainExactly listOf("\"mine\"", "\"p\"", "\"q\"")
            s.run(op("removeElement", "tags[1]")).last() shouldBe "app {\n  tags { seed [\"mine\"], remove [\"p\"] }\n}\n"
            val gone = s.node("tags")!!.children.first { it.state == NodeState.REMOVED }.id
            // The inverse leaves the op record, and not the literal that it replaced.
            s.run(op("restoreElement", gone)).last() shouldBe "app {\n  tags { seed [\"mine\"] }\n}\n"
            val t = session("app {\n  tags { append [\"mine\"] }\n}\n", composed = true)
            t.run(op("removeElement", "tags[0]")).last() shouldBe "app {\n  tags { append [\"mine\"], remove [\"p\"] }\n}\n"
            val removed = t.node("tags")!!.children.first { it.state == NodeState.REMOVED }.id
            t.run(op("restoreElement", removed)).last() shouldBe "app {\n  tags { append [\"mine\"] }\n}\n"
        }

        test("switchBranch Int→Float→Int carries the number both ways") {
            val s = session("app {\n  num 7\n}\n")
            s.run(op("switchBranch", "num", branch = "Float")).last() shouldBe "app {\n  num 7.0\n}\n"
            s.run(op("switchBranch", "num", branch = "Int")).last() shouldBe "app {\n  num 7\n}\n"
        }

        test("switchBranch String→Symbol→String carries the text both ways") {
            val s = session("app {\n  word \"abc\"\n}\n")
            s.run(op("switchBranch", "word", branch = "Symbol")).last() shouldBe "app {\n  word :abc\n}\n"
            s.run(op("switchBranch", "word", branch = "String")).last() shouldBe "app {\n  word \"abc\"\n}\n"
        }

        test("moveRule i→j→i and moveOp i→j→i") {
            val original = "app {\n  defaults [\n    app { port 1 }\n    Res { cpu 2 }\n    hot { interval 3 }\n  ]\n}\n"
            val s = session(original)
            s.run(op("moveRule", "defaults[0]", index = 2)).last() shouldBe "app {\n  defaults [\n    Res { cpu 2 }\n    hot { interval 3 }\n    app { port 1 }\n  ]\n}\n"
            s.run(op("moveRule", "defaults[2]", index = 0)).last() shouldBe original
            val ops = "app {\n  defaults [app { tags { append [\"a\"], remove [\"b\"], prepend [\"c\"] } }]\n}\n"
            val t = session(ops)
            t.run(op("moveOp", "defaults[0].tags{0}", index = 2)).last() shouldBe "app {\n  defaults [app { tags { remove [\"b\"], prepend [\"c\"], append [\"a\"] } }]\n}\n"
            t.run(op("moveOp", "defaults[0].tags{2}", index = 0)).last() shouldBe ops
        }

        test("addRule then removeRule in a written slot, addPreset then removePreset") {
            val s = session("app {\n  defaults [app { port 1 }]\n}\n")
            s.run(op("addRule", "defaults", head = "Res"), op("removeRule", "defaults[1]")).last() shouldBe "app {\n  defaults [app { port 1 }]\n}\n"
            s.run(op("addRule", "defaults", head = "Res", at = "start"), op("removeRule", "defaults[0]")).last() shouldBe "app {\n  defaults [app { port 1 }]\n}\n"
            val t = session("app {\n  presets [a: app { port 1 }]\n}\n")
            t.run(op("addPreset", "presets", key = "b", head = "Res"), op("removePreset", "presets[\"b\"]")).last() shouldBe "app {\n  presets [a: app { port 1 }]\n}\n"
        }

        test("addOp then removeOp on an op record keeps the other op") {
            val s = session("app {\n  defaults [app { tags { append [\"a\"] } }]\n}\n")
            s.run(op("addOp", "defaults[0].tags", opName = "remove")).last() shouldBe "app {\n  defaults [app { tags { append [\"a\"], remove [] } }]\n}\n"
            s.run(op("removeOp", "defaults[0].tags{1}")).last() shouldBe "app {\n  defaults [app { tags { append [\"a\"] } }]\n}\n"
        }

        test("applyPreset then reset on a value, applyPreset then deactivate on an activation") {
            val s = session("app {\n  port 9\n}\n", composed = true)
            s.run(op("applyPreset", "res", preset = "big")).last() shouldBe "app {\n  port 9\n  res big {}\n}\n"
            s.run(op("reset", "res")).last() shouldBe "app {\n  port 9\n}\n"
            s.run(op("applyPreset", "hot", preset = "quick")).last() shouldBe "app {\n  port 9\n  quick {}\n}\n"
            s.run(op("deactivate", "hot")).last() shouldBe "app {\n  port 9\n}\n"
        }

        test("applyPreset on the root then switchRoot back to the root") {
            val s = session("svc {\n  port 9\n}\n", composed = true)
            s.run(op("applyPreset", "", preset = "fastSvc")).last() shouldBe "fastSvc {\n  port 9\n}\n"
            s.run(op("switchRoot", "", root = "svc")).last() shouldBe "svc {\n  port 9\n}\n"
        }

        test("a root that declares a quotation slot takes a root preset while the slot is unwritten; one that writes it takes none") {
            val s = session("app {\n  port 9\n}\n", composed = true)
            s.model().rootPresets.map { it.name } shouldBe listOf("fast", "fastSvc")
            s.run(op("applyPreset", "", preset = "fast")).last() shouldBe "fast {\n  port 9\n}\n"
            // A document in which the slot is written hosts rules (`docs/specs/presets-spec.md` §6.2).
            val t = session("app {\n  port 9\n  defaults [app { port 1 }]\n}\n", composed = true)
            t.model().rootPresets shouldBe emptyList()
            t.refused(op("applyPreset", "", preset = "fast")) shouldContain "targets root app, not the document's root"
        }

        test("switchRoot app→lib→app keeps the shared property and brings nothing back") {
            val s = session("app {\n  port 9\n}\n")
            s.run(op("switchRoot", "", root = "lib")).last() shouldBe "lib {\n  port 9\n}\n"
            s.run(op("switchRoot", "", root = "app")).last() shouldBe "app {\n  port 9\n}\n"
            val t = session("app {\n  port 9\n  debug true\n}\n")
            val plan = t.apply(op("switchRoot", "", root = "lib"))
            plan.dropped shouldBe listOf("debug")
            t.run(op("switchRoot", "", root = "app")).last() shouldBe "app {\n  port 9\n}\n"
        }
    }

    context("canonical round trips: the inverse leaves a stated form, not the original") {
        test("addElement into an unwritten list then removeElement leaves the empty list; reset closes it") {
            val s = session("app {}\n")
            s.run(op("addElement", "tags", literal = "\"a\""), op("removeElement", "tags[0]")).last() shouldBe "app {\n  tags []\n}\n"
            // See `docs/specs/visual-editor-edits.md` §3 for the shape of the block that the add opened.
            s.run(op("reset", "tags")).last() shouldBe "app {\n}\n"
        }

        test("addEntry into an unwritten map then removeElement leaves the empty map") {
            val s = session("app {}\n")
            s.run(op("addEntry", "env", key = "\"A\""), op("removeElement", "env[\"A\"]")).last() shouldBe "app {\n  env [:]\n}\n"
        }

        test("set then reset of the only property of an empty block leaves the opened block") {
            val s = session("app {}\n")
            s.run(op("set", "port", literal = "9"), op("reset", "port")).last() shouldBe "app {\n}\n"
        }

        test("activate then deactivate in an empty block leaves the opened block") {
            session("app {}\n").run(op("activate", "hot"), op("deactivate", "hot")).last() shouldBe "app {\n}\n"
        }

        test("own then reset on a composed list goes back to the inherited elements") {
            val s = session("app {}\n", composed = true)
            s.run(op("own", "tags")).last() shouldBe "app {\n  tags { reset [\"p\", \"q\"] }\n}\n"
            s.node("tags")!!.children.map { it.state } shouldContainExactly listOf(NodeState.SET_HERE, NodeState.SET_HERE)
            s.run(op("reset", "tags")).last() shouldBe "app {\n}\n"
            s.node("tags")!!.children.map { it.state } shouldContainExactly listOf(NodeState.INHERITED, NodeState.INHERITED)
        }

        test("switchBranch record→record→record keeps only what both branches declare, and says so") {
            val s = session("app {\n  store { cpu 3 }\n}\n")
            val away = s.apply(op("switchBranch", "store", branch = "Disk"))
            away.dropped shouldBe listOf("cpu")
            // `{}` is a key set that both records accept (`docs/specs/visual-editor-edits.md` §6.2,
            // "Branch switch and reuse").
            s.text shouldBe "app {\n  store Disk {}\n}\n"
            val back = s.apply(op("switchBranch", "store", branch = "Res"))
            back.dropped shouldBe null
            s.text shouldBe "app {\n  store Res {}\n}\n"
            s.node("store.cpu")!!.state shouldBe NodeState.INHERITED
        }

        test("addRule into an unwritten slot then removeRule leaves the empty slot") {
            val s = session("app {}\n")
            s.run(op("addRule", "defaults", head = "app"), op("removeRule", "defaults[0]")).last() shouldBe "app {\n  defaults []\n}\n"
            s.run(op("addPreset", "presets", key = "p", head = "app"), op("removePreset", "presets[\"p\"]")).last() shouldBe "app {\n  defaults []\n  presets [:]\n}\n"
        }

        test("addOp on a literal then removeOp leaves the literal as a seed op record") {
            val s = session("app {\n  defaults [app { tags [\"a\"] }]\n}\n")
            s.run(op("addOp", "defaults[0].tags", opName = "append")).last() shouldBe "app {\n  defaults [app { tags { seed [\"a\"], append [] } }]\n}\n"
            s.run(op("removeOp", "defaults[0].tags{1}")).last() shouldBe "app {\n  defaults [app { tags { seed [\"a\"] } }]\n}\n"
            s.node("defaults[0].tags")!!.children.map { it.name } shouldContainExactly listOf("seed")
            // The body keeps the space between its braces, which is an open question of
            // `docs/specs/visual-editor-edits.md` §3.
            s.run(op("removeOp", "defaults[0].tags{0}")).last() shouldBe "app {\n  defaults [app { }]\n}\n"
        }

        test("applyPreset then clearPreset on a value writes the bundle as the document's own") {
            val s = session("app {}\n", composed = true)
            s.run(op("applyPreset", "res", preset = "big"), op("clearPreset", "res")).last() shouldBe "app {\n  res {\n    cpu 8\n  }\n}\n"
            s.node("res.cpu")!!.state shouldBe NodeState.SET_HERE
            s.refused(op("clearPreset", "res")) shouldContain "applies no preset"
        }

        test("applyPreset then clearPreset on the root writes the preset's values at the top level") {
            val s = session("svc {\n  debug true\n}\n", composed = true)
            s.run(op("applyPreset", "", preset = "fastSvc"), op("clearPreset", "")).last() shouldBe "svc {\n  port 7070\n  debug true\n}\n"
        }
    }
})
