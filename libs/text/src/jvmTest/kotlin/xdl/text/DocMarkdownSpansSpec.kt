package xdl.text

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The span rules of [DocMarkdownSpans]: which regions of a doc text are opaque and which characters are prose.
 * The tests also check the two properties that consumers call [DocMarkdownSpans] for. The walk reports every
 * character once, so it round-trips, and the boundaries are CommonMark's.
 */
class DocMarkdownSpansSpec : FunSpec({

    fun shape(text: String): String = buildString {
        DocMarkdownSpans.walk(
            text,
            onOpaque = { s, e -> append('«').append(text, s, e).append('»') },
            onProse = { i, _, _, _ -> append(text[i]); 1 },
        )
    }

    fun roundTrip(text: String): String = shape(text).replace("«", "").replace("»", "")

    context("every character is reported exactly once") {
        test("the walk round-trips arbitrary doc text") {
            val texts = listOf(
                "",
                "\n",
                "a",
                "a\n",
                "\na",
                "a\n\nb",
                "  indented\n\ttabbed",
                "```\nfenced [x]\n```\nafter",
                "prose `span` [link](url) ![img](src) \\[esc] {@code x}\n@param y",
                "~~~ info `x`\n<T>\n~~~",
                "unterminated ``` fence\nrest",
                "trailing blank\n\n",
            )
            for (text in texts) roundTrip(text) shouldBe text
        }
    }

    context("block structure") {
        test("a blank line and its terminator are opaque, and reset the paragraph") {
            shape("a\n\nb") shouldBe "a«\n»«\n»b"
        }

        test("a fenced block is opaque for its whole length, info string and all") {
            shape("x\n```java\n[a]\n```\ny") shouldBe "x«\n»«```java\n»«[a]\n»«```\n»y"
        }

        test("a tilde fence is a fence too, and its info string may hold a backtick") {
            shape("~~~ `x`\n[a]\n~~~\n[b]") shouldBe "«~~~ `x`\n»«[a]\n»«~~~\n»[b]"
        }

        test("an unterminated fence swallows the rest of the text") {
            shape("```\n[a]\n[b]") shouldBe "«```\n»«[a]\n»«[b]»"
        }

        test("a closing fence must be at least as long as its opener and hold nothing else") {
            shape("````\n```\n``` x\n````\n[b]") shouldBe "«````\n»«```\n»«``` x\n»«````\n»[b]"
        }

        test("a backtick run whose info string holds a backtick is an inline span, not a fence") {
            shape("``` a ``` [b]") shouldBe "«``` a ```» [b]"
        }

        test("a line's leading whitespace is structural, the rest is prose") {
            shape("  [a]") shouldBe "« »« »[a]"
        }
    }

    context("inline spans") {
        test("a code span is opaque; the prose around it is not") {
            shape("a `[x]` b") shouldBe "a «`[x]`» b"
        }

        test("runs pair by length, so a double-backtick span may hold a single backtick") {
            shape("``a ` b`` c") shouldBe "«``a ` b``» c"
        }

        test("an unmatched opener is literal text and scanning continues after it") {
            shape("an ` opener [x]") shouldBe "an «`» opener [x]"
            // A run of one does not close a run of two.
            shape("``a` [b]") shouldBe "«``»a«`» [b]"
        }

        test("a span may cross a line inside one paragraph, but never a blank line") {
            shape("open `a\nb` c") shouldBe "open «`a\nb`» c"
            shape("open `a\n\nb` c") shouldBe "open «`»a«\n»«\n»b«`» c"
        }
    }

    context("inline links and images") {
        test("an inline link is opaque, a bare reference form is not") {
            shape("[Label](url) and [Foo]") shouldBe "«[Label](url)» and [Foo]"
        }

        test("an image is an inline link with a `!`") {
            shape("![alt](src) x") shouldBe "«![alt](src)» x"
        }

        test("an angle-bracket destination may hold spaces") {
            shape("[a](<u v>)") shouldBe "«[a](<u v>)»"
        }

        test("a destination's parentheses balance") {
            shape("[a](u(v)w)") shouldBe "«[a](u(v)w)»"
        }

        test("a label's brackets nest and its code spans are opaque to the match") {
            shape("[an [inner] l](u)") shouldBe "«[an [inner] l](u)»"
            shape("[a `]` b](u)") shouldBe "«[a `]` b](u)»"
        }

        test("a `]` not followed by `(`, or a destination that never closes, is not a link") {
            shape("[a] (u)") shouldBe "[a] (u)"
            shape("[a](u") shouldBe "[a](u"
            shape("[a](u\nv)") shouldBe "[a](u«\n»v)"
        }

        test("an escaped `[` opens nothing at all, link or otherwise") {
            shape("\\[a](u)") shouldBe "\\[a](u)"
        }
    }

    context("prose bookkeeping") {
        fun flags(text: String): List<String> = buildList {
            DocMarkdownSpans.walk(
                text,
                onOpaque = { _, _ -> },
                onProse = { i, _, lineStart, backslashes ->
                    add("${text[i]}:$lineStart:$backslashes")
                    1
                },
            )
        }

        test("line-leading is true through the leading whitespace only") {
            flags("  ab\ncd") shouldBe listOf("a:true:0", "b:false:0", "c:true:0", "d:false:0")
        }

        test("contiguous backslashes are counted, and reset by anything opaque") {
            flags("\\\\[a]") shouldBe listOf("\\:true:0", "\\:false:1", "[:false:2", "a:false:0", "]:false:0")
            flags("\\`x`[") shouldBe listOf("\\:true:0", "[:false:0")
        }

        test("the enclosing paragraph's end bounds the prose handler") {
            val ends = buildList {
                DocMarkdownSpans.walk(
                    "ab\n\ncd",
                    onOpaque = { _, _ -> },
                    onProse = { _, end, _, _ -> add(end); 1 },
                )
            }
            ends shouldBe listOf(2, 2, 6, 6)
        }

        test("a handler may consume more than one character") {
            val seen = buildList {
                DocMarkdownSpans.walk(
                    "abcd",
                    onOpaque = { _, _ -> },
                    onProse = { i, _, _, _ -> add(i); if (i == 0) 3 else 1 },
                )
            }
            seen shouldBe listOf(0, 3)
        }
    }
})
