package xdl.benchmark

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.AuthorityOrder
import xdl.defaults.ContributorId
import xdl.defaults.DefaultsComposer
import xdl.defaults.DefaultsResolution
import xdl.defaults.PresetLayer
import xdl.defaults.Layers
import xdl.defaults.LayerId
import xdl.defaults.presetResolver
import xdl.eval.EffectiveDefinitionDumper
import xdl.eval.Evaluator
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The validity of [PresetCorpus] as the input of `PresetBenchmark`, at the counts of these tests. The preset table
 * composes with no error and no warning. Each usage evaluates through it with no error, and has the effective
 * definition of its direct twin (`PresetCorpus.directSource`), apart from provenance.
 */
class PresetCorpusSpec : FunSpec({

    val layer = LayerId("settings")
    val layers = Layers.single(layer)
    val contributor = ContributorId("settings")

    fun build(
        presetCount: Int,
        usageCount: Int,
        chainDepth: Int = 0,
        refineDepth: Int = 0,
    ): Triple<SchemaRegistry, PresetCorpus.Corpus, DefaultsResolution> {
        val corpus = PresetCorpus.generate(presetCount, usageCount, chainDepth, refineDepth)
        val registry = (SchemaRegistry.build(listOf(corpus.schema)) as RegistryBuildResult.Built).registry
        val parsedHost = Parser.parse(corpus.hostDocumentName, corpus.hostSource) as ParseResult.Valid
        val contributions =
            DefaultsComposer.contributionsFor(corpus.hostDocumentName, parsedHost.file, registry, layer, contributor)
        val resolution = DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry)
        return Triple(registry, corpus, resolution)
    }

    /**
     * [dump] with the parenthesized group that ends each line removed. That group is the provenance of a property,
     * such as ` (settings preset 'p3' for root javaLib)`, or the root on the line of the header.
     */
    fun stripProvenance(dump: String): String =
        dump.lineSequence().joinToString("\n") { it.replace(Regex(" \\([^()]*\\)$"), "") }

    fun assertSameCorpus(actual: PresetCorpus.Corpus, expected: PresetCorpus.Corpus) {
        actual.schema shouldBe expected.schema
        actual.hostDocumentName shouldBe expected.hostDocumentName
        actual.hostSource shouldBe expected.hostSource
        actual.usageConfigs shouldBe expected.usageConfigs
        actual.directConfigs shouldBe expected.directConfigs
    }

    /**
     * Asserts that [resolution] has no error and no warning, and that its preset table holds [entryCount] entries,
     * none of them poisoned.
     */
    fun assertResolvesClean(resolution: DefaultsResolution, entryCount: Int) {
        withClue("environment errors: ${resolution.environment.errors}") {
            resolution.environment.errors shouldHaveSize 0
        }
        withClue("environment warnings: ${resolution.environment.warnings}") {
            resolution.environment.warnings shouldHaveSize 0
        }
        val entries = resolution.presets.entries()
        entries.size shouldBe entryCount
        entries.values.forEach { it.shouldBeInstanceOf<PresetLayer>() }
    }

    /**
     * Asserts that each usage of [corpus], evaluated through the presets of [resolution], has the effective definition
     * of its direct twin, apart from provenance. A leaf that a preset sets has the provenance of the preset, and the
     * same leaf of the twin has the provenance of the configuration.
     */
    fun assertUsagesMatchDirectTwins(
        registry: SchemaRegistry,
        corpus: PresetCorpus.Corpus,
        resolution: DefaultsResolution,
    ) {
        // TODO: Invoke the presets at a layer of `layers`, as `presetResolver` requires. Today `"project"` is not one,
        // and an invocation throws when its preset and the ambient rule set one container cell. The corpus writes no
        // such cell.
        val resolver = resolution.presetResolver("project")

        corpus.usageConfigs.zip(corpus.directConfigs).forEach { (usage, direct) ->
            val parsedUsage = Parser.parse(usage.documentName, usage.source) as ParseResult.Valid
            val usageResult = Evaluator.evaluate(
                registry, parsedUsage.file, parsedUsage.sourceMap, resolution.environment, resolution.ruleResolver, resolver
            )
            val usageDefinition = usageResult.definition.shouldNotBeNull()

            val parsedDirect = Parser.parse(direct.documentName, direct.source) as ParseResult.Valid
            val directResult = Evaluator.evaluate(registry, parsedDirect.file, parsedDirect.sourceMap)
            val directDefinition = directResult.definition.shouldNotBeNull()

            val usageDump = EffectiveDefinitionDumper.dump(usageDefinition)
            val directDump = EffectiveDefinitionDumper.dump(directDefinition)
            withClue("usage:\n${usage.source}\ndirect:\n${direct.source}\nusage dump:\n$usageDump\ndirect dump:\n$directDump") {
                stripProvenance(usageDump) shouldBe stripProvenance(directDump)
            }
        }
    }

    test("generate is deterministic — two generates produce byte-identical corpora") {
        val a = PresetCorpus.generate(presetCount = 5, usageCount = 1000)
        val b = PresetCorpus.generate(presetCount = 5, usageCount = 1000)

        assertSameCorpus(a, b)
    }

    test("chainDepth = 0 (the default, and passed explicitly) is byte-identical to the pre-R3 corpus") {
        // The test asserts only that `generate` returns the same corpus twice, since `chainDepth` is 0 by default.
        val default = PresetCorpus.generate(presetCount = 5, usageCount = 1000)
        val explicitZero = PresetCorpus.generate(presetCount = 5, usageCount = 1000, chainDepth = 0)

        assertSameCorpus(explicitZero, default)
    }

    test("usage/direct configs are distinctly named and split exactly usageCount/presetCount per preset") {
        val corpus = PresetCorpus.generate(presetCount = 5, usageCount = 1000)

        corpus.usageConfigs shouldHaveSize 1000
        corpus.directConfigs shouldHaveSize 1000
        corpus.usageConfigs.map { it.documentName }.toSet() shouldHaveSize 1000
        corpus.directConfigs.map { it.documentName }.toSet() shouldHaveSize 1000

        val headCounts = corpus.usageConfigs.map { config ->
            val parsed = Parser.parse(config.documentName, config.source) as ParseResult.Valid
            parsed.file.bodies.single().simpleName?.name
        }.groupingBy { it }.eachCount()

        withClue("preset-invocation counts by head: $headCounts") {
            headCounts.size shouldBe 5
            headCounts.values.forEach { it shouldBe 200 }
        }
    }

    test("the resolution composes with zero errors/warnings and the table has exactly presetCount live entries") {
        val (_, _, resolution) = build(presetCount = 5, usageCount = 1000)

        assertResolvesClean(resolution, entryCount = 5)
    }

    test("every usage config evaluates error-free through the resolver") {
        val (registry, corpus, resolution) = build(presetCount = 5, usageCount = 1000)
        // TODO: Invoke the presets at a layer of `layers`, as in `assertUsagesMatchDirectTwins`.
        val resolver = resolution.presetResolver("project")

        corpus.usageConfigs.forEach { config ->
            val parsed = Parser.parse(config.documentName, config.source) as ParseResult.Valid
            val result =
                Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, resolution.environment, resolution.ruleResolver, resolver)
            withClue("config:\n${config.source}\nerrors: ${result.errors}") {
                result.errors shouldHaveSize 0
            }
            result.definition.shouldNotBeNull()
        }
    }

    test("every usage config's effective definition equals its direct twin's, modulo provenance") {
        val (registry, corpus, resolution) = build(presetCount = 5, usageCount = 1000)

        assertUsagesMatchDirectTwins(registry, corpus, resolution)
    }

    context("chainDepth > 0: a reference chain (presets-spec §14)") {
        // See `appendReferenceChain` in `PresetCorpus.kt`.

        listOf(1, 4).forEach { depth ->
            test("chainDepth=$depth — the chained corpus resolves clean, one live entry per chain link") {
                val (_, _, resolution) = build(presetCount = 5, usageCount = 25, chainDepth = depth)

                // Each of the 5 presets and each link of its chain is an entry of the table.
                assertResolvesClean(resolution, entryCount = 5 * (depth + 1))
            }

            test(
                "chainDepth=$depth — STRONG lock: a chained usage's effective definition equals its flat, " +
                    "values-inlined equivalent's, modulo provenance (flat-once-composed)"
            ) {
                val (registry, corpus, resolution) = build(presetCount = 5, usageCount = 25, chainDepth = depth)

                assertUsagesMatchDirectTwins(registry, corpus, resolution)
            }
        }
    }

    test("refineDepth = 0 (the default, and passed explicitly) is byte-identical to the flat corpus") {
        // The test asserts only that `generate` returns the same corpus twice, since `refineDepth` is 0 by default.
        val default = PresetCorpus.generate(presetCount = 5, usageCount = 1000)
        val explicitZero = PresetCorpus.generate(presetCount = 5, usageCount = 1000, refineDepth = 0)

        assertSameCorpus(explicitZero, default)
    }

    context("refineDepth > 0: a head refinement chain (presets-spec §17.3)") {
        // See `appendRefinementChain` in `PresetCorpus.kt`.

        listOf(1, 4).forEach { depth ->
            test("refineDepth=$depth — the refined corpus resolves clean, one live entry per refinement link") {
                val (_, _, resolution) = build(presetCount = 5, usageCount = 25, refineDepth = depth)

                // Each of the 5 presets and each link of its chain is an entry of the table.
                assertResolvesClean(resolution, entryCount = 5 * (depth + 1))
            }

            test(
                "refineDepth=$depth — STRONG lock: a refined usage's effective definition equals its flat, " +
                    "values-inlined equivalent's, modulo provenance (flat-once-composed)"
            ) {
                val (registry, corpus, resolution) = build(presetCount = 5, usageCount = 25, refineDepth = depth)

                assertUsagesMatchDirectTwins(registry, corpus, resolution)
            }
        }
    }
})
