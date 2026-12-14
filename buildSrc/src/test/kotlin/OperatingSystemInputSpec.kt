import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.gradle.api.tasks.testing.Test
import org.gradle.testfixtures.ProjectBuilder

/** The input that [declareOperatingSystemInput] declares for a test task. */
class OperatingSystemInputSpec : FunSpec({
    test("a test task takes the name and the architecture of the operating system as an input") {
        val project = ProjectBuilder.builder().build()
        val test = project.tasks.register("someTest", Test::class.java).get()

        test.declareOperatingSystemInput()

        test.inputs.properties["operatingSystem"] shouldBe
            "${System.getProperty("os.name")} ${System.getProperty("os.arch")}"
    }
})
