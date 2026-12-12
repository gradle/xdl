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
        val repoRoot = File(System.getProperty("repoRoot") ?: error("repoRoot system property not set by the build"))
        val readme = repoRoot.resolve("lsp/xdl-lsp-client/README.md").readText()
        readme shouldContain "```\n$USAGE\n```"
    }
})
