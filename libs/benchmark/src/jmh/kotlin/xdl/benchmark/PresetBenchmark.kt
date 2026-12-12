package xdl.benchmark

import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Fork
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Measurement
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.Warmup
import org.openjdk.jmh.infra.Blackhole
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.AuthorityOrder
import xdl.defaults.Contribution
import xdl.defaults.ContributorId
import xdl.defaults.DefaultsComposer
import xdl.defaults.Layers
import xdl.defaults.LayerId
import xdl.defaults.presetResolver
import xdl.eval.Evaluator
import xdl.eval.PresetResolver
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import java.util.concurrent.TimeUnit

/**
 * The benchmark of the invocation of presets (`docs/specs/presets-spec.md` §6) on the corpus of [PresetCorpus]. It
 * measures the evaluation of the usages, which invoke the presets, beside the evaluation of their direct twins
 * (`PresetCorpus.directSource`), which invoke none. The difference of the two compares an invocation with a text that
 * has its effective definition.
 *
 * At `chainDepth > 0`, each preset starts a chain of references. [resolveAndEvaluateAll] composes the chains, so that
 * its time shows the cost of their composition at each depth. [evaluatePresetUsages] reads the composed layers and
 * walks no reference (§14). The composed layer of a chain holds the cells of one nested record per link, which a
 * usage projects as its direct twin does (§17.5).
 *
 * At `refineDepth > 0`, each preset starts a chain of refinements, which the composition resolves as it resolves
 * references (§17.3).
 *
 * See [EvaluationBenchmark] for why the class is `open`.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class PresetBenchmark {

    @Param("5")
    @JvmField
    var presetCount: Int = 0

    @Param("1000")
    @JvmField
    var usageCount: Int = 0

    @Param("0")
    @JvmField
    var chainDepth: Int = 0

    @Param("0")
    @JvmField
    var refineDepth: Int = 0

    private val layerId = LayerId("settings")
    private val layers = Layers.single(layerId)
    private val contributor = ContributorId("settings")

    private lateinit var registry: SchemaRegistry
    private lateinit var contributions: List<Contribution>
    private lateinit var resolution: xdl.defaults.DefaultsResolution
    private lateinit var resolver: PresetResolver
    private var usageConfigs: List<PresetCorpus.ConfigSource> = emptyList()
    private var directConfigs: List<PresetCorpus.ConfigSource> = emptyList()

    @Setup(Level.Trial)
    open fun setUp() {
        val corpus = PresetCorpus.generate(presetCount, usageCount, chainDepth, refineDepth)
        registry = (SchemaRegistry.build(listOf(corpus.schema)) as RegistryBuildResult.Built).registry

        // The measured methods take the contributions parsed and extracted, so that none of them measures the parse of
        // the host document.
        val parsedHost = Parser.parse(corpus.hostDocumentName, corpus.hostSource) as ParseResult.Valid
        contributions =
            DefaultsComposer.contributionsFor(corpus.hostDocumentName, parsedHost.file, registry, layerId, contributor)

        resolution = DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry)
        // TODO: Invoke the presets at a layer of `layers`, as `presetResolver` requires. Today `"project"` is not one,
        // and an invocation throws when its preset and the ambient rule set one container cell. The corpus writes no
        // such cell.
        resolver = resolution.presetResolver("project")

        usageConfigs = corpus.usageConfigs
        directConfigs = corpus.directConfigs
    }

    /**
     * Parses each usage and evaluates it through the resolver of [setUp]. The evaluator resolves the head of a usage in
     * the preset table, since the head names no root. The resolver merges the layer of the preset over the ambient
     * environment, once for each name (see [presetResolver]).
     */
    @Benchmark
    open fun evaluatePresetUsages(blackhole: Blackhole) {
        for (config in usageConfigs) {
            val parsed = Parser.parse(config.documentName, config.source) as ParseResult.Valid
            blackhole.consume(
                Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, resolution.environment, resolution.ruleResolver, resolver)
            )
        }
    }

    /**
     * Parses each direct twin and evaluates it with the arguments of [evaluatePresetUsages]. The evaluator does not
     * resolve the head of a direct twin in the preset table, since the head names a root.
     */
    @Benchmark
    open fun evaluateDirectUsages(blackhole: Blackhole) {
        for (config in directConfigs) {
            val parsed = Parser.parse(config.documentName, config.source) as ParseResult.Valid
            blackhole.consume(
                Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, resolution.environment, resolution.ruleResolver, resolver)
            )
        }
    }

    /**
     * Composes a resolution and builds its resolver, then parses each usage and evaluates it through them. It adds the
     * composition that [setUp] runs once for the other methods.
     */
    @Benchmark
    open fun resolveAndEvaluateAll(blackhole: Blackhole) {
        val freshResolution = DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry)
        // TODO: Invoke the presets at a layer of `layers`, as in `setUp`.
        val freshResolver = freshResolution.presetResolver("project")
        for (config in usageConfigs) {
            val parsed = Parser.parse(config.documentName, config.source) as ParseResult.Valid
            blackhole.consume(
                Evaluator.evaluate(
                    registry, parsed.file, parsed.sourceMap, freshResolution.environment, freshResolution.ruleResolver, freshResolver
                )
            )
        }
    }
}
