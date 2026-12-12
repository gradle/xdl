package xdl.format

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The canonical format of raw strings in both languages. */
class RawStringsGoldenSpec : FunSpec({
    loadLanguageCases("/format-scenarios/raw-strings.yaml").forEach { case ->
        test(case.name) {
            Formatter.format(case.input, case.language) shouldBe case.expected
        }
    }
})
