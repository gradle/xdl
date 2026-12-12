package xdl.format

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The canonical format of the comments of both languages. */
class CommentsGoldenSpec : FunSpec({
    loadLanguageCases("/format-scenarios/comments.yaml").forEach { case ->
        test(case.name) {
            Formatter.format(case.input, case.language) shouldBe case.expected
        }
    }
})
