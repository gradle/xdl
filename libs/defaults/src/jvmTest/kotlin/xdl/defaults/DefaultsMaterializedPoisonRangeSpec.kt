package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The range of the error at a use of a nested poison, which `emitMaterializedPoisons` in `EvaluatorImpl` locates at
 * the enclosing instance (`docs/specs/composable-defaults-spec.md` §6.4). A golden scenario compares only the start of
 * an error, as `file:line:column`, and this test compares the text of the range.
 */
class DefaultsMaterializedPoisonRangeSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    package demo
                    trait Deps { deps: [String: [String: String]]? }
                    root Project with Deps {
                      project {
                        name: String
                      }
                    }
                    root Host {
                      host {
                        defaults: [default]?
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    /** The contribution of the rules of [source] at the layer `plugin`, with [documentName] as its contributor. */
    fun contribution(documentName: String, source: String): Contribution {
        val parsed = Parser.parse(documentName, source)
        check(parsed is ParseResult.Valid) { "contributor failed to parse: $parsed" }
        val inputs = DefaultsComposer.extract(documentName, parsed.file, registry)
        val rules = inputs.flatMap { it.rules }
        return Contribution(LayerId("plugin"), ContributorId(documentName), documentName, rules)
    }

    test("a materialized nested-leaf poison's range is exactly the enclosing top-level block's text") {
        val pluginA = contribution(
            "plugin-a",
            """
            host {
              defaults [
                Deps { deps { put [groovy: { put [v: "1"] }] } }
              ]
            }
            """.trimIndent(),
        )
        val pluginB = contribution(
            "plugin-b",
            """
            host {
              defaults [
                Deps { deps { put [groovy: { put [v: "2"] }] } }
              ]
            }
            """.trimIndent(),
        )
        val resolution = DefaultsComposer.resolve(
            listOf(pluginA, pluginB),
            Layers.single(LayerId("plugin")),
            AuthorityOrder.NONE,
            registry,
        )

        val configSource = """
            project {
              name "touched"
              deps { put [groovy: { put [w: "3"] }] }
            }
        """.trimIndent()
        val parsedConfig = Parser.parse("config", configSource)
        check(parsedConfig is ParseResult.Valid) { "config failed to parse: $parsedConfig" }

        val result = Evaluator.evaluate(
            registry, parsedConfig.file, parsedConfig.sourceMap, resolution.environment,
            defaultsRuleResolver = resolution.ruleResolver,
        )
        val poisonErrors = result.errors.filter { it.message.contains("conflicting defaults for property 'deps'") }
        poisonErrors.size shouldBe 1
        val error = poisonErrors.single()
        configSource.substring(error.loc, error.endLoc) shouldBe configSource
    }
})
