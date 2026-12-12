package xdl.lsp

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.of
import io.kotest.property.arbitrary.printableAscii
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import org.eclipse.lsp4j.FoldingRange
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.data.Scenario as DataScenario
import xdl.data.ScenarioLoader as DataScenarioLoader
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser
import xdl.schema.Scenario as SchemaScenario
import xdl.schema.ScenarioLoader as SchemaScenarioLoader
import xdl.text.SourceMap

/**
 * The folding ranges of [FoldingRanges] over two kinds of input. Over a document that parses, the ranges nest with
 * no partial overlap, and each spans more than one line. Over any text, [FoldingRanges.forXdls] and
 * [FoldingRanges.forXdl] do not throw, and two ranges can overlap (see `compute` in `FoldingRanges.kt`).
 *
 * The documents that parse are the valid scenarios of the two parsers ([SchemaScenarioLoader], [DataScenarioLoader]).
 */
class FoldingRangesTotalityPropertySpec : FunSpec({

    val validXdlsScenarios: List<SchemaScenario> = SchemaScenarioLoader.loadAll()
        .filter { it.expected is SchemaScenario.Ast }
    val validXdlScenarios: List<DataScenario> = DataScenarioLoader.loadAll()
        .filter { it.expected is DataScenario.Ast }
    check(validXdlsScenarios.isNotEmpty() && validXdlScenarios.isNotEmpty()) { "corpus loader found nothing to check" }

    test("folding ranges are properly nested with endLine > startLine, over the whole valid schema+data corpus") {
        for (scenario in validXdlsScenarios) {
            val parsed = SchemaParser.parse(scenario.file, scenario.schema)
            check(parsed is SchemaParseResult.Valid) { "corpus scenario ${scenario.file}/${scenario.name} claims to parse but doesn't" }
            val ranges = FoldingRanges.forXdls(scenario.schema, parsed.sourceMap)
            withClue("xdls ${scenario.file}/${scenario.name}\n${scenario.schema}") {
                ranges.all { it.endLine > it.startLine } shouldBe true
                properlyNested(ranges) shouldBe true
            }
        }
        for (scenario in validXdlScenarios) {
            val parsed = DataParser.parse(scenario.file, scenario.source)
            check(parsed is DataParseResult.Valid) { "corpus scenario ${scenario.file}/${scenario.name} claims to parse but doesn't" }
            val ranges = FoldingRanges.forXdl(scenario.source, parsed.sourceMap)
            withClue("xdl ${scenario.file}/${scenario.name}\n${scenario.source}") {
                ranges.all { it.endLine > it.startLine } shouldBe true
                properlyNested(ranges) shouldBe true
            }
        }
    }

    test("forXdls/forXdl never throw over arbitrary text") {
        checkAll(300, arbHostileText) { text ->
            val sourceMap = SourceMap.build(text)
            shouldNotThrowAny { FoldingRanges.forXdls(text, sourceMap) }
            shouldNotThrowAny { FoldingRanges.forXdl(text, sourceMap) }
        }
    }
})

/**
 * Whether each pair of [ranges] is disjoint or nested. A partial overlap, such as
 * `a.start < b.start < a.end < b.end`, is a shape that a client cannot draw as nested folds.
 */
private fun properlyNested(ranges: List<FoldingRange>): Boolean {
    for (i in ranges.indices) {
        for (j in ranges.indices) {
            if (i == j) continue
            val a = ranges[i]
            val b = ranges[j]
            val disjoint = a.endLine <= b.startLine || b.endLine <= a.startLine
            val aContainsB = a.startLine <= b.startLine && b.endLine <= a.endLine
            val bContainsA = b.startLine <= a.startLine && a.endLine <= b.endLine
            if (!disjoint && !aContainsB && !bContainsA) return false
        }
    }
    return true
}

// region Generators
// Text that is often malformed, of two kinds: tokens of brackets, strings and comments, as in
// `CompletionProbeFuzzSpec`, and any characters (printable ASCII, control characters, characters outside ASCII and
// line breaks).

private val hostileTokens = listOf(
    "{", "}", "[", "]", "\"", "r\"", "\\", "\n", "\r\n", ",", ":", "&", "//", "///", "ident", "r", "-", " ", "1.5",
)
private val arbTokenSoup: Arb<String> = Arb.list(Arb.element(hostileTokens), 0..80).map { it.joinToString("") }

private val unicodeCodepoints: Arb<Codepoint> = Arb.of(
    listOf('{', '}', '[', ']', '"', '\\', '\n', '\r', '\t', '\u0000', 'é', '日').map { Codepoint(it.code) },
)
private val arbCodepointSoup: Arb<String> = Arb.string(0..200, Arb.choice(Codepoint.printableAscii(), unicodeCodepoints))

private val arbHostileText: Arb<String> = Arb.choice(arbTokenSoup, arbCodepointSoup)
// endregion
