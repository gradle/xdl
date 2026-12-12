package xdl.stablecontract

import java.io.File

/**
 * The compiled fixtures of the tests of the two checks, the source sets `contract*` of this module
 * (`docs/specs/stable-contract.md` §3.3), at the paths that the system properties of the test task give
 * (`libs/stable-contract/build.gradle.kts`).
 */
internal object Fixtures {
    fun classes(name: String): List<File> =
        System.getProperty("contract.$name.classes").split(File.pathSeparator).filter { it.isNotEmpty() }.map(::File)

    fun sources(name: String): File = File(System.getProperty("contract.$name.sources"))

    val provider = ProviderInput(":provider", published = true, files = classes("contractProvider"))
    val unpublished = ProviderInput(":unpublished", published = false, files = classes("contractUnpublished"))
    val consumerMain = ConsumerInput(":consumer", "main", classes("contractConsumer"), listOf(sources("contractConsumer")))
    val consumerTest =
        ConsumerInput(":consumer", "test", classes("contractConsumerTest"), listOf(sources("contractConsumerTest")))

    fun analyze(): CoverageResult =
        StableContractCoverage.analyze(listOf(consumerMain, consumerTest), listOf(provider, unpublished))
}
