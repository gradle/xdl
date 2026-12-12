package xdl.eval

import io.kotest.core.spec.style.FunSpec

/**
 * The golden scenarios of `eval-scenarios/` in the test resources of this module, which [EvalScenarioRunner] runs with
 * no defaults and no rule resolver.
 */
class EvalGoldenSpec : FunSpec({
    EvalScenarioLoader.loadAll().forEach { scenario ->
        test("${scenario.file}: ${scenario.name}") {
            EvalScenarioRunner.run(scenario)
        }
    }
})
