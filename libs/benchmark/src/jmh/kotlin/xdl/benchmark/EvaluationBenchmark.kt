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
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import java.util.concurrent.TimeUnit

/**
 * The benchmark of the evaluator on the corpus of [BenchmarkCorpus], from the sources of the schemas to the evaluated
 * configurations. Its methods measure that path or a part of it. [buildRegistryAndEvaluateAll] and [batchEvaluate]
 * build the registry inside the measured method.
 *
 * Deliberate: the class is `open` in its source, and not opened by the `kotlin-allopen` plugin, which would add a
 * plugin to the build. JMH's bytecode generator rejects a final class.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class EvaluationBenchmark {

    @Param("50")
    @JvmField
    var schemaCount: Int = 0

    @Param("1000")
    @JvmField
    var configCount: Int = 0

    private var schemas: List<NamedSchema> = emptyList()
    private var configs: List<BenchmarkCorpus.ConfigSource> = emptyList()
    private lateinit var registry: SchemaRegistry

    @Setup(Level.Trial)
    open fun setUp() {
        val corpus = BenchmarkCorpus.generate(schemaCount, configCount)
        schemas = corpus.schemas
        configs = corpus.configs
        registry = (SchemaRegistry.build(schemas) as RegistryBuildResult.Built).registry
    }

    @Benchmark
    open fun buildRegistryAndEvaluateAll(blackhole: Blackhole) {
        val built = SchemaRegistry.build(schemas) as RegistryBuildResult.Built
        val registry = built.registry
        for (config in configs) {
            val parsed = Parser.parse(config.documentName, config.source) as ParseResult.Valid
            blackhole.consume(Evaluator.evaluate(registry, parsed.file, parsed.sourceMap))
        }
    }

    /**
     * Evaluates the corpus with [BatchEvaluator.eval], which builds the registry too. The consumer throws on a result
     * with an error or no definition, so that the method does not measure the evaluation of an invalid configuration.
     */
    @Benchmark
    open fun batchEvaluate(blackhole: Blackhole) {
        BatchEvaluator.eval(schemas, configs) { _, r ->
            require(r.errors.isEmpty() && r.definition != null)
            blackhole.consume(r)
        }
    }

    /**
     * Parses each configuration and evaluates it against the registry of [setUp]. It leaves out the build of the
     * registry, which several configurations share (`docs/specs/schema-registry.md` §7.1).
     */
    @Benchmark
    open fun evaluateConfigsOnly(blackhole: Blackhole) {
        for (config in configs) {
            val parsed = Parser.parse(config.documentName, config.source) as ParseResult.Valid
            blackhole.consume(Evaluator.evaluate(registry, parsed.file, parsed.sourceMap))
        }
    }

    /**
     * Parses each configuration, with no evaluation. It measures a change to the parser of the configuration language
     * apart from the evaluation, which [evaluateConfigsOnly] adds.
     */
    @Benchmark
    open fun parseConfigsOnly(blackhole: Blackhole) {
        for (config in configs) {
            blackhole.consume(Parser.parse(config.documentName, config.source) as ParseResult.Valid)
        }
    }

    /**
     * Parses each schema, with no registry build. It measures a change to the parser of the schema language apart from
     * the build, which [buildRegistryAndEvaluateAll] adds with `-p configCount=0`.
     */
    @Benchmark
    open fun parseSchemasOnly(blackhole: Blackhole) {
        for (schema in schemas) {
            blackhole.consume(xdl.schema.Parser.parse(schema.documentName, schema.source))
        }
    }
}
