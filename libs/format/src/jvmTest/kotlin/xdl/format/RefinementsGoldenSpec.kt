package xdl.format

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The canonical format of refinement types. */
class RefinementsGoldenSpec : FunSpec({
    loadCases("/format-scenarios/refinements.yaml").forEach { case ->
        test(case.name) {
            Formatter.format(case.input, Formatter.Language.Xdls) shouldBe case.expected
        }
    }
})
