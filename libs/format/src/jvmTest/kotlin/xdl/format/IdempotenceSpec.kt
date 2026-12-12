package xdl.format

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.Scenario as DataScenario
import xdl.data.ScenarioLoader as DataScenarioLoader
import xdl.schema.Scenario as SchemaScenario
import xdl.schema.ScenarioLoader as SchemaScenarioLoader

/**
 * The canonical form of each valid scenario of `:schema-fixtures` and `:data-fixtures`, which must be a fixed point of
 * [Formatter.format] (`docs/specs/canonical-format.md` §1.2). For an input outside the corpus that is not a fixed
 * point, see the `TODO` of [bracedBlock].
 */
class IdempotenceSpec : FunSpec({

    val schemaCases = SchemaScenarioLoader.loadAll()
        .filter { it.expected is SchemaScenario.Ast }

    schemaCases.forEach { scenario ->
        test("xdls idempotence: ${scenario.file}: ${scenario.name}") {
            val once = Formatter.format(scenario.schema, Formatter.Language.Xdls)
            val twice = Formatter.format(once, Formatter.Language.Xdls)
            twice shouldBe once
        }
    }

    val dataCases = DataScenarioLoader.loadAll()
        .filter { it.expected is DataScenario.Ast }

    dataCases.forEach { scenario ->
        test("xdl idempotence: ${scenario.file}: ${scenario.name}") {
            val once = Formatter.format(scenario.source, Formatter.Language.Xdl)
            val twice = Formatter.format(once, Formatter.Language.Xdl)
            twice shouldBe once
        }
    }
})
