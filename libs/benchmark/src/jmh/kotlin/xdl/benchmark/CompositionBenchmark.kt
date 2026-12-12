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
import xdl.data.ast.ConfigFile
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.AuthorityOrder
import xdl.defaults.Contribution
import xdl.defaults.ContributorId
import xdl.defaults.DefaultsComposer
import xdl.defaults.Layers
import xdl.defaults.LayerId
import xdl.eval.DefaultsEnvironment
import xdl.eval.Evaluator
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.text.SourceMap
import java.util.concurrent.TimeUnit

/**
 * The benchmark of the composition of defaults on [CompositionCorpus], whose contributors merge the entries of a map
 * of records per key and per leaf. It measures the composition and the projection of its result apart, then together.
 *
 * See [EvaluationBenchmark] for why the class is `open`.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class CompositionBenchmark {

    @Param("8")
    @JvmField
    var contributors: Int = 0

    @Param("50")
    @JvmField
    var keys: Int = 0

    private val layer = LayerId("plugin")
    private val layers = Layers.single(layer)

    private lateinit var registry: SchemaRegistry
    private lateinit var contributions: List<Contribution>
    private lateinit var environment: DefaultsEnvironment
    private lateinit var configFile: ConfigFile
    private lateinit var configSourceMap: SourceMap

    @Setup(Level.Trial)
    open fun setUp() {
        val corpus = CompositionCorpus.generate(contributors, keys)
        registry = (SchemaRegistry.build(listOf(corpus.schema)) as RegistryBuildResult.Built).registry

        // The measured methods take the contributions parsed and extracted, so that none of them measures a parse.
        contributions = corpus.contributors.flatMap { c ->
            val parsed = Parser.parse(c.documentName, c.source) as ParseResult.Valid
            DefaultsComposer.extract(c.documentName, parsed.file, registry)
                .map { input -> Contribution(layer, ContributorId(c.documentName), input.documentName, input.rules) }
        }
        // One layer and no authority order leave any two contributors incomparable, as the dedup of agreeing points
        // requires (see `CompositionCorpus`).
        environment = DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry).environment

        val parsedConfig = Parser.parse(corpus.configDocumentName, corpus.configSource) as ParseResult.Valid
        configFile = parsedConfig.file
        configSourceMap = parsedConfig.sourceMap
    }

    /**
     * Composes the contributions with [DefaultsComposer.resolve]. `ContainerCellComposer.resolveMap` in `:xdl-defaults`
     * composes the map cell, with:
     *
     * - the dedup of agreeing points;
     * - the scan of the leaves of each key, `scanLeaf`;
     * - the fold of each record value per leaf, `foldRecordValue` in `:xdl-eval`.
     */
    @Benchmark
    open fun resolveEnvironment(blackhole: Blackhole) {
        blackhole.consume(DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry))
    }

    /**
     * Evaluates the configuration against the environment that [setUp] composes. The evaluator projects the composed
     * map into the definition with `buildMapValue` and `buildRecordMerge`, in `ContainerProjection.kt` of `:xdl-eval`.
     */
    @Benchmark
    open fun projectOnly(blackhole: Blackhole) {
        blackhole.consume(Evaluator.evaluate(registry, configFile, configSourceMap, environment))
    }

    @Benchmark
    open fun resolveAndProject(blackhole: Blackhole) {
        val env = DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry).environment
        blackhole.consume(Evaluator.evaluate(registry, configFile, configSourceMap, env))
    }
}
