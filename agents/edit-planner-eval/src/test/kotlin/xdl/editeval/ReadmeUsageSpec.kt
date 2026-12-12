package xdl.editeval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain
import java.io.File

/** The usage block of the module's `README.md` against [USAGE], the text that `xdl-eval` prints for a usage error. */
class ReadmeUsageSpec : FunSpec({
    test("the README shows the usage text verbatim in a fenced block") {
        val evalDir = File(System.getProperty("evalDir") ?: error("run through Gradle: evalDir is not set"))
        File(evalDir, "README.md").readText() shouldContain "```\n${USAGE.trimEnd('\n')}\n```"
    }
})
