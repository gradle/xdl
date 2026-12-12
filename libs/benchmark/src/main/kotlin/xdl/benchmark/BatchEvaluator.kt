package xdl.benchmark

import xdl.benchmark.BatchEvaluator.POOL
import xdl.benchmark.BatchEvaluator.parallelMap
import xdl.eval.*
import java.util.concurrent.Callable
import java.util.concurrent.ForkJoinPool

/**
 * The evaluator of a batch of configurations against one set of schemas, on a pool of worker threads, which
 * `EvaluationBenchmark.batchEvaluate` measures. The workers share one registry, which concurrent evaluations may read
 * (see [Evaluator]).
 */
object BatchEvaluator {

    private val POOL = ForkJoinPool(Runtime.getRuntime().availableProcessors())

    /**
     * The target number of items of a fan-out task ([taskCount]). The system property `xdl.bench.targetChunk` sets
     * another, for an experiment.
     */
    private val TARGET_CHUNK = System.getProperty("xdl.bench.targetChunk")?.toIntOrNull() ?: 16

    /**
     * The number of fan-out tasks for [n] items.
     *
     * Deliberate: a large batch gives each worker many tasks of at most [TARGET_CHUNK] items, and not one task per
     * worker.
     * The configurations of the corpus differ in size and in the extensions they activate. With one task per worker,
     * the fan-out lasts as long as its slowest task. Work stealing then has no task left to give an idle worker.
     */
    private fun taskCount(n: Int): Int =
        minOf(n, maxOf(POOL.parallelism, (n + TARGET_CHUNK - 1) / TARGET_CHUNK))

    /** A configuration of the batch with its parse, which the parse fan-out hands to the evaluation fan-out. */
    private class ParsedConfig(
        val config: BenchmarkCorpus.ConfigSource,
        val file: xdl.data.ast.ConfigFile,
        val sourceMap: xdl.text.SourceMap,
    )

    /**
     * Evaluates each configuration of [configs] against the registry of [schemas], and passes each result to
     * [consume] when its evaluation ends. [consume] must be thread-safe, since it can run on several worker threads at
     * once.
     *
     * Deliberate: it passes the results in the order in which their evaluations end, and returns no list in the order
     * of [configs]. It then holds no effective definition beyond the call of [consume] that takes it, and the consumer
     * reads the first results while the others evaluate.
     *
     * @throws ClassCastException when the registry build of [schemas] fails.
     * @throws java.util.concurrent.ExecutionException with the failure in its chain of causes, when:
     *   - a schema does not parse;
     *   - the registry builds, and a configuration does not parse;
     *   - [consume] throws.
     */
    fun eval(
        schemas: List<NamedSchema>,
        configs: List<BenchmarkCorpus.ConfigSource>,
        consume: (BenchmarkCorpus.ConfigSource, EvaluationResult) -> Unit,
    ) {
        // The parse of the configurations runs on the pool while the schemas parse and this thread builds the
        // registry, since it reads no registry.
        val configFuture = POOL.submit(Callable { parallelMap(configs) { c -> parseConfig(c) } })
        val parsedSchemas = parallelMap(schemas) { s -> parseSchema(s) }
        val registry = (SchemaRegistry.buildFromParsed(parsedSchemas) as RegistryBuildResult.Built).registry
        val parsedConfigs = configFuture.get()
        parallelForEach(parsedConfigs) { p ->
            consume(p.config, Evaluator.evaluate(registry, p.file, p.sourceMap))
        }
    }

    private fun parseConfig(c: BenchmarkCorpus.ConfigSource): ParsedConfig {
        val r = xdl.data.Parser.parse(c.documentName, c.source) as xdl.data.ParseResult.Valid
        return ParsedConfig(c, r.file, r.sourceMap)
    }

    private fun parseSchema(s: NamedSchema): ParsedNamedSchema {
        val r = xdl.schema.Parser.parse(s.documentName, s.source) as xdl.schema.ParseResult.Valid
        return ParsedNamedSchema(s.documentName, r.file, r.sourceMap)
    }

    /**
     * The results of [f] over [items], in the order of [items], computed on [POOL] in [taskCount] chunks of
     * consecutive items. Each task writes the results of its chunk into its slots of one array, so that the tasks share
     * no accumulator. The `get` of every task orders its writes before this function reads the array.
     */
    private fun <T, R> parallelMap(items: List<T>, f: (T) -> R): List<R> {
        val n = items.size
        if (n == 0) return emptyList()
        val out = arrayOfNulls<Any?>(n)
        val w = taskCount(n)
        val chunk = (n + w - 1) / w
        val tasks = (0 until w).map { k ->
            Callable {
                val lo = k * chunk
                val hi = minOf(lo + chunk, n)
                var i = lo
                while (i < hi) {
                    out[i] = f(items[i]); i++
                }
            }
        }
        POOL.invokeAll(tasks).forEach { it.get() }
        // Each slot holds the result of `f` for its item, since the chunks cover every index.
        @Suppress("UNCHECKED_CAST")
        return out.asList() as List<R>
    }

    /**
     * Applies [f] to each of [items] on [POOL], in the chunks of [parallelMap]. [f] must be thread-safe, since it can
     * run on several worker threads at once.
     */
    private fun <T> parallelForEach(items: List<T>, f: (T) -> Unit) {
        val n = items.size
        if (n == 0) return
        val w = taskCount(n)
        val chunk = (n + w - 1) / w
        val tasks = (0 until w).map { k ->
            Callable {
                val lo = k * chunk
                val hi = minOf(lo + chunk, n)
                var i = lo
                while (i < hi) {
                    f(items[i]); i++
                }
            }
        }
        POOL.invokeAll(tasks).forEach { it.get() }
    }
}
