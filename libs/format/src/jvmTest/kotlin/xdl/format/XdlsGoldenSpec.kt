package xdl.format

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The canonical format of the schema language. */
class XdlsGoldenSpec : FunSpec({

    val cases = loadCases("/format-scenarios/xdls.yaml")

    cases.forEach { case ->
        test(case.name) {
            val formatted = Formatter.format(case.input, Formatter.Language.Xdls)
            formatted shouldBe case.expected
        }
    }
})
