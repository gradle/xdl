package xdl.lsp.client

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

/**
 * The command-line parse of [Args] and the writer and probe of [Json]. `ExportFormatGateSpec` and
 * `RoundTripSpec` check the failure channel end to end.
 */
class ArgsAndJsonSpec : FunSpec({

    context("Args.parse") {

        test("validate with files and --root") {
            Args.parse(arrayOf("validate", "a.xdl", "b.xdls")) shouldBe Args("validate", listOf("a.xdl", "b.xdls"), null)
            Args.parse(arrayOf("validate", "--root", "/ws", "a.xdl")) shouldBe Args("validate", listOf("a.xdl"), "/ws")
        }

        test("JSON export verbs take exactly one file") {
            Args.parse(arrayOf("effective", "--root", "/ws", "a.xdl")) shouldBe Args("effective", listOf("a.xdl"), "/ws")
            Args.parse(arrayOf("explain", "a.xdl")) shouldBe Args("explain", listOf("a.xdl"), null)
            Args.parse(arrayOf("catalog", "a.xdl")) shouldBe Args("catalog", listOf("a.xdl"), null)
            Args.parse(arrayOf("effective")).shouldBeNull()
            Args.parse(arrayOf("effective", "a.xdl", "b.xdl")).shouldBeNull()
        }

        test("list-scripts requires --root and takes no files") {
            Args.parse(arrayOf("list-scripts", "--root", "/ws")) shouldBe Args("list-scripts", emptyList(), "/ws")
            Args.parse(arrayOf("list-scripts")).shouldBeNull()
            Args.parse(arrayOf("list-scripts", "--root", "/ws", "a.xdl")).shouldBeNull()
        }

        test("rejects missing command / no files / dangling --root") {
            Args.parse(arrayOf()).shouldBeNull()
            Args.parse(arrayOf("validate")).shouldBeNull()
            Args.parse(arrayOf("frobnicate", "a.xdl")).shouldBeNull()
            Args.parse(arrayOf("validate", "--root")).shouldBeNull()
        }

        test("model takes one file, with --dump and --node") {
            Args.parse(arrayOf("model", "--dump", "--node", "port", "a.xdl")) shouldBe
                Args("model", listOf("a.xdl"), null, flags = setOf("--dump"), node = "port")
            Args.parse(arrayOf("model")).shouldBeNull()
            Args.parse(arrayOf("model", "--dry-run", "a.xdl")).shouldBeNull() // an option of `edit`
        }

        test("edit takes a file, the ops and an optional textSha, with options before the verb too") {
            Args.parse(arrayOf("--root", "/ws", "edit", "--dry-run", "a.xdl", "{}")) shouldBe
                Args("edit", listOf("a.xdl"), "/ws", listOf("{}"), setOf("--dry-run"))
            Args.parse(arrayOf("edit", "a.xdl", "{}", "abc")) shouldBe Args("edit", listOf("a.xdl"), null, listOf("{}", "abc"))
            Args.parse(arrayOf("edit", "a.xdl")).shouldBeNull()                  // no ops
            Args.parse(arrayOf("edit", "--node", "x", "a.xdl", "{}")).shouldBeNull() // an option of `model`
        }

        test("undo takes a file and the resultSha") {
            Args.parse(arrayOf("undo", "a.xdl", "abc")) shouldBe Args("undo", listOf("a.xdl"), null, listOf("abc"))
            Args.parse(arrayOf("undo", "a.xdl")).shouldBeNull()
        }
    }

    context("Json") {

        test("string escapes quotes, backslashes, and control chars") {
            Json.string("a\"b\\c") shouldBe "\"a\\\"b\\\\c\""
            Json.string("line\nbreak") shouldBe "\"line\\nbreak\""
        }

        test("string keeps a multi-line order-conflict message on one escaped line") {
            // The message of an order conflict, which has several lines
            // (`docs/specs/map-ordering-spec.md` §2). `toJson` in `Main.kt` writes each message with
            // `Json.string`, and the output keeps one diagnostic on each line (see `Json`).
            val message = "map 'versions' has no defined entry order: \"a\" → \"b\" → \"a\" forms a cycle:\n" +
                "  plugin-a requires \"a\" before \"b\"\n" +
                "  plugin-b requires \"b\" before \"a\"\n" +
                "the contributors are incomparable (same layer, no dependency edge between them)"
            val json = Json.string(message)
            json shouldNotContain "\n"
            json.split("\\n").size shouldBe 4
        }

        test("array of zero and many") {
            Json.array(emptyList()) shouldBe "[]"
            Json.array(listOf("{}", "{}")) shouldBe "[\n  {},\n  {}\n]"
        }

        test("obj omits null fields") {
            Json.obj("a" to "1", "b" to null, "c" to "3") shouldBe "{\"a\": 1, \"c\": 3}"
        }

        test("formatOf reads the leading marker, and only the leading marker") {
            // The first payload is in the shape the server renders; see `Json.formatOf`.
            Json.formatOf("{\n  \"format\": 1,\n  \"blockName\": \"webApp\"\n}") shouldBe 1
            Json.formatOf("  \n{\"format\":42, \"error\": \"x\"}") shouldBe 42
            Json.formatOf("{\n  \"format\": 7\n}") shouldBe 7

            // Shapes that read as no marker; see `Json.formatOf`.
            Json.formatOf("{\n  \"blockName\": \"webApp\"\n}").shouldBeNull()    // a server older than the marker
            Json.formatOf("{\"blockName\": \"x\", \"format\": 1}").shouldBeNull() // the marker not first
            Json.formatOf("{\"format\": \"1\"}").shouldBeNull()                 // a quoted number
            Json.formatOf("[\"settings.gradle.xdl\"]").shouldBeNull()          // an older server's `list-scripts`
            Json.formatOf("").shouldBeNull()                                    // an empty answer
        }
    }
})
