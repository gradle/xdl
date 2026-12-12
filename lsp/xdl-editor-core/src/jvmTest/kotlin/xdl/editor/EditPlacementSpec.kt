package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.editor.EditSession.Companion.op

/**
 * Where the planner puts an item, and the shape of the text it writes (`docs/specs/visual-editor-edits.md` §3 and
 * §7.3). The tests check them side by side at each position of a list, with comments around the items, and at
 * several line widths. The goldens check one placement each.
 */
class EditPlacementSpec : FunSpec({

    val schema = """
        record Res {
          cpu: Int = 1
          memory: Int = 512
        }

        root Host {
          host {
            defaults: [default]?
          }
        }

        root App {
          app {
            port: Int = 8080
            debug: Bool = false
            name: String?
            res: Res?
            tags: [String]?
            env: [String: String]?
            defaults: [default]?
          }
        }

        extension Hot for App {
          hot {
            interval: Int = 5
          }
        }
    """.trimIndent()

    fun session(config: String) = EditSession(listOf("app.xdls" to schema), config)

    /**
     * A defaults document that makes `res` inherited, so that a chain reaches its leaves
     * (`docs/specs/visual-editor-edits.md` §6.2 and §7.6).
     */
    val host = Triple("host.xdl", "plugin", "host {\n  defaults [app { res { memory 1024 } }]\n}\n")

    context("the same op at every position") {
        test("addElement after index 0, 1 and 2 of a three-element list") {
            for ((i, expected) in listOf("[\"a\", \"x\", \"b\", \"c\"]", "[\"a\", \"b\", \"x\", \"c\"]", "[\"a\", \"b\", \"c\", \"x\"]").withIndex()) {
                val s = session("app {\n  tags [\"a\", \"b\", \"c\"]\n}\n")
                s.apply(op("addElement", "tags", index = i, literal = "\"x\"")).select shouldBe "tags[${i + 1}]"
                s.text shouldBe "app {\n  tags $expected\n}\n"
            }
        }

        test("addElement at the start and the end, on a one-element and an empty list") {
            val one = session("app {\n  tags [\"a\"]\n}\n")
            one.apply(op("addElement", "tags", at = "start", literal = "\"x\"")).select shouldBe "tags[0]"
            one.text shouldBe "app {\n  tags [\"x\", \"a\"]\n}\n"
            one.apply(op("addElement", "tags", index = 1, literal = "\"y\"")).select shouldBe "tags[2]"
            one.text shouldBe "app {\n  tags [\"x\", \"a\", \"y\"]\n}\n"
            val empty = session("app {\n  tags []\n}\n")
            empty.refused(op("addElement", "tags", index = 0, literal = "\"x\"")) shouldContain "it has no live elements"
            empty.apply(op("addElement", "tags", at = "start", literal = "\"x\"")).select shouldBe "tags[0]"
            empty.text shouldBe "app {\n  tags [\"x\"]\n}\n"
            empty.apply(op("addElement", "tags", literal = "\"y\"")).select shouldBe "tags[1]"
            empty.text shouldBe "app {\n  tags [\"x\", \"y\"]\n}\n"
            session("app {\n  tags [\"a\"]\n}\n").refused(op("addElement", "tags", index = 1, literal = "\"x\"")) shouldContain "has no element 1 to add after; its live elements are 0..0"
        }

        test("removeElement at the first, a middle and the last position of an inline list") {
            for ((i, expected) in listOf("[\"b\", \"c\"]", "[\"a\", \"c\"]", "[\"a\", \"b\"]").withIndex()) {
                val s = session("app {\n  tags [\"a\", \"b\", \"c\"]\n}\n")
                // See `EditPlanner.afterRemove` for the node that a removal selects.
                s.apply(op("removeElement", "tags[$i]")).select shouldBe if (i < 2) "tags[$i]" else "tags"
                s.text shouldBe "app {\n  tags $expected\n}\n"
            }
            val one = session("app {\n  tags [\"a\"]\n}\n")
            one.apply(op("removeElement", "tags[0]"))
            one.text shouldBe "app {\n  tags []\n}\n"
        }

        test("moveElement from every index to every other index of a three-element list") {
            val letters = listOf("\"a\"", "\"b\"", "\"c\"")
            for (i in 0..2) for (j in 0..2) {
                if (i == j) continue
                val s = session("app {\n  tags [\"a\", \"b\", \"c\"]\n}\n")
                s.apply(op("moveElement", "tags[$i]", index = j)).select shouldBe "tags[$j]"
                val expected = letters.toMutableList().also { it.add(j, it.removeAt(i)) }
                s.node("tags")!!.children.map { it.value } shouldContainExactly expected
                s.text shouldBe "app {\n  tags ${expected.joinToString(", ", "[", "]")}\n}\n"
            }
            session("app {\n  tags [\"a\", \"b\"]\n}\n").refused(op("moveElement", "tags[1]", index = 1)) shouldContain "is already at 1"
        }

        test("a property inserted first, between and last among written siblings, in declaration order") {
            val s = session("app {\n  debug true\n  res {}\n}\n")
            s.apply(op("set", "port", literal = "1"))
            s.text shouldBe "app {\n  port 1\n  debug true\n  res {}\n}\n"
            s.apply(op("set", "name", literal = "\"n\""))
            s.text shouldBe "app {\n  port 1\n  debug true\n  name \"n\"\n  res {}\n}\n"
            s.apply(op("set", "tags", literal = "[]"))
            s.text shouldBe "app {\n  port 1\n  debug true\n  name \"n\"\n  res {}\n  tags []\n}\n"
            s.apply(op("activate", "hot"))
            s.text shouldBe "app {\n  port 1\n  debug true\n  name \"n\"\n  res {}\n  tags []\n  hot {}\n}\n"
        }

        test("a property written out of declaration order is left where it is, and the next one goes after its predecessor") {
            val s = session("app {\n  res {}\n  port 1\n}\n")
            s.apply(op("set", "debug", literal = "true"))
            // `port` is the written sibling nearest `debug` before it in declaration order
            // (`docs/specs/visual-editor-edits.md` §3).
            s.text shouldBe "app {\n  res {}\n  port 1\n  debug true\n}\n"
        }
    }

    context("comments survive") {
        test("an insertion before a sibling goes above its comment run; after one, past its trailing comment") {
            val s = session("app {\n  // about res\n  /// res docs\n  res {} // trailing\n}\n")
            s.apply(op("set", "port", literal = "1"))
            s.text shouldBe "app {\n  port 1\n  // about res\n  /// res docs\n  res {} // trailing\n}\n"
            s.apply(op("set", "tags", literal = "[]"))
            s.text shouldBe "app {\n  port 1\n  // about res\n  /// res docs\n  res {} // trailing\n  tags []\n}\n"
        }

        test("reset deletes the property's `///` run and trailing comment, and leaves a `//` line above it") {
            val s = session("app {\n  // a note\n  /// docs\n  port 1 // why\n  debug true\n}\n")
            s.apply(op("reset", "port"))
            s.text shouldBe "app {\n  // a note\n  debug true\n}\n"
        }

        test("a comment inside a kept record value survives a branch-like rewrite: set of a leaf keeps the rest verbatim") {
            val s = session("app {\n  res {\n    // keep me\n    cpu 1 // and me\n    memory 2\n  }\n}\n")
            s.apply(op("set", "res.memory", literal = "3"))
            s.text shouldBe "app {\n  res {\n    // keep me\n    cpu 1 // and me\n    memory 3\n  }\n}\n"
            s.apply(op("reset", "res.cpu"))
            s.text shouldBe "app {\n  res {\n    // keep me\n    memory 3\n  }\n}\n"
        }

        test("element ops in a multi-line list keep the other items' comments") {
            val s = session("app {\n  tags [\n    // first\n    \"a\", // a\n    /// b docs\n    \"b\",\n  ]\n}\n")
            s.apply(op("removeElement", "tags[0]"))
            s.text shouldBe "app {\n  tags [\n    // first\n    /// b docs\n    \"b\",\n  ]\n}\n"
            // `// first` now heads the comment run of `"b"` (`docs/specs/visual-editor-edits.md` §3).
            s.apply(op("addElement", "tags", at = "start", literal = "\"z\""))
            s.text shouldBe "app {\n  tags [\n    \"z\"\n    // first\n    /// b docs\n    \"b\",\n  ]\n}\n"
            // `"b"` has a `///` run, and a `//` line above it (`docs/specs/visual-editor-edits.md` §7.3,
            // "Removing").
            s.apply(op("removeElement", "tags[1]"))
            s.text shouldBe "app {\n  tags [\n    \"z\"\n    // first\n  ]\n}\n"
        }

        test("a map entry's key is renamed in place; its value and trailing comment stay") {
            val s = session("app {\n  env [\n    A: \"1\", // one\n    B: \"2\"\n  ]\n}\n")
            s.apply(op("renameKey", "env[\"A\"]", key = "\"AA\""))
            s.text shouldBe "app {\n  env [\n    AA: \"1\", // one\n    B: \"2\"\n  ]\n}\n"
        }

        test("a rule removed from a multi-line slot takes its `///` docs with it, the neighbours keep theirs") {
            val s = session("app {\n  defaults [\n    /// one\n    app { port 1 }\n    /// two\n    Res { cpu 2 }\n  ]\n}\n")
            s.apply(op("removeRule", "defaults[0]"))
            s.text shouldBe "app {\n  defaults [\n    /// two\n    Res { cpu 2 }\n  ]\n}\n"
            s.apply(op("addRule", "defaults", head = "app", at = "start"))
            s.text shouldBe "app {\n  defaults [\n    app {}\n    /// two\n    Res { cpu 2 }\n  ]\n}\n"
        }
    }

    context("the line width") {
        test("a one-line block stays one line while it fits, and is rewritten one property per line past the width") {
            val fits = session("app { port 1 }\n")
            fits.apply(op("set", "debug", literal = "true", lineWidth = 40))
            fits.text shouldBe "app { port 1, debug true }\n"
            val wraps = session("app { port 1 }\n")
            wraps.apply(op("set", "debug", literal = "true", lineWidth = 20))
            wraps.text shouldBe "app {\n  port 1\n  debug true\n}\n"
        }

        test("a value replaced in a one-line block past the width rewrites the block") {
            val s = session("app { port 1, name \"n\" }\n")
            s.apply(op("set", "name", literal = "\"a much longer name than before\"", lineWidth = 30))
            s.text shouldBe "app {\n  port 1\n  name \"a much longer name than before\"\n}\n"
        }

        test("an item added to a one-line list past the width lays the list out one item per line") {
            val s = session("app {\n  tags [\"aaaa\", \"bbbb\"]\n}\n")
            s.apply(op("addElement", "tags", literal = "\"cccc\"", lineWidth = 24))
            s.text shouldBe "app {\n  tags [\n    \"aaaa\"\n    \"bbbb\"\n    \"cccc\"\n  ]\n}\n"
            // A width that the line fits, on a list that is multi-line now
            // (`docs/specs/visual-editor-edits.md` §7.3).
            s.apply(op("addElement", "tags", literal = "\"d\"", lineWidth = 200))
            s.text shouldBe "app {\n  tags [\n    \"aaaa\"\n    \"bbbb\"\n    \"cccc\"\n    \"d\"\n  ]\n}\n"
        }

        test("a scaffolded chain is one line when it fits and multi-line past the width") {
            val fits = EditSession(listOf("app.xdls" to schema), "app {}\n", listOf(host))
            fits.apply(op("set", "res.cpu", literal = "2", lineWidth = 100))
            fits.text shouldBe "app {\n  res { cpu 2 }\n}\n"
            val wraps = EditSession(listOf("app.xdls" to schema), "app {}\n", listOf(host))
            wraps.apply(op("set", "res.cpu", literal = "2", lineWidth = 14))
            wraps.text shouldBe "app {\n  res {\n    cpu 2\n  }\n}\n"
        }

        test("a literal turned into a one-line op record follows the width; the default width is 100") {
            val s = session("app {\n  defaults [app { tags [\"a\"] }]\n}\n")
            s.apply(op("addOp", "defaults[0].tags", opName = "append", lineWidth = 30))
            s.text shouldBe "app {\n  defaults [app { tags {\n    seed [\"a\"]\n    append []\n  } }]\n}\n"
            val wide = session("app {\n  name \"${"x".repeat(80)}\"\n}\n")
            wide.apply(op("set", "port", literal = "1"))
            // A block that is multi-line already.
            wide.text shouldBe "app {\n  port 1\n  name \"${"x".repeat(80)}\"\n}\n"
            val oneLine = session("app { name \"${"x".repeat(80)}\" }\n")
            oneLine.apply(op("set", "port", literal = "123456789"))
            oneLine.text shouldBe "app {\n  port 123456789\n  name \"${"x".repeat(80)}\"\n}\n"
        }
    }
})
