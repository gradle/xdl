package xdl.format

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The canonical format of the configuration language. */
class XdlGoldenSpec : FunSpec({
    loadCases("/format-scenarios/xdl.yaml").forEach { case ->
        test(case.name) {
            Formatter.format(case.input, Formatter.Language.Xdl) shouldBe case.expected
        }
    }
})
