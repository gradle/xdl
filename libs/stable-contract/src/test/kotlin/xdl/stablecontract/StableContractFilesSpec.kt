package xdl.stablecontract

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.lang.reflect.Modifier
import java.util.AbstractMap

/**
 * The entry points of [StableContractFiles] as a caller finds them by name and calls them by reflection, and their
 * results on the fixtures ([Fixtures]), which are those of [StableContractDump.render] and
 * [StableContractCoverage.analyze].
 */
class StableContractFilesSpec : FunSpec({
    val entryPoint = Class.forName("xdl.stablecontract.StableContractFiles")
    val renderDump = entryPoint.getMethod("renderDump", List::class.java)
    val analyzeCoverage = entryPoint.getMethod("analyzeCoverage", List::class.java, List::class.java, String::class.java)

    test("renderDump is a static method of a list that returns a string") {
        Modifier.isStatic(renderDump.modifiers) shouldBe true
        renderDump.returnType shouldBe String::class.java
    }

    test("analyzeCoverage is a static method of two lists and a string that returns the report and the message") {
        Modifier.isStatic(analyzeCoverage.modifiers) shouldBe true
        analyzeCoverage.returnType.name shouldBe "xdl.stablecontract.StableContractFiles\$Coverage"
        analyzeCoverage.returnType.getMethod("getReport").returnType shouldBe String::class.java
        analyzeCoverage.returnType.getMethod("getFailureMessage").returnType shouldBe String::class.java
    }

    test("renderDump renders the sections of its entries, in their order") {
        val sections = listOf(
            AbstractMap.SimpleImmutableEntry("main", Fixtures.classes("contractUnpublished")),
            AbstractMap.SimpleImmutableEntry("testFixtures", Fixtures.classes("contractProvider")),
        )
        renderDump.invoke(null, sections) shouldBe StableContractDump.render(
            listOf("main" to Fixtures.classes("contractUnpublished"), "testFixtures" to Fixtures.classes("contractProvider"))
        )
    }

    test("analyzeCoverage reads its consumers and its providers from the keys of their maps") {
        fun consumer(input: ConsumerInput) =
            mapOf("name" to input.project, "sourceSet" to input.sourceSet, "classes" to input.classes, "sources" to input.sources)
        fun provider(input: ProviderInput) = mapOf("module" to input.module, "published" to input.published, "jars" to input.files)
        val closing = "Then write the dumps again."
        val result = analyzeCoverage.invoke(
            null,
            listOf(consumer(Fixtures.consumerMain), consumer(Fixtures.consumerTest)),
            listOf(provider(Fixtures.provider), provider(Fixtures.unpublished)),
            closing,
        )
        val expected = Fixtures.analyze()
        result.javaClass.getMethod("getReport").invoke(result) shouldBe expected.report()
        result.javaClass.getMethod("getFailureMessage").invoke(result) shouldBe expected.failureMessage(closing)
    }

    test("a map with no value of the expected type at a key fails with the key") {
        val failure = shouldThrow<IllegalArgumentException> {
            StableContractFiles.analyzeCoverage(
                listOf(mapOf("name" to ":consumer", "sourceSet" to "main", "classes" to listOf(File("classes")))),
                emptyList(),
                "",
            )
        }
        failure.message shouldContain "\"sources\""
    }
})
