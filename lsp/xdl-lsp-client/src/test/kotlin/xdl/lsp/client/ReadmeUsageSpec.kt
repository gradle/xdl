package xdl.lsp.client

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain
import java.io.File

/**
 * The usage block of `lsp/xdl-lsp-client/README.md` against [USAGE], the text the program prints for
 * a usage error. The README is the command-line documentation for the program's users.
 */
class ReadmeUsageSpec : FunSpec({
    test("the README shows the usage text verbatim in a fenced block") {
        val readme = File(System.getProperty("readme") ?: error("readme system property not set by the build")).readText()
        readme shouldContain "```\n$USAGE\n```"
    }
})
