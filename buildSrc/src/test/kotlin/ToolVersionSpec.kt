import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File

/** The version of a tool that [ToolVersion.of] gives, by the rule of [ToolVersion]. */
class ToolVersionSpec : FunSpec({
    val java = File(System.getProperty("java.home"), "bin/java").path

    test("a tool that runs gives the first line of its --version") {
        ToolVersion.of(java) shouldContain System.getProperty("java.specification.version")
    }

    test("a tool that does not run gives the empty string") {
        ToolVersion.of("xdl-no-such-tool") shouldBe ""
    }
})
