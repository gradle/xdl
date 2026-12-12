package xdl.benchmark

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.AuthorityOrder
import xdl.defaults.Contribution
import xdl.defaults.ContributorId
import xdl.defaults.DefaultsComposer
import xdl.defaults.Layers
import xdl.defaults.LayerId
import xdl.eval.CleanMapEntry
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveRecord
import xdl.eval.Evaluator
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The validity of [CompositionCorpus] as the input of `CompositionBenchmark`, composed as the benchmark composes it.
 * The contributions compose with no error and no warning. The configuration projects a map of every key, whose first
 * entry merges the four leaves of `Dep`.
 */
class CompositionCorpusSpec : FunSpec({

    val layer = LayerId("plugin")
    val layers = Layers.single(layer)

    fun build(contributorCount: Int, keyCount: Int): Triple<SchemaRegistry, List<Contribution>, ParseResult.Valid> {
        val corpus = CompositionCorpus.generate(contributorCount, keyCount)
        val registry = (SchemaRegistry.build(listOf(corpus.schema)) as RegistryBuildResult.Built).registry
        val contributions = corpus.contributors.flatMap { c ->
            val parsed = Parser.parse(c.documentName, c.source) as ParseResult.Valid
            DefaultsComposer.extract(c.documentName, parsed.file, registry)
                .map { input -> Contribution(layer, ContributorId(c.documentName), input.documentName, input.rules) }
        }
        val config = Parser.parse(corpus.configDocumentName, corpus.configSource) as ParseResult.Valid
        return Triple(registry, contributions, config)
    }

    test("the environment resolves clean — no poison, no error — and every contributor contributes") {
        val (registry, contributions, _) = build(contributorCount = 8, keyCount = 20)
        contributions shouldHaveSize 8 // one rule list per contributor
        val resolution = DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry)
        withClue("environment errors: ${resolution.environment.errors}") {
            resolution.environment.errors shouldHaveSize 0
        }
        withClue("environment warnings (poison): ${resolution.environment.warnings}") {
            resolution.environment.warnings shouldHaveSize 0
        }
    }

    test("the config projects to a definition whose libs map deep-merges all four leaves per key") {
        val (registry, contributions, config) = build(contributorCount = 8, keyCount = 20)
        val environment = DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry).environment
        val result = Evaluator.evaluate(registry, config.file, config.sourceMap, environment)

        withClue("eval errors: ${result.errors}") { result.errors shouldHaveSize 0 }
        val definition = result.definition.shouldNotBeNull()

        val libs = definition.record.properties.first { it.name == "libs" }.value
            .shouldBeInstanceOf<EffectiveComposedMap>()
        libs.entries shouldHaveSize 20

        // TODO: Assert the four leaves at every entry of `libs`. Today the test reads only the first entry. A corpus in
        // which one contributor writes `group` at every key and the others write only at `k0` passes it.
        val firstEntry = libs.entries.first().shouldBeInstanceOf<CleanMapEntry>()
        val dep = firstEntry.value.shouldBeInstanceOf<EffectiveRecord>()
        val leafNames = dep.properties.map { it.name }.toSet()
        withClue("merged leaves: $leafNames") {
            leafNames shouldBe setOf("group", "version", "exclusions", "config")
        }
    }

    test("scales to a larger fan-in without poison (the heavier benchmark point)") {
        val (registry, contributions, config) = build(contributorCount = 16, keyCount = 40)
        val resolution = DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry)
        resolution.environment.warnings shouldHaveSize 0
        val result = Evaluator.evaluate(registry, config.file, config.sourceMap, resolution.environment)
        result.errors.isEmpty().shouldBeTrue()
    }
})
