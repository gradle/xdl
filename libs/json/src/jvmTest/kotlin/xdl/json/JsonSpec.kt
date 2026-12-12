package xdl.json

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The contract of [Json] by example: the bytes [Json.render] writes, the classification of a number, the
 * grammar [Json.parse] accepts and the offset it reports. The renderer's expectations are literal text, so
 * that a change to the bytes fails here before it changes a stored content address; see [Json]. The laws over
 * generated values are in [JsonRoundTripSpec].
 *
 * The forms that [Json.parse] rejects in the tests of the grammar's strictness are outside the grammar of RFC 8259.
 * See [Json.parse] for why it accepts no extension. The depth cap is an implementation limit; see `MAX_DEPTH` in
 * `Json.kt`.
 */
class JsonSpec : FunSpec({

    context("renderer byte pins") {
        test("object fields render in producer order — never sorted") {
            val obj = Json.Obj(listOf("z" to Json.Num(1), "a" to Json.Num(2), "m" to Json.Num(3)))
            obj.render() shouldBe
                """
                {
                  "z": 1,
                  "a": 2,
                  "m": 3
                }
                """.trimIndent()
        }

        test("scalars render in their canonical forms") {
            Json.Num(0).render() shouldBe "0"
            Json.Num(-7).render() shouldBe "-7"
            Json.Num(8).render() shouldBe "8"
            Json.Num(Long.MAX_VALUE).render() shouldBe "9223372036854775807"
            Json.Num(Long.MIN_VALUE).render() shouldBe "-9223372036854775808"
            Json.Bool(true).render() shouldBe "true"
            Json.Bool(false).render() shouldBe "false"
            Json.Null.render() shouldBe "null"
            Json.Str("").render() shouldBe "\"\""
            Json.Str("plain").render() shouldBe "\"plain\""
        }

        test("strings escape quote, backslash and the named controls; other controls go to u-escapes; the rest passes through raw") {
            val ctrl = Char(0x01)
            val del = Char(0x7f)
            val rendered = Json.Str("q\" b\\ n\n r\r t\t c$ctrl d$del é").render()
            rendered shouldBe "\"q\\\" b\\\\ n\\n r\\r t\\t c\\u0001 d$del é\""
        }

        test("object keys are escaped like string values") {
            Json.Obj(listOf("a\"b\\c" to Json.Num(1))).render() shouldBe "{\n  \"a\\\"b\\\\c\": 1\n}"
        }

        test("empty containers render inline") {
            Json.Obj(emptyList()).render() shouldBe "{}"
            Json.Arr(emptyList()).render() shouldBe "[]"
            Json.Obj(listOf("o" to Json.Obj(emptyList()), "a" to Json.Arr(emptyList()))).render() shouldBe
                """
                {
                  "o": {},
                  "a": []
                }
                """.trimIndent()
        }

        test("nested containers indent two spaces per level") {
            val obj = Json.Obj(
                listOf(
                    "formatVersion" to Json.Num(8),
                    "build" to Json.Obj(listOf("path" to Json.Str(":"), "rootDir" to Json.Str("/a/b"))),
                    "project" to Json.Null,
                    "selectors" to Json.Arr(
                        listOf(
                            Json.Obj(listOf("role" to Json.Str("config"), "glob" to Json.Arr(listOf(Json.Str("*.xdl"))))),
                            Json.Obj(listOf("role" to Json.Str("source"), "readOnly" to Json.Bool(false))),
                        ),
                    ),
                ),
            )
            obj.render() shouldBe
                """
                {
                  "formatVersion": 8,
                  "build": {
                    "path": ":",
                    "rootDir": "/a/b"
                  },
                  "project": null,
                  "selectors": [
                    {
                      "role": "config",
                      "glob": [
                        "*.xdl"
                      ]
                    },
                    {
                      "role": "source",
                      "readOnly": false
                    }
                  ]
                }
                """.trimIndent()
        }
    }

    context("the two-node number model") {
        test("an integral literal parses as Num") {
            Json.parse("0") shouldBe Json.Num(0)
            Json.parse("1") shouldBe Json.Num(1)
            Json.parse("-3") shouldBe Json.Num(-3)
            Json.parse("9223372036854775807") shouldBe Json.Num(Long.MAX_VALUE)
            Json.parse("-9223372036854775808") shouldBe Json.Num(Long.MIN_VALUE)
        }

        test("a fractional or exponent-bearing literal parses as Real") {
            // The classification and the strictness of the accessors are at `Json`.
            Json.parse("1.5") shouldBe Json.Real(1.5)
            Json.parse("1.9") shouldBe Json.Real(1.9)
            Json.parse("-1.9") shouldBe Json.Real(-1.9)
            Json.parse("2e3") shouldBe Json.Real(2000.0)
            Json.parse("1E-2") shouldBe Json.Real(0.01)
            Json.parse("1.9").intOrNull() shouldBe null
        }

        test("an integral literal outside Long's range parses as Real") {
            Json.parse("9223372036854775808") shouldBe Json.Real(9.223372036854776E18)
            Json.parse("-9223372036854775809") shouldBe Json.Real(-9.223372036854776E18)
            Json.parse("9223372036854775808").longOrNull() shouldBe null
        }

        test("a non-finite Real is unconstructible") {
            shouldThrow<IllegalArgumentException> { Json.Real(Double.NaN) }
            shouldThrow<IllegalArgumentException> { Json.Real(Double.POSITIVE_INFINITY) }
            shouldThrow<IllegalArgumentException> { Json.Real(Double.NEGATIVE_INFINITY) }
        }

        test("a literal overflowing to a non-finite value is a located parse error") {
            // See `JsonParser.parseNumber` for why the check is there and not in `Json.Real`.
            shouldThrow<JsonParseException> { Json.parse("1e999") }.message shouldBe
                "JSON at offset 5: number '1e999' overflows to Infinity; JSON has no non-finite literal"
            shouldThrow<JsonParseException> { Json.parse("-1e999") }.message shouldBe
                "JSON at offset 6: number '-1e999' overflows to -Infinity; JSON has no non-finite literal"
            shouldThrow<JsonParseException> { Json.parse("""{ "a": 1e999 }""") }
        }

        test("a whole-valued Real renders bare — never with a trailing .0") {
            Json.Real(1.0).render() shouldBe "1"
            Json.Real(0.0).render() shouldBe "0"
            Json.Real(-7.0).render() shouldBe "-7"
            Json.Real(1.5).render() shouldBe "1.5"
            Json.Real(-1.9).render() shouldBe "-1.9"
        }

        test("negative zero keeps its sign through render and parse") {
            // See `formatReal` in `Json.kt`.
            Json.Real(-0.0).render() shouldBe "-0.0"
            val reparsed = Json.parse("-0.0")
            reparsed shouldBe Json.Real(-0.0)
            (reparsed as Json.Real).value.toRawBits() shouldBe (-0.0).toRawBits()
        }

        test("number accessors state their own strictness") {
            Json.Num(3).longOrNull() shouldBe 3L
            Json.Num(3).intOrNull() shouldBe 3
            Json.Num(3).doubleOrNull() shouldBe 3.0
            Json.Real(1.5).longOrNull() shouldBe null
            Json.Real(1.5).intOrNull() shouldBe null
            Json.Real(1.5).doubleOrNull() shouldBe 1.5
            Json.Str("3").longOrNull() shouldBe null
            Json.Str("3").doubleOrNull() shouldBe null
            Json.Bool(true).doubleOrNull() shouldBe null
        }
    }

    context("parser") {
        test("parses a nested document of every value kind") {
            val json = Json.parse(
                """
                { "kind": "build-scripts",
                  "n": 1, "f": 1.5, "neg": -3,
                  "flag": true, "off": false, "nothing": null,
                  "build": { "path": ":", "rootDir": "/a/b" },
                  "selectors": [ {"role": "config"}, {"role": "source"} ] }
                """.trimIndent(),
            )
            val obj = json as Json.Obj
            obj["kind"]?.stringOrNull() shouldBe "build-scripts"
            obj["n"]?.intOrNull() shouldBe 1
            obj["f"]?.doubleOrNull() shouldBe 1.5
            obj["neg"]?.intOrNull() shouldBe -3
            obj["flag"]?.boolOrNull() shouldBe true
            obj["off"]?.boolOrNull() shouldBe false
            obj["nothing"] shouldBe Json.Null
            (obj["build"] as Json.Obj)["rootDir"]?.stringOrNull() shouldBe "/a/b"
            obj["selectors"]!!.arrayItems().size shouldBe 2
        }

        test("field order survives the parse") {
            val obj = Json.parse("""{ "z": 1, "a": 2, "m": 3 }""") as Json.Obj
            obj.entries.map { it.first } shouldBe listOf("z", "a", "m")
        }

        test("a duplicate key is preserved and read first-wins") {
            val obj = Json.parse("""{ "a": 1, "b": 2, "a": 3 }""") as Json.Obj
            obj.entries.map { it.first } shouldBe listOf("a", "b", "a")
            obj["a"] shouldBe Json.Num(1)
        }

        test("handles empty object and array") {
            (Json.parse("{}") as Json.Obj).entries.size shouldBe 0
            (Json.parse("[]") as Json.Arr).items.size shouldBe 0
        }

        test("round-trips render through parse") {
            val obj = Json.Obj(
                listOf(
                    "formatVersion" to Json.Num(8),
                    "s" to Json.Str("tab\t quote\" back\\ ctrl${Char(0x02)} é"),
                    "empty" to Json.Obj(emptyList()),
                    "list" to Json.Arr(listOf(Json.Num(-1), Json.Bool(true), Json.Null, Json.Arr(emptyList()))),
                    "real" to Json.Real(1.5),
                    "nested" to Json.Obj(listOf("deep" to Json.Obj(listOf("k" to Json.Str(""))))),
                ),
            )
            Json.parse(obj.render()) shouldBe obj
        }

        test("decodes string escapes") {
            val obj = Json.parse(""" { "s": "a\"b\\c\n\t\r\b\f/" } """) as Json.Obj
            obj["s"]?.stringOrNull() shouldBe "a\"b\\c\n\t\r\b${Char(0x0c)}/"
        }

        test("decodes u-escapes") {
            // The literal holds a doubled backslash, so that Kotlin does not decode the escape and its six
            // characters reach `Json.parse`.
            val obj = Json.parse("{ \"s\": \"A\\u00e9\" }") as Json.Obj
            obj["s"]?.stringOrNull() shouldBe "Aé"
        }

        test("rejects a malformed u-escape rather than misreading it") {
            // See the `\u` check in `JsonParser.parseString`.
            shouldThrow<JsonParseException> { Json.parse("{ \"s\": \"\\uZZZZ\" }") }
            shouldThrow<JsonParseException> { Json.parse("{ \"s\": \"\\u+123\" }") }
            shouldThrow<JsonParseException> { Json.parse("{ \"s\": \"\\u12\" }") }
            shouldThrow<JsonParseException> { Json.parse("{ \"s\": \"\\q\" }") }
        }
    }

    context("grammar strictness (RFC 8259)") {
        test("an unescaped control character in a string is rejected at its own offset") {
            shouldThrow<JsonParseException> { Json.parse("\"a${Char(0x01)}b\"") }.message shouldBe
                "JSON at offset 2: unescaped control character U+0001 in string"
            shouldThrow<JsonParseException> { Json.parse("\"${Char(0x00)}\"") }.message shouldBe
                "JSON at offset 1: unescaped control character U+0000 in string"
            shouldThrow<JsonParseException> { Json.parse("\"${Char(0x1f)}\"") }.message shouldBe
                "JSON at offset 1: unescaped control character U+001F in string"
            // A literal newline or tab is the case a hand edit produces.
            shouldThrow<JsonParseException> { Json.parse("\"a\nb\"") }.message shouldBe
                "JSON at offset 2: unescaped control character U+000A in string"
            shouldThrow<JsonParseException> { Json.parse("\"a\tb\"") }.message shouldBe
                "JSON at offset 2: unescaped control character U+0009 in string"
            // `parseString` scans a key too.
            shouldThrow<JsonParseException> { Json.parse("{ \"a${Char(0x01)}\": 1 }") }
        }

        test("escaped controls, DEL and non-ASCII stay accepted raw") {
            // The boundary is `isControl` in `Json.kt`.
            Json.parse("\"a\\u0001b\"").stringOrNull() shouldBe "a${Char(0x01)}b"
            Json.parse("\"a\\nb\"").stringOrNull() shouldBe "a\nb"
            Json.parse("\"a${Char(0x7f)}b\"").stringOrNull() shouldBe "a${Char(0x7f)}b"
            Json.parse("\"aéb\"").stringOrNull() shouldBe "aéb"
        }

        test("a leading zero in a number is rejected at the zero") {
            shouldThrow<JsonParseException> { Json.parse("01") }.message shouldBe
                "JSON at offset 0: leading zero in number"
            shouldThrow<JsonParseException> { Json.parse("-01") }.message shouldBe
                "JSON at offset 1: leading zero in number"
            shouldThrow<JsonParseException> { Json.parse("00") }.message shouldBe
                "JSON at offset 0: leading zero in number"
            shouldThrow<JsonParseException> { Json.parse("0123") }.message shouldBe
                "JSON at offset 0: leading zero in number"
            shouldThrow<JsonParseException> { Json.parse("01.5") }.message shouldBe
                "JSON at offset 0: leading zero in number"
            // Nested, as in a corrupt file.
            shouldThrow<JsonParseException> { Json.parse("[01]") }.message shouldBe
                "JSON at offset 1: leading zero in number"
            shouldThrow<JsonParseException> { Json.parse("{ \"formatVersion\": 08 }") }.message shouldBe
                "JSON at offset 19: leading zero in number"
        }

        test("a number missing digits around '.', '-' or the exponent is rejected where they were due") {
            shouldThrow<JsonParseException> { Json.parse("1.") }.message shouldBe
                "JSON at offset 2: expected a digit after '.' in number"
            shouldThrow<JsonParseException> { Json.parse("-1.") }.message shouldBe
                "JSON at offset 3: expected a digit after '.' in number"
            shouldThrow<JsonParseException> { Json.parse("1.e5") }.message shouldBe
                "JSON at offset 2: expected a digit after '.' in number"
            shouldThrow<JsonParseException> { Json.parse("{ \"a\": 1. }") }.message shouldBe
                "JSON at offset 9: expected a digit after '.' in number"
            shouldThrow<JsonParseException> { Json.parse("-.5") }.message shouldBe
                "JSON at offset 1: expected a digit after '-'"
            shouldThrow<JsonParseException> { Json.parse("-") }.message shouldBe
                "JSON at offset 1: expected a digit after '-'"
            shouldThrow<JsonParseException> { Json.parse("1e") }.message shouldBe
                "JSON at offset 2: expected a digit in the exponent of a number"
            shouldThrow<JsonParseException> { Json.parse("1e+") }.message shouldBe
                "JSON at offset 3: expected a digit in the exponent of a number"
            // `parseValue` rejects a leading `.` or `+`, before the number grammar.
            shouldThrow<JsonParseException> { Json.parse(".5") }.message shouldBe
                "JSON at offset 0: unexpected character '.'"
            shouldThrow<JsonParseException> { Json.parse("+1") }.message shouldBe
                "JSON at offset 0: unexpected character '+'"
        }

        test("the legal near-miss number forms stay accepted") {
            // The legal forms nearest each rule above. `Json.render` writes some of them: `0` and `10` from a
            // `Num`, `0.5`, `1.0E-4` and `-0.0` from a `Real`.
            Json.parse("0") shouldBe Json.Num(0)
            Json.parse("-0") shouldBe Json.Num(0)
            Json.parse("10") shouldBe Json.Num(10)
            Json.parse("1.0") shouldBe Json.Real(1.0)
            Json.parse("0.5") shouldBe Json.Real(0.5)
            Json.parse("-0.5") shouldBe Json.Real(-0.5)
            Json.parse("1e5") shouldBe Json.Real(100000.0)
            Json.parse("1E5") shouldBe Json.Real(100000.0)
            Json.parse("1e+5") shouldBe Json.Real(100000.0)
            Json.parse("1e-5") shouldBe Json.Real(1.0E-5)
            Json.parse("0e0") shouldBe Json.Real(0.0)
            Json.parse("1.0E-4") shouldBe Json.Real(1.0E-4)
            (Json.parse("-0.0") as Json.Real).value.toRawBits() shouldBe (-0.0).toRawBits()
        }

        test("only the four JSON whitespace characters separate tokens") {
            // See `JsonParser.skipWs`.
            Json.parse(" \t\r\n[ 1 ,\t2 ]\n ") shouldBe Json.Arr(listOf(Json.Num(1), Json.Num(2)))
            shouldThrow<JsonParseException> { Json.parse("${Char(0x0c)}1") }.message shouldBe
                "JSON at offset 0: unexpected character U+000C"
            shouldThrow<JsonParseException> { Json.parse("${Char(0x0b)}1") }.message shouldBe
                "JSON at offset 0: unexpected character U+000B"
            shouldThrow<JsonParseException> { Json.parse("${Char(0x1c)}1") }.message shouldBe
                "JSON at offset 0: unexpected character U+001C"
            shouldThrow<JsonParseException> { Json.parse("${Char(0x00a0)}1") }.message shouldBe
                "JSON at offset 0: unexpected character '${Char(0x00a0)}'"
            shouldThrow<JsonParseException> { Json.parse("[1,${Char(0x0c)}2]") }
            shouldThrow<JsonParseException> { Json.parse("1${Char(0x0c)}") }.message shouldBe
                "JSON at offset 1: trailing content"
        }

        test("nesting is capped at 512 levels") {
            // See `Json.parse`.
            Json.parse("[".repeat(512) + "]".repeat(512)) shouldBe deepArr(512)
            shouldThrow<JsonParseException> { Json.parse("[".repeat(513) + "]".repeat(513)) }
            shouldThrow<JsonParseException> { Json.parse("{\"a\":".repeat(513) + "1" + "}".repeat(513)) }
            shouldThrow<JsonParseException> { Json.parse("[".repeat(20_000)) }
        }

        test("rejects malformed input") {
            shouldThrow<JsonParseException> { Json.parse("") }
            shouldThrow<JsonParseException> { Json.parse("{ \"a\": }") }
            shouldThrow<JsonParseException> { Json.parse("[1, 2") }
            shouldThrow<JsonParseException> { Json.parse("{ \"a\": 1 } trailing") }
            shouldThrow<JsonParseException> { Json.parse("[1] [2]") }
            shouldThrow<JsonParseException> { Json.parse("\"unterminated") }
            shouldThrow<JsonParseException> { Json.parse("\"unterminated escape\\") }
            shouldThrow<JsonParseException> { Json.parse("{ a: 1 }") }
            shouldThrow<JsonParseException> { Json.parse("{ \"a\" 1 }") }
            shouldThrow<JsonParseException> { Json.parse("tru") }
            shouldThrow<JsonParseException> { Json.parse("-") }
            shouldThrow<JsonParseException> { Json.parse("1-2") }
        }

        test("a parse failure names its offset") {
            val e = shouldThrow<JsonParseException> { Json.parse("{ \"a\": 1 } trailing") }
            e.message shouldBe "JSON at offset 11: trailing content"
        }

        test("accessors return null on type mismatch rather than throwing") {
            val obj = Json.parse("""{ "a": 1 }""") as Json.Obj
            obj["a"]?.stringOrNull() shouldBe null
            obj["a"]?.boolOrNull() shouldBe null
            obj["a"]?.arrayItems() shouldBe emptyList()
            obj["missing"] shouldBe null
            (obj["a"] as Json.Num).value shouldBe 1L
        }
    }
})

/** [levels] nested arrays with an empty innermost one: the value of `"[".repeat(levels) + "]".repeat(levels)`. */
private fun deepArr(levels: Int): Json =
    generateSequence<Json>(Json.Arr(emptyList())) { Json.Arr(listOf(it)) }.elementAt(levels - 1)
