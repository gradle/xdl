import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.gradle.testfixtures.ProjectBuilder
import java.io.File

/** The `-D` argument that [SystemPropertyPathArgumentProvider] and [SystemPropertyTreeArgumentProvider] give. */
class SystemPropertyArgumentProvidersSpec : FunSpec({
    val project = ProjectBuilder.builder().build()
    val dir = project.projectDir

    test("a path provider names its file") {
        val provider = project.objects.newInstance(SystemPropertyPathArgumentProvider::class.java).apply {
            systemPropertyName.set("readme")
            location.from(dir.resolve("README.md"))
        }
        provider.asArguments() shouldBe listOf("-Dreadme=${dir.resolve("README.md")}")
    }

    test("a path provider joins several files with the path separator") {
        val provider = project.objects.newInstance(SystemPropertyPathArgumentProvider::class.java).apply {
            systemPropertyName.set("classes")
            location.from(dir.resolve("a"), dir.resolve("b"))
        }
        provider.asArguments() shouldBe listOf("-Dclasses=${dir.resolve("a")}${File.pathSeparator}${dir.resolve("b")}")
    }

    test("a tree provider names the root of its tree") {
        val provider = project.objects.newInstance(SystemPropertyTreeArgumentProvider::class.java).apply {
            systemPropertyName.set("skillsRoot")
            tree.from(dir.resolve("skills"))
            tree.exclude("build")
        }
        provider.asArguments() shouldBe listOf("-DskillsRoot=${dir.resolve("skills")}")
    }
})
