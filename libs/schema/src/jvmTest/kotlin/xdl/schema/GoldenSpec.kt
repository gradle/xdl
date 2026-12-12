package xdl.schema

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The golden scenarios of `:schema-fixtures`, one test each, as [ScenarioLoader] reads them. It compares a valid
 * scenario's AST as the text of [Dumper], and an invalid scenario's error as the text of [ErrorFormatter].
 */
class GoldenSpec : FunSpec({
    ScenarioLoader.loadAll().forEach { scenario ->
        test("${scenario.file}: ${scenario.name}") {
            runScenario(scenario)
        }
    }
})

private fun runScenario(scenario: Scenario) {
    val result = Parser.parse("schema", scenario.schema)
    when (val expectation = scenario.expected) {
        is Scenario.Ast -> {
            check(result is ParseResult.Valid) {
                "expected a valid parse, got: $result"
            }
            val actual = Dumper.dump(result.file, result.sourceMap)
            actual shouldBe expectation.dump
        }
        is Scenario.Errors -> {
            check(result is ParseResult.Invalid) {
                "expected an invalid parse, got: $result"
            }
            val actual = ErrorFormatter.format(result.errors, result.sourceMap)
            actual shouldBe expectation.text
        }
    }
}
