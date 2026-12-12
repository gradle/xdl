package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser

/**
 * Concurrent evaluations against one registry, each of which gives the result that it gives when no other evaluation
 * runs (`docs/specs/schema-registry.md` §7.1). Each test builds a new registry, so that no earlier evaluation has set
 * any of its state. When every thread changes the shared state in the same way, only a comparison with a registry built
 * apart fails.
 */
class ConcurrentEvaluationSpec : FunSpec({
    val schemaSource = NamedSchema(
        documentName = "schema.xdls",
        source = """
            root JavaLibrary with JavaComponent {
              javaLib {
                description: String?
              }
            }

            root WebApp with JavaComponent & HotReloadable {
              webApp {
                port: Int = 8080
              }
            }

            trait JavaComponent {
              javaVersion: Int
            }

            trait HotReloadable

            extension Dependencies for JavaComponent {
              dependencies {
                api: [DependencyRef]?
              }
            }

            extension Snapshots for Dependencies {
              snapshots {
                repo: String?
              }
            }

            type DependencyRef = String | Symbol
        """.trimIndent()
    )

    val configs = listOf(
        "javaLib-minimal" to """
            javaLib {
              javaVersion 17
            }
        """.trimIndent(),
        "javaLib-with-extension" to """
            javaLib {
              javaVersion 21
              description "my lib"
              dependencies {
                api ["com.acme:core", :projects.utils]
              }
            }
        """.trimIndent(),
        "webApp-default-port" to """
            webApp {
              javaVersion 17
            }
        """.trimIndent(),
        "javaLib-missing-required" to """
            javaLib {
            }
        """.trimIndent(),
        // `snapshots` inside `dependencies`, an extension whose target is another extension. Its evaluation reads the
        // applicable extensions of an extension body.
        "javaLib-nested-extension" to """
            javaLib {
              javaVersion 17
              dependencies {
                api ["com.acme:core"]
                snapshots {
                  repo "https://snapshots.example.com/"
                }
              }
            }
        """.trimIndent(),
    )

    test("concurrent evaluations against a fresh registry are self-consistent") {
        val registry = newRegistry(schemaSource)

        val results = runParallel(registry, configs, iterations = 200, threads = 8)

        val grouped: Map<String, List<String>> = results.groupBy({ it.first }, { it.second })
        for ((id, outputs) in grouped) {
            check(outputs.isNotEmpty()) { "config '$id' produced no parallel results" }
            val canonical = outputs.first()
            outputs.forEach { it shouldBe canonical }
        }
    }

    test("concurrent results match a baseline computed against a separately-built registry") {
        val concurrentRegistry = newRegistry(schemaSource)
        val parallel = runParallel(concurrentRegistry, configs, iterations = 50, threads = 8)
        val parallelByConfig: Map<String, String> =
            parallel.groupBy({ it.first }, { it.second }).mapValues { (_, outputs) -> outputs.first() }

        val baselineRegistry = newRegistry(schemaSource)
        for ((id, source) in configs) {
            val expected = evaluateOnce(baselineRegistry, source)
            val actual = parallelByConfig[id] ?: error("config '$id' had no parallel result")
            actual shouldBe expected
        }
    }

    context("a universe whose root hosts defaults rules") {
        // The tests give no rule resolver. `DefaultDefaultsRuleResolver` in `EvaluatorImpl.kt` then resolves every
        // rule, and all the threads share it.
        val defaultsSchema = NamedSchema(
            documentName = "defaults-schema.xdls",
            source = """
                root Host {
                  host {
                    name: String?
                    defaults: [default]?
                  }
                }

                root Lib with Tagged {
                  lib {
                    version: Int
                  }
                }

                trait Tagged {
                  tag: String?
                }
            """.trimIndent()
        )

        val defaultsConfigs = listOf(
            "host-root-default" to """
                host {
                  name "h1"
                  defaults [
                    lib { version 9 }
                  ]
                }
            """.trimIndent(),
            "host-trait-default" to """
                host {
                  name "h2"
                  defaults [
                    Tagged { tag "shared" }
                  ]
                }
            """.trimIndent(),
            "host-defaults-body-type-error" to """
                host {
                  name "h3"
                  defaults [
                    lib { version "oops" }
                  ]
                }
            """.trimIndent(),
        )

        test("concurrent eval of defaults-rule configs is self-consistent and matches a baseline (shared resolver)") {
            val concurrentRegistry = newRegistry(defaultsSchema)
            val parallel = runParallel(concurrentRegistry, defaultsConfigs, iterations = 100, threads = 8)

            val grouped: Map<String, List<String>> = parallel.groupBy({ it.first }, { it.second })
            for ((id, outputs) in grouped) {
                check(outputs.isNotEmpty()) { "config '$id' produced no parallel results" }
                val canonical = outputs.first()
                outputs.forEach { it shouldBe canonical }
            }

            val baselineRegistry = newRegistry(defaultsSchema)
            for ((id, source) in defaultsConfigs) {
                val expected = evaluateOnce(baselineRegistry, source)
                val actual = grouped[id]?.first() ?: error("config '$id' had no parallel result")
                actual shouldBe expected
            }
        }
    }
})

private fun newRegistry(schema: NamedSchema): SchemaRegistry {
    val build = SchemaRegistry.build(listOf(schema))
    check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
    return build.registry
}

private fun runParallel(
    registry: SchemaRegistry,
    configs: List<Pair<String, String>>,
    iterations: Int,
    threads: Int,
): List<Pair<String, String>> {
    val executor = Executors.newFixedThreadPool(threads)
    return try {
        val futures = (0 until iterations).map { iter ->
            executor.submit<Pair<String, String>> {
                val (id, source) = configs[iter % configs.size]
                id to evaluateOnce(registry, source)
            }
        }
        futures.map { it.get(30, TimeUnit.SECONDS) }
    } finally {
        executor.shutdown()
        executor.awaitTermination(5, TimeUnit.SECONDS)
    }
}

private fun evaluateOnce(registry: SchemaRegistry, source: String): String {
    val parsed = DataParser.parse("config", source)
    check(parsed is DataParseResult.Valid) { "config failed to parse: $parsed" }
    val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap)
    return if (result.definition != null && result.errors.isEmpty()) {
        EffectiveDefinitionDumper.dump(result.definition)
    } else {
        EvalErrorFormatter.format(result.errors, parsed.sourceMap)
    }
}
