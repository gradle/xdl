package xdl.playground.app

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The Markdown that the page reads in a doc comment ([parseDocMarkdown], [parseInline]), and what stays text. */
class DocMarkdownSpec : StringSpec({
    "blank input renders nothing" {
        parseDocMarkdown("") shouldBe emptyList()
        parseDocMarkdown("\n  \n") shouldBe emptyList()
    }

    "consecutive lines join into one paragraph; a blank line splits" {
        parseDocMarkdown("first line\nsecond line\n\nnext para") shouldBe listOf(
            DocNode.Para(listOf(DocSpan("first line second line"))),
            DocNode.Para(listOf(DocSpan("next para"))),
        )
    }

    "inline code, strong, and em" {
        parseDocMarkdown("set `port` to a **valid** *value*") shouldBe listOf(
            DocNode.Para(
                listOf(
                    DocSpan("set "),
                    DocSpan("port", code = true),
                    DocSpan(" to a "),
                    DocSpan("valid", strong = true),
                    DocSpan(" "),
                    DocSpan("value", em = true),
                ),
            ),
        )
    }

    "fenced code keeps its lines verbatim and the info string is ignored" {
        parseDocMarkdown("Example:\n```xdl\nfoo {\n  bar 42\n}\n```\nafter") shouldBe listOf(
            DocNode.Para(listOf(DocSpan("Example:"))),
            DocNode.Code("foo {\n  bar 42\n}"),
            DocNode.Para(listOf(DocSpan("after"))),
        )
    }

    "an unterminated fence takes the rest as code" {
        parseDocMarkdown("```\nx") shouldBe listOf(DocNode.Code("x"))
    }

    "bullet runs group into one list" {
        parseDocMarkdown("options:\n- `a` first\n- b\nafter") shouldBe listOf(
            DocNode.Para(listOf(DocSpan("options:"))),
            DocNode.Bullets(
                listOf(
                    listOf(DocSpan("a", code = true), DocSpan(" first")),
                    listOf(DocSpan("b")),
                ),
            ),
            DocNode.Para(listOf(DocSpan("after"))),
        )
    }

    "unclosed markers stay literal" {
        parseInline("a ` b") shouldBe listOf(DocSpan("a ` b"))
        parseInline("a ** b") shouldBe listOf(DocSpan("a ** b"))
    }

    "prose asterisks survive the flanking rule" {
        parseInline("2 * 3 * 4") shouldBe listOf(DocSpan("2 * 3 * 4"))
    }

    "code wins over emphasis markers inside it" {
        parseInline("`a * b`") shouldBe listOf(DocSpan("a * b", code = true))
    }

    "a link keeps its text and links only to a web address" {
        parseInline("see [the guide](https://example.org/g) now") shouldBe listOf(
            DocSpan("see "), DocSpan("the guide", href = "https://example.org/g"), DocSpan(" now"),
        )
        // Links to other schemes; see `webLink`.
        parseInline("[run](javascript:alert(1))") shouldBe listOf(DocSpan("run"), DocSpan(")"))
        parseInline("[file](file:///etc/passwd)") shouldBe listOf(DocSpan("file"))
        parseInline("[bare](http:)") shouldBe listOf(DocSpan("bare"))
    }

    "a doc reference with no destination stays as written" {
        parseInline("see [Name] and [a b] (x)") shouldBe listOf(DocSpan("see [Name] and [a b] (x)"))
    }
})
