package xdl.benchmark

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.EffectiveDefinitionDumper
import xdl.eval.Evaluator
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import java.util.concurrent.ConcurrentHashMap

/**
 * The results of [BatchEvaluator.eval], against those of a sequential evaluation of the same corpus.
 *
 * The test compares dumps, since the two evaluations build two registries, whose roots and records compare by identity
 * (see [xdl.eval.ResolvedRoot]). Its 300 configurations give the two fan-outs of the configurations several tasks each
 * at the default size of a task (`TARGET_CHUNK` in `BatchEvaluator.kt`).
 */
class BatchEvaluatorSpec : FunSpec({
    test("eval delivers every config's result exactly once, matching a sequential oracle") {
        val corpus = BenchmarkCorpus.generate(schemaCount = 5, configCount = 300)

        val registry = (SchemaRegistry.build(corpus.schemas) as RegistryBuildResult.Built).registry
        val expected = corpus.configs.associate { c ->
            val parsed = Parser.parse(c.documentName, c.source) as ParseResult.Valid
            val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap)
            c.documentName to EffectiveDefinitionDumper.dump(requireNotNull(result.definition))
        }

        // TODO: Fail on a second delivery of a configuration. Today `streamed` keeps the last dump of each document
        // name, so an `eval` that calls the consumer twice for each configuration passes the test.
        val streamed = ConcurrentHashMap<String, String>()
        BatchEvaluator.eval(corpus.schemas, corpus.configs) { c, r ->
            require(r.errors.isEmpty() && r.definition != null) {
                "unexpected error for ${c.documentName}: ${r.errors}"
            }
            streamed[c.documentName] = EffectiveDefinitionDumper.dump(r.definition!!)
        }

        streamed shouldBe expected
        streamed.size shouldBe corpus.configs.size
    }
})
