package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.editor.EditSession.Companion.op
import xdl.editor.model.NodeState

/**
 * Presets at each invocation position (`docs/specs/visual-editor-edits.md` §8.3c and §9,
 * `docs/specs/visual-editor-model.md` §9), crossed with a change to their definition while they are invoked, and
 * with depth. In a `self` session, the document hosts its own presets, as a settings file does. A change to a
 * definition then shows at its invocation in the same model.
 */
class PresetMatrixSpec : FunSpec({

    val schema = """
        record Res {
          cpu: Int = 1
          memory: Int = 512
        }

        record Disk {
          size: Int = 10
        }

        type Storage = Res | Disk

        root App {
          app {
            port: Int = 8080
            res: Res?
            store: Storage?
            presets: [String: default]?
          }
        }

        root Svc {
          svc {
            port: Int = 1
            res: Res?
          }
        }

        extension Hot for App & Svc {
          hot {
            interval: Int = 5
          }
        }
    """.trimIndent()

    val settings = Triple("settings.xdl", "settings", """
        app {
          presets [
            fast: svc { port 7070 }
            big: Res { cpu 8 }
            small: Res { memory 256 }
            bigDisk: Disk { size 100 }
            quick: hot { interval 1 }
            slow: hot { interval 9 }
            inner: Res { cpu 8 }
            mid: svc { res inner {} }
            outer: mid {}
            withHot: svc { quick {} }
            top: withHot {}
          ]
        }
    """.trimIndent() + "\n")

    fun hosted(config: String) = EditSession(listOf("app.xdls" to schema), config, listOf(settings))
    fun self(config: String) = EditSession(listOf("app.xdls" to schema), config)

    context("value position") {
        test("apply, swap to another preset of the same record, swap to another branch's preset, clear") {
            val s = hosted("svc {}\n")
            s.node("res")!!.presets.map { it.name } shouldContainExactly listOf("big", "small", "inner")
            s.apply(op("applyPreset", "res", preset = "big")).dropped shouldBe emptyList()
            s.node("res.cpu")!!.value shouldBe "8"
            s.apply(op("applyPreset", "res", preset = "small")).dropped shouldBe emptyList()
            s.text shouldBe "svc {\n  res small {}\n}\n"
            s.node("res.cpu")!!.value shouldBe "1"
            s.node("res.memory")!!.value shouldBe "256"
            s.refused(op("applyPreset", "res", preset = "small")) shouldContain "already applies preset 'small'"
            s.refused(op("applyPreset", "res", preset = "bigDisk")) shouldBe "preset 'bigDisk' targets record Disk, not 'res'"
            s.refused(op("applyPreset", "res", preset = "nope")) shouldBe "no preset 'nope' applies to 'res'; its presets are big, small, inner"
            s.apply(op("clearPreset", "res"))
            s.text shouldBe "svc {\n  res {\n    memory 256\n  }\n}\n"
        }

        test("a union value: a preset of each record branch applied in turn keeps the overrides that fit") {
            val s = hosted("app {\n  store { cpu 3, memory 9 }\n}\n")
            s.node("store")!!.presets.map { it.name } shouldContainExactly listOf("big", "small", "bigDisk", "inner")
            val toRes = s.apply(op("applyPreset", "store", preset = "big"))
            toRes.dropped shouldBe emptyList()
            s.text shouldBe "app {\n  store big { cpu 3, memory 9 }\n}\n"
            val toDisk = s.apply(op("applyPreset", "store", preset = "bigDisk"))
            toDisk.dropped shouldBe listOf("cpu", "memory")
            s.text shouldBe "app {\n  store bigDisk {}\n}\n"
            s.node("store")!!.branch shouldBe "Disk"
            s.apply(op("set", "store.size", literal = "7"))
            s.node("store")!!.presetApplied shouldBe "bigDisk"
            s.apply(op("clearPreset", "store"))
            s.node("store")!!.branch shouldBe "Disk"
            s.text shouldBe "app {\n  store {\n    size 7\n  }\n}\n"
        }
    }

    context("activation position") {
        test("apply, swap, set inside, clear, deactivate, and the plain activation's presets") {
            val s = hosted("app {}\n")
            s.node("hot")!!.presets.map { it.name } shouldContainExactly listOf("quick", "slow")
            s.apply(op("applyPreset", "hot", preset = "quick"))
            s.apply(op("applyPreset", "hot", preset = "slow"))
            s.text shouldBe "app {\n  slow {}\n}\n"
            s.node("hot.interval")!!.value shouldBe "9"
            s.apply(op("set", "hot.interval", literal = "2"))
            s.text shouldBe "app {\n  slow {\n    interval 2\n  }\n}\n"
            s.apply(op("clearPreset", "hot"))
            s.text shouldBe "app {\n  hot {\n    interval 2\n  }\n}\n"
            s.node("hot")!!.presets.map { it.name } shouldContainExactly listOf("quick", "slow")
            s.apply(op("applyPreset", "hot", preset = "quick"))
            s.apply(op("deactivate", "hot"))
            s.node("hot")!!.state shouldBe NodeState.AVAILABLE
            s.text shouldBe "app {\n}\n"
        }
    }

    context("root position") {
        test("apply, override under it, swap to a preset of another root, clear, and what each drops") {
            val s = hosted("svc {\n  port 1\n}\n")
            s.model().rootPresets.map { it.name } shouldContainExactly listOf("fast", "mid", "outer", "withHot", "top")
            s.apply(op("applyPreset", "", preset = "fast")).dropped shouldBe emptyList()
            s.node("port")!!.value shouldBe "1"
            s.apply(op("reset", "port"))
            s.node("port")!!.value shouldBe "7070"
            s.apply(op("applyPreset", "", preset = "mid"))
            s.text shouldBe "mid {\n}\n"
            s.node("res.cpu")!!.value shouldBe "8"
            s.node("res.cpu")!!.source!!.preset shouldBe "inner"
            // The leaf `res.cpu` comes from the nested invocation of `inner` (`docs/specs/visual-editor-edits.md`
            // §9.1).
            s.apply(op("clearPreset", ""))
            s.text shouldBe "svc {\n  res { cpu 8 }\n}\n"
            s.node("res")!!.presetApplied shouldBe null
            s.node("res.cpu")!!.state shouldBe NodeState.SET_HERE
        }
    }

    context("a preset's definition changed while invoked") {
        test("renaming an invoked preset is refused: its invocation would stop resolving") {
            val s = self("app {\n  presets [big: Res { cpu 8 }]\n  res big {}\n}\n")
            s.node("res")!!.presetApplied shouldBe "big"
            s.node("res.cpu")!!.value shouldBe "8"
            val reason = s.refused(op("renameKey", "presets[\"big\"]", key = "bigger"))
            reason shouldContain "res"
        }

        test("removing an invoked preset is refused for the same reason; the invocation is reset first") {
            val s = self("app {\n  presets [big: Res { cpu 8 }]\n  res big {}\n}\n")
            s.refused(op("removePreset", "presets[\"big\"]")) shouldContain "res"
            s.apply(op("reset", "res"))
            s.apply(op("removePreset", "presets[\"big\"]"))
            s.text shouldBe "app {\n  presets [:]\n}\n"
        }

        test("changing an invoked preset's head to another record is refused; to a preset of the same record it resolves through") {
            val s = self("app {\n  presets [\n    big: Res { cpu 8 }\n    huge: Res { cpu 16 }\n  ]\n  res big {}\n}\n")
            s.refused(op("setHead", "presets[\"big\"]", head = "Disk")) shouldContain "res"
            s.apply(op("setHead", "presets[\"big\"]", head = "huge")).dropped shouldBe emptyList()
            s.node("presets[\"big\"]")!!.rule!!.target!!.via shouldBe "huge"
            s.node("res.cpu")!!.value shouldBe "8"
            s.node("res.cpu")!!.source!!.preset shouldBe "big"
        }

        test("a preset whose head names a preset that is gone has a problem, and its invocation shows it") {
            val s = self("app {\n  presets [\n    base: Res { cpu 8 }\n    big: base {}\n  ]\n}\n")
            s.apply(op("removePreset", "presets[\"base\"]"))
            s.node("presets[\"big\"]")!!.rule!!.target shouldBe null
            s.node("presets[\"big\"]")!!.rule!!.problem.shouldNotBeNull() shouldContain "base"
            s.node("res")!!.presets.map { it.name } shouldBe emptyList()
            s.refused(op("applyPreset", "res", preset = "big")) shouldContain "no preset 'big' applies to 'res'"
        }
    }

    context("depth") {
        test("a preset invoked inside a preset inside a preset: the leaf names the innermost, the activation the one that makes it") {
            val s = hosted("outer {}\n")
            s.node("")!!.presetApplied shouldBe "outer"
            s.node("res")!!.state shouldBe NodeState.INHERITED
            s.node("res")!!.presetApplied shouldBe null
            // The document does not invoke `inner` at `res` (`docs/specs/visual-editor-model.md` §9).
            s.node("res")!!.invokedPreset?.name shouldBe "inner"
            s.node("res.cpu")!!.value shouldBe "8"
            s.node("res.cpu")!!.source!!.preset shouldBe "inner"
            val t = hosted("top {}\n")
            t.node("hot")!!.state shouldBe NodeState.ACTIVE
            t.node("hot")!!.activatedBy!!.preset shouldBe "quick"
            t.node("hot.interval")!!.value shouldBe "1"
            t.refused(op("deactivate", "hot")) shouldContain "activated by preset 'quick' through root preset 'top'"
            t.node("hot")!!.presets.map { it.name } shouldBe emptyList()
            // The activation of `hot` comes from the nested invocation of `quick` (`docs/specs/visual-editor-edits.md`
            // §9.1).
            t.apply(op("clearPreset", ""))
            t.text shouldBe "svc {\n  hot { interval 1 }\n}\n"
            t.node("hot")!!.presetApplied shouldBe null
            t.node("hot")!!.activatedBy shouldBe null
            t.node("hot.interval")!!.state shouldBe NodeState.SET_HERE
            t.apply(op("deactivate", "hot"))
            t.node("hot")!!.state shouldBe NodeState.AVAILABLE
        }

        test("the own-key and cycle refusals at depth three") {
            val s = self("app {\n  presets [\n    a: app {}\n    b: a {}\n    c: b {}\n    d: c {}\n  ]\n}\n")
            s.node("presets[\"d\"]")!!.rule!!.target!!.via shouldBe "c"
            s.refused(op("setHead", "presets[\"a\"]", head = "d")) shouldBe "'d' would form a cycle: a → d → c → b → a"
            s.refused(op("setHead", "presets[\"a\"]", head = "a")) shouldContain "cannot be its own head"
            s.refused(op("addPreset", "presets", key = "e", head = "e")) shouldContain "cannot be its own head"
            s.node("presets")!!.heads.map { it.spelling } shouldContainExactly listOf("app", "svc", "hot", "Disk", "Res", "a", "b", "c", "d")
            s.apply(op("addPreset", "presets", key = "e", head = "d"))
            s.node("presets[\"e\"]")!!.rule!!.target!!.via shouldBe "d"
            s.refused(op("setHead", "presets[\"b\"]", head = "e")) shouldBe "'e' would form a cycle: b → e → d → c → b"
        }
    }
})
