package xdl.playground.app

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * The parse and the expansion of a snippet ([parseSnippet], [expandSnippet]). The inputs are the forms that the
 * completion engine writes, `$N`, `${N:text}` and `${N|a,b|}`, in bodies of one line or several. They also hold `${N}`
 * and `\$`, which the engine does not write.
 */
class SnippetsSpec : StringSpec({
    "plain text has no stops" {
        parseSnippet("javaVersion ") shouldBe ParsedSnippet("javaVersion ", emptyList())
    }

    "dollar escapes" {
        parseSnippet("""a \$ b""") shouldBe ParsedSnippet("a $ b", emptyList())
    }

    "bare and braced stops are zero-width at their positions" {
        parseSnippet("name \$1 {\$0}") shouldBe ParsedSnippet(
            "name  {}",
            listOf(TabStop(1, 5, 5), TabStop(0, 7, 7)),
        )
        parseSnippet("name \${1} {\${0}}") shouldBe ParsedSnippet(
            "name  {}",
            listOf(TabStop(1, 5, 5), TabStop(0, 7, 7)),
        )
    }

    "defaults select their placeholder text" {
        val p = parseSnippet("port \${1:8080}")
        p.text shouldBe "port 8080"
        p.stops shouldBe listOf(TabStop(1, 5, 9))
        p.text.substring(p.stops[0].start, p.stops[0].end) shouldBe "8080"
    }

    "choices render the first alternative and keep the full list" {
        val p = parseSnippet("mode \${1|fast,slow,off|}")
        p.text shouldBe "mode fast"
        p.text.substring(p.stops[0].start, p.stops[0].end) shouldBe "fast"
        p.stops[0].choices shouldBe listOf("fast", "slow", "off")
    }

    "choices survive expansion" {
        val expanded = expandSnippet("a {\n  mode \${1|fast,slow|}\n}", "  ")
        expanded.stops[0].choices shouldBe listOf("fast", "slow")
    }

    "stop zero sorts last regardless of position" {
        parseSnippet("\$0 then \${1:x}").stops.map { it.n } shouldBe listOf(1, 0)
    }

    "expansion re-indents continuation lines and remaps every stop" {
        val src = "webApp {\n  port \${1:8080}\n  \$0\n}"
        for (indent in listOf("", "  ", "    ", "\t")) {
            val unshifted = parseSnippet(src)
            val expanded = expandSnippet(src, indent)
            expanded.text shouldBe "webApp {\n${indent}  port 8080\n${indent}  \n${indent}}"
            expanded.stops.size shouldBe unshifted.stops.size
            for ((e, u) in expanded.stops.zip(unshifted.stops)) {
                e.n shouldBe u.n
                expanded.text.substring(e.start, e.end) shouldBe unshifted.text.substring(u.start, u.end)
            }
        }
    }

    "single-line snippets expand unchanged" {
        val src = "implementation [\$0]"
        expandSnippet(src, "      ") shouldBe parseSnippet(src)
    }
})
