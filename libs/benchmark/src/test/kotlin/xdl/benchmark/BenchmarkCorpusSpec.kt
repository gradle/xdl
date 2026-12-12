package xdl.benchmark

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.Evaluator
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The validity of [BenchmarkCorpus] as the input of `EvaluationBenchmark`, at the counts of these tests: distinct
 * inputs that evaluate with no error and activate extensions.
 */
class BenchmarkCorpusSpec : FunSpec({

    test("generate produces the requested number of distinct schemas and configs") {
        val corpus = BenchmarkCorpus.generate(schemaCount = 50, configCount = 1000)

        corpus.schemas shouldHaveSize 50
        corpus.configs shouldHaveSize 1000
        corpus.schemas.map { it.documentName }.toSet() shouldHaveSize 50
        corpus.schemas.map { it.source }.toSet() shouldHaveSize 50
        corpus.configs.map { it.documentName }.toSet() shouldHaveSize 1000
        corpus.configs.map { it.source }.toSet() shouldHaveSize 1000
    }

    test("every config is between 5 and 15 physical lines") {
        val corpus = BenchmarkCorpus.generate(schemaCount = 50, configCount = 1000)

        corpus.configs.forEach { config ->
            // The newlines of a configuration count its lines, since `configSource` ends it with one newline.
            val lines = config.source.count { it == '\n' }
            withClue("config has $lines lines:\n${config.source}") {
                (lines in 5..15) shouldBe true
            }
        }
    }

    test("the registry builds without errors from the generated schemas") {
        val corpus = BenchmarkCorpus.generate(schemaCount = 50, configCount = 1000)

        SchemaRegistry.build(corpus.schemas).shouldBeInstanceOf<RegistryBuildResult.Built>()
    }

    test("every config parses and evaluates cleanly against the registry") {
        val corpus = BenchmarkCorpus.generate(schemaCount = 50, configCount = 1000)
        val registry = (SchemaRegistry.build(corpus.schemas) as RegistryBuildResult.Built).registry

        corpus.configs.forEach { config ->
            val parsed = Parser.parse(config.documentName, config.source)
            parsed.shouldBeInstanceOf<ParseResult.Valid>()
            val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap)
            withClue("config:\n${config.source}\nerrors: ${result.errors}") {
                result.errors shouldHaveSize 0
                result.definition shouldNotBe null
            }
        }
    }

    test("the corpus actually exercises extension activation (active and applicable-but-inactive)") {
        val corpus = BenchmarkCorpus.generate(schemaCount = 50, configCount = 1000)
        val registry = (SchemaRegistry.build(corpus.schemas) as RegistryBuildResult.Built).registry

        val activeCounts = corpus.configs.map { config ->
            val parsed = Parser.parse(config.documentName, config.source) as ParseResult.Valid
            val def = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap).definition
            requireNotNull(def) { "config did not produce a definition:\n${config.source}" }
            def.record.activeExtensions.size
        }

        withClue("extension-activation distribution across shapes: ${activeCounts.groupingBy { it }.eachCount()}") {
            // See the shapes of `configSource`.
            activeCounts.any { it == 0 } shouldBe true
            activeCounts.any { it == 1 } shouldBe true
            activeCounts.any { it == 2 } shouldBe true
            (activeCounts.count { it >= 1 } > corpus.configs.size / 2) shouldBe true
        }
    }

    test("the corpus size tracks its parameters and stays valid for small inputs") {
        val corpus = BenchmarkCorpus.generate(schemaCount = 3, configCount = 12)

        corpus.schemas shouldHaveSize 3
        corpus.configs shouldHaveSize 12
        val registry = (SchemaRegistry.build(corpus.schemas) as RegistryBuildResult.Built).registry
        corpus.configs.forEach { config ->
            val parsed = Parser.parse(config.documentName, config.source) as ParseResult.Valid
            Evaluator.evaluate(registry, parsed.file, parsed.sourceMap).errors shouldHaveSize 0
        }
    }
})
