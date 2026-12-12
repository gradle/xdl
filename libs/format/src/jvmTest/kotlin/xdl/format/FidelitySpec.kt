package xdl.format

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.Dumper
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.data.Scenario
import xdl.data.ScenarioLoader

/**
 * The AST of each valid scenario of `:data-fixtures`, which formatting must keep, except the locations of its nodes
 * (`docs/specs/canonical-format.md` §1.3). Apart from the specs that assert the exact output of fixed inputs, no other
 * test of this module checks that formatting keeps the AST.
 *
 * A printer that drops a [`///` run][xdl.data.ast.DocComment] or moves it to another item fails, since the dump holds
 * the run of each node.
 */
class FidelitySpec : FunSpec({

    // TODO: Check the schema language too, over the valid scenarios of `:schema-fixtures`. Today the spec reads only
    // those of `:data-fixtures`.
    val dataCases = ScenarioLoader.loadAll()
        .filter { it.expected is Scenario.Ast }

    test("fidelity corpus includes the doc-comments scenarios") {
        dataCases.count { it.file == "doc-comments.yaml" } shouldBe 16
    }

    dataCases.forEach { scenario ->
        test("xdl fidelity: ${scenario.file}: ${scenario.name}") {
            val original = parseAndDump(scenario.source)
            val formatted = Formatter.format(scenario.source, Formatter.Language.Xdl)
            val reparsed = parseAndDump(formatted)
            structure(reparsed) shouldBe structure(original)
        }
    }
})

private fun parseAndDump(source: String): String {
    val result = Parser.parse("fidelity", source)
    check(result is ParseResult.Valid) {
        "expected a valid parse, got: $result\nsource:\n$source"
    }
    return Dumper.dump(result.file, result.sourceMap)
}

private val locationSuffix = Regex(" @\\d+:\\d+$", RegexOption.MULTILINE)

private fun structure(dump: String): String = dump.replace(locationSuffix, "")
