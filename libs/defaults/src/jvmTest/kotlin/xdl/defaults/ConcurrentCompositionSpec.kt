package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import xdl.data.ast.NamedBlock
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.EffectiveDefinitionDumper
import xdl.eval.EvalErrorFormatter
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The immutability of a [xdl.eval.DefaultsEnvironment] under evaluations in parallel, which its doc comment states.
 * Two environments, each built once by [DefaultsComposer.resolve], hold a container cell that three rules compose and
 * a record that two rules merge. For each environment, one configuration leaves the property out, and each other one
 * adds a contribution of its own. The test asserts that the evaluations of a configuration agree, and agree with one
 * against an environment built apart.
 */
class ConcurrentCompositionSpec : FunSpec({

    fun rule(source: String): NamedBlock {
        val parsed = DataParser.parse("rule", source)
        check(parsed is DataParseResult.Valid) { "rule failed to parse: $parsed" }
        return parsed.file.bodies.single()
    }

    context("one composed container cell") {
        val schema = NamedSchema(
            documentName = "schema.xdls",
            source = """
                root Build {
                  build {
                    tags: [String]?
                  }
                }
            """.trimIndent(),
        )

        fun registry(): SchemaRegistry {
            val build = SchemaRegistry.build(listOf(schema))
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            return build.registry
        }

        // Three rules of one cell. `plugin-b` depends on `plugin-a`, so its `remove` reaches the `append` of
        // `plugin-a`, and the settings layer is above both plugins.
        val pluginA = Contribution(
            LayerId("plugin"), ContributorId("plugin-a"), "plugin-a",
            listOf(rule("""build { tags { prepend ["1", "2"] append ["max"] } }""")),
        )
        val pluginB = Contribution(
            LayerId("plugin"), ContributorId("plugin-b"), "plugin-b",
            listOf(rule("""build { tags { remove ["max"] } }""")),
        )
        val settingsContribution = Contribution(
            LayerId("settings"), ContributorId("settings"), "settings",
            listOf(rule("""build { tags { append ["3"] } }""")),
        )
        val layers = Layers.of(listOf(LayerId("plugin"), LayerId("settings")))
        val authority = AuthorityOrder.reachability(mapOf(ContributorId("plugin-b") to setOf(ContributorId("plugin-a"))))

        val configs = listOf(
            "config-bare-seed" to """
                build {
                  tags ["zero"]
                }
            """.trimIndent(),
            "config-sticky-op" to """
                build {
                  tags { prepend ["front"] append ["back"] }
                }
            """.trimIndent(),
            "config-reset" to """
                build {
                  tags { reset ["only"] }
                }
            """.trimIndent(),
            "config-absent" to """
                build {
                }
            """.trimIndent(),
        )

        fun contributions() = listOf(pluginA, pluginB, settingsContribution)

        test("concurrent B4 projections of one composed cell are self-consistent") {
            val reg = registry()
            val resolution = DefaultsComposer.resolve(contributions(), layers, authority, reg)

            val results = runParallel(reg, resolution, configs, iterations = 200, threads = 8)
            val grouped = results.groupBy({ it.first }, { it.second })
            for ((id, outputs) in grouped) {
                check(outputs.isNotEmpty()) { "config '$id' produced no parallel results" }
                val canonical = outputs.first()
                outputs.forEach { it shouldBe canonical }
            }
        }

        test("concurrent B4 projections match a baseline computed against a separately-built environment") {
            val concurrentRegistry = registry()
            val concurrentResolution = DefaultsComposer.resolve(contributions(), layers, authority, concurrentRegistry)
            val parallel = runParallel(concurrentRegistry, concurrentResolution, configs, iterations = 50, threads = 8)
            val parallelByConfig = parallel.groupBy({ it.first }, { it.second }).mapValues { (_, outputs) -> outputs.first() }

            val baselineRegistry = registry()
            val baselineResolution = DefaultsComposer.resolve(contributions(), layers, authority, baselineRegistry)
            for ((id, source) in configs) {
                val expected = evaluateOnce(baselineRegistry, baselineResolution, source)
                val actual = parallelByConfig[id] ?: error("config '$id' had no parallel result")
                actual shouldBe expected
            }
        }
    }

    context("one default-materialized merged record") {
        // A record that two contributors merge, leaf by leaf, and that the defaults materialize where it is
        // not written in the configuration (`docs/specs/composable-defaults-spec.md` §7).

        val mergeSchema = NamedSchema(
            "merge.xdls",
            """
            record Res { a: String?  b: String? }
            root Svc { svc { res: Res? } }
            root Host { host { defaults: [default]? } }
            """.trimIndent(),
        )
        fun mergeRegistry(): SchemaRegistry {
            val build = SchemaRegistry.build(listOf(mergeSchema))
            check(build is RegistryBuildResult.Built) { "merge registry build failed: $build" }
            return build.registry
        }
        // `c1` writes a body in `res`, which marks the record present at `(Svc, res)` and writes the leaf at
        // `(Svc, [res:Res], a)`. `c2` writes a leaf of every `Res`.
        fun mergeContributions() = listOf(
            Contribution(LayerId("settings"), ContributorId("c1"), "c1", listOf(rule("""svc { res { a "x" } }"""))),
            Contribution(LayerId("settings"), ContributorId("c2"), "c2", listOf(rule("""Res { b "y" }"""))),
        )
        val mergeLayers = Layers.single(LayerId("settings"))
        val mergeConfigs = listOf(
            "svc-absent-materializes" to "svc {\n}",
            "svc-present-merges" to "svc {\n  res { a \"cfg\" }\n}",
        )

        test("concurrent projections of a default-materialized MERGED record are self-consistent + baseline-equal (B5)") {
            val reg = mergeRegistry()
            val resolution = DefaultsComposer.resolve(mergeContributions(), mergeLayers, AuthorityOrder.NONE, reg)
            val parallel = runParallel(reg, resolution, mergeConfigs, iterations = 100, threads = 8)
            val byConfig = parallel.groupBy({ it.first }, { it.second })

            val baseReg = mergeRegistry()
            val baseResolution = DefaultsComposer.resolve(mergeContributions(), mergeLayers, AuthorityOrder.NONE, baseReg)
            for ((id, source) in mergeConfigs) {
                val expected = evaluateOnce(baseReg, baseResolution, source)
                val outputs = byConfig[id] ?: error("config '$id' had no parallel result")
                outputs.forEach { it shouldBe expected }
            }
        }
    }
})

private fun runParallel(
    registry: SchemaRegistry,
    resolution: DefaultsResolution,
    configs: List<Pair<String, String>>,
    iterations: Int,
    threads: Int,
): List<Pair<String, String>> {
    val executor = Executors.newFixedThreadPool(threads)
    return try {
        val futures = (0 until iterations).map { iter ->
            executor.submit<Pair<String, String>> {
                val (id, source) = configs[iter % configs.size]
                id to evaluateOnce(registry, resolution, source)
            }
        }
        futures.map { it.get(30, TimeUnit.SECONDS) }
    } finally {
        executor.shutdown()
        executor.awaitTermination(5, TimeUnit.SECONDS)
    }
}

private fun evaluateOnce(registry: SchemaRegistry, resolution: DefaultsResolution, source: String): String {
    val parsed = DataParser.parse("config", source)
    check(parsed is DataParseResult.Valid) { "config failed to parse: $parsed" }
    val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, resolution.environment, resolution.ruleResolver)
    val definition = result.definition
    return if (definition != null && result.errors.isEmpty()) {
        EffectiveDefinitionDumper.dump(definition)
    } else {
        EvalErrorFormatter.format(result.errors, parsed.sourceMap)
    }
}
