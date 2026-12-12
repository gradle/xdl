package xdl.text

import io.kotest.core.spec.style.FunSpec
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe

/**
 * The agreement of [DocTextMap] with [LiteralScanners.scanDocComment], the two walks of one per-line rule (see
 * [DocTextMap]). A text offset must map back to the source character it came from.
 */
class DocTextMapSpec : FunSpec({

    fun scannedText(source: String, start: Int): String {
        var text = ""
        LiteralScanners.scanDocComment(source, start) { _, t -> text = t }
        return text
    }

    fun mappedText(source: String, start: Int): String {
        val map = DocTextMap.of(source, start)
        return (0 until map.lineCount).joinToString("\n") { line ->
            source.substring(map.lineStart(line), map.lineStart(line) + map.lineLength(line))
        }
    }

    val corpus = listOf(
        "/// one line\n",
        "/// no trailing newline",
        "///no space after the slashes\n",
        "///  two spaces keeps one\n",
        "///\n/// after an empty doc line\n",
        "/// first\n/// second\n/// third\n",
        "/// first\n  /// indented continuation\n\t/// tabbed continuation\n",
        "/// first\n\n/// a blank line broke the run\n",
        "/// first\nrecord Foo {}\n",
        "/// trailing spaces   \n/// next\n",
        "/// a\n///\n/// b\n",
        "///",
        "//// four slashes are still a doc line\n",
    )

    context("the map and the scanner read the same run") {
        test("every line's slice reproduces the scanned text") {
            for (source in corpus) {
                withClue(source) { mappedText(source, 0) shouldBe scannedText(source, 0) }
            }
        }

        test("the run may start anywhere in the document") {
            val source = "record Foo {}\n\n  /// doc for bar\n  /// second line\n  bar: Int\n"
            val start = source.indexOf("///")
            mappedText(source, start) shouldBe scannedText(source, start)
            scannedText(source, start) shouldBe "doc for bar\nsecond line"
        }

        test("a start that opens no doc line yields an empty map answering that start") {
            val map = DocTextMap.of("record Foo {}", 0)
            map.lineCount shouldBe 0
            map.sourceOffset(0) shouldBe 0
            map.sourceOffset(7) shouldBe 0
        }
    }

    context("text offsets map back to source offsets") {
        val source = "  /// alpha beta\n  /// gamma delta\n  /// epsilon\n"
        val map = DocTextMap.of(source, source.indexOf("///"))
        val text = scannedText(source, source.indexOf("///"))

        test("the whole text round-trips character by character") {
            text shouldBe "alpha beta\ngamma delta\nepsilon"
            for (i in text.indices) {
                // See `DocTextMap.sourceOffset` for where a joining `\n` maps.
                val mapped = map.sourceOffset(i)
                val expected = if (text[i] == '\n') '\n' else text[i]
                withClue("text offset $i (${text[i]})") { source[mapped] shouldBe expected }
            }
        }

        test("a range on a later line slices the right source text") {
            val at = text.indexOf("gamma")
            val end = at + "gamma delta".length
            source.substring(map.sourceOffset(at), map.sourceOffset(end)) shouldBe "gamma delta"
        }

        test("an exclusive end at a line's end lands just past that line's content") {
            val end = map.sourceOffset(text.length)
            source.substring(0, end).endsWith("epsilon") shouldBe true
        }

        test("an offset past the text clamps to the run's end") {
            map.sourceOffset(text.length + 100) shouldBe map.sourceOffset(text.length)
        }
    }
})
