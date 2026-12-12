package xdl.lsp

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll

/**
 * The completion probes, [CompletionContext.probe] and [SchemaCompletionContext.probe], on generated text and at
 * generated cursors. The test asserts only that no probe throws, since the text is often malformed while an author
 * types. Other tests, such as `CompletionMappingSpec`, assert the context that a probe gives.
 */
class CompletionProbeFuzzSpec : FunSpec({

    test("xdl probe never throws") {
        checkAll(300, textArb, cursorArb) { text, cursor ->
            shouldNotThrowAny { CompletionContext.probe(text, cursor) }
        }
    }

    test("xdls probe never throws") {
        checkAll(300, textArb, cursorArb) { text, cursor ->
            shouldNotThrowAny { SchemaCompletionContext.probe(text, cursor) }
        }
    }

    test("probing every prefix of a representative document never throws") {
        // Each prefix stands for the text that an author has typed so far, with the cursor at its end. In some of
        // them, a `{`, `[`, `"` or `r"` has no closing token yet.
        val representativeDocs = listOf(
            Triple("xdl containers + defaults", REPRESENTATIVE_XDL_CONTAINERS, Probe.Xdl),
            Triple("xdl raw strings + comments", REPRESENTATIVE_XDL_RAW_STRINGS, Probe.Xdl),
            Triple("xdls imports + unions + refinements", REPRESENTATIVE_XDLS, Probe.Xdls),
        )
        for ((label, doc, probe) in representativeDocs) {
            for (len in 0..doc.length) {
                withClue("$label, prefix length $len") {
                    val prefix = doc.substring(0, len)
                    shouldNotThrowAny { probe(prefix, prefix.length) }
                }
            }
        }
    }
})

/** The probe of each language, called as a function on a text and a cursor. */
private enum class Probe {
    Xdl {
        override fun invoke(text: String, cursor: Int): Any = CompletionContext.probe(text, cursor)
    },
    Xdls {
        override fun invoke(text: String, cursor: Int): Any = SchemaCompletionContext.probe(text, cursor)
    },
    ;

    abstract operator fun invoke(text: String, cursor: Int): Any
}

/**
 * The tokens of the generated texts. They include unmatched delimiters, a raw-string opener `r"` and a `\` with no
 * string, comment runs, and the `:` and `&` that the probes read at a map entry and at a rule head.
 */
private val TOKEN_ALPHABET = listOf(
    "{", "}", "[", "]", "\"", "r\"", "\\", "\n", ",", ":", "&", "//", "///", "ident", "r", "-", " ", "1.5", ":sym",
)

private val textArb: Arb<String> = Arb.list(Arb.element(TOKEN_ALPHABET), 0..40).map { it.joinToString("") }

/** Cursors that include offsets below 0 and past the end of the text, since a client can send a stale cursor. */
private val cursorArb: Arb<Int> = Arb.int(-5..200)

private val REPRESENTATIVE_XDL_CONTAINERS = listOf(
    "javaLib {",
    "  name \"core\"",
    "  tags [\"a\", \"b\"]",
    "  deps [key: \"value\", other: \"thing\"]",
    "  defaults [",
    "    Base {",
    "      version \"1.0\"",
    "    }",
    "    Base & Extra {",
    "      flag true",
    "    }",
    "  ]",
    "}",
    "",
).joinToString("\n")

/** The case of `CompletionProbeRawStringSpec`, a raw string that ends in a backslash, at two places among comments. */
private val REPRESENTATIVE_XDL_RAW_STRINGS = run {
    val q = "\""
    val bs = "\\"
    listOf(
        "// leading comment",
        "javaLib {",
        "  path r$q" + "C:$bs" + "dir$bs$q",
        "  /// doc comment",
        "  version $q" + "1.0$q // trailing comment",
        "  other r$q" + "a$bs" + "b$bs$q",
        "}",
        "",
    ).joinToString("\n")
}

private val REPRESENTATIVE_XDLS = listOf(
    "import org.example",
    "",
    "record Point {",
    "  x: Int",
    "  y: Int",
    "}",
    "",
    "type Shape = Point | String",
    "",
    "type Percentage = Int where it in 0..100",
    "",
).joinToString("\n")
