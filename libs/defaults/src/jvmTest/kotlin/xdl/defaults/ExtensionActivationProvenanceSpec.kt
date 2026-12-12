package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.ActivationOrigin
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The origins of an extension that rules activate (`docs/specs/effective-view.md` §3.2), from the extraction of the
 * rules to `EffectiveExtension.activationOrigins` in the effective tree. Every rule that activates the extension keeps
 * its [ActivationOrigin] (`docs/specs/composable-defaults-spec.md` §7). The origins of the rules of one head are in
 * contribution order.
 */
class ExtensionActivationProvenanceSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    package demo
                    trait Buildable
                    root Host with Buildable {
                      host {
                        defaults: [default]?
                      }
                    }
                    extension Toolchain for Buildable {
                      toolchain {
                        vendor: String = "adoptium"
                      }
                    }
                    """.trimIndent(),
                ),
            ),
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    fun contribution(documentName: String, layer: String, source: String): Contribution {
        val parsed = Parser.parse(documentName, source)
        check(parsed is ParseResult.Valid) { "contributor failed to parse: $parsed" }
        val inputs = DefaultsComposer.extract(documentName, parsed.file, registry)
        val rules = inputs.flatMap { it.rules }
        return Contribution(LayerId(layer), ContributorId(documentName), documentName, rules)
    }

    test("a single rule-side activation (no config activation) carries its own rule-body site as the origin") {
        val plugin = contribution(
            "plugin-a.xdl", "plugin",
            """
            host {
              defaults [
                Buildable { toolchain { } }
              ]
            }
            """.trimIndent(),
        )
        val resolution = DefaultsComposer.resolve(listOf(plugin), Layers.single(LayerId("plugin")), AuthorityOrder.NONE, registry)
        resolution.environment.errors shouldBe emptyList()

        val configSource = "host {\n}\n"
        val parsedConfig = Parser.parse("config", configSource)
        check(parsedConfig is ParseResult.Valid)
        val result = Evaluator.evaluate(
            registry, parsedConfig.file, parsedConfig.sourceMap, resolution.environment,
            defaultsRuleResolver = resolution.ruleResolver,
        )
        result.errors shouldBe emptyList()

        val ext = result.definition!!.record.activeExtensions.single { it.blockName == "toolchain" }
        ext.nameLoc shouldBe -1 // no config activation of its own
        ext.activationOrigins.size shouldBe 1
        val origin = ext.activationOrigins.single()
        origin.documentName shouldBe "plugin-a.xdl"
        origin.layer shouldBe "plugin"
    }

    test("two rules from two different documents both activating the same extension are both retained, in order") {
        val pluginA = contribution(
            "plugin-a.xdl", "plugin",
            """
            host {
              defaults [
                Buildable { toolchain { } }
              ]
            }
            """.trimIndent(),
        )
        val pluginB = contribution(
            "plugin-b.xdl", "plugin",
            """
            host {
              defaults [
                Host { toolchain { } }
              ]
            }
            """.trimIndent(),
        )
        val resolution = DefaultsComposer.resolve(
            listOf(pluginA, pluginB), Layers.single(LayerId("plugin")), AuthorityOrder.NONE, registry,
        )
        resolution.environment.errors shouldBe emptyList()

        val configSource = "host {\n}\n"
        val parsedConfig = Parser.parse("config", configSource)
        check(parsedConfig is ParseResult.Valid)
        val result = Evaluator.evaluate(
            registry, parsedConfig.file, parsedConfig.sourceMap, resolution.environment,
            defaultsRuleResolver = resolution.ruleResolver,
        )
        result.errors shouldBe emptyList()

        val ext = result.definition!!.record.activeExtensions.single { it.blockName == "toolchain" }
        ext.activationOrigins.map { it.documentName } shouldBe listOf("plugin-a.xdl", "plugin-b.xdl")
        ext.activationOrigins.forEach { it.layer shouldBe "plugin" }
    }

    test("config's own activation and a rule's per-target activation on the same extension coexist") {
        val plugin = contribution(
            "plugin-a.xdl", "plugin",
            """
            host {
              defaults [
                Buildable { toolchain { } }
              ]
            }
            """.trimIndent(),
        )
        val resolution = DefaultsComposer.resolve(listOf(plugin), Layers.single(LayerId("plugin")), AuthorityOrder.NONE, registry)
        resolution.environment.errors shouldBe emptyList()

        val configSource = "host {\n  toolchain {\n  }\n}\n"
        val parsedConfig = Parser.parse("config", configSource)
        check(parsedConfig is ParseResult.Valid)
        val result = Evaluator.evaluate(
            registry, parsedConfig.file, parsedConfig.sourceMap, resolution.environment,
            defaultsRuleResolver = resolution.ruleResolver,
        )
        result.errors shouldBe emptyList()

        val ext = result.definition!!.record.activeExtensions.single { it.blockName == "toolchain" }
        ext.nameLoc shouldBe configSource.indexOf("toolchain")
        configSource.substring(ext.nameLoc, ext.nameEndLoc) shouldBe "toolchain"
        ext.activationOrigins.map { it.documentName } shouldBe listOf("plugin-a.xdl")
    }

    context("activation paths") {
        // See `docs/specs/composable-defaults-spec.md` §7.2.

        val pathRegistry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "paths.xdls",
                        """
                        package demo
                        trait Svc { placeholder: Bool? }
                        root SvcA with Svc { svcA { name: String } }
                        root SvcB with Svc { svcB { name: String } }
                        extension Outer for SvcA & SvcB { outer { } }
                        extension Inner for Outer { inner { x: Int = 0 } }
                        root PathHost { pathHost { defaults: [default]? } }
                        """.trimIndent(),
                    ),
                ),
            )
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            build.registry
        }

        fun pathContribution(documentName: String, layer: String, source: String): Contribution {
            val parsed = Parser.parse(documentName, source)
            check(parsed is ParseResult.Valid) { "contributor failed to parse: $parsed" }
            val inputs = DefaultsComposer.extract(documentName, parsed.file, pathRegistry)
            return Contribution(LayerId(layer), ContributorId(documentName), documentName, inputs.flatMap { it.rules })
        }

        fun innerOriginsFor(config: String): List<ActivationOrigin> {
            val contribution = pathContribution(
                "settings.gradle.xdl", "settings",
                """
                pathHost {
                  defaults [
                    svcA { outer { inner { } } }
                    outer { inner { } }
                  ]
                }
                """.trimIndent(),
            )
            val resolution = DefaultsComposer.resolve(
                listOf(contribution), Layers.single(LayerId("settings")), AuthorityOrder.NONE, pathRegistry,
            )
            resolution.environment.errors shouldBe emptyList()
            val parsedConfig = Parser.parse("config", config)
            check(parsedConfig is ParseResult.Valid) { "config failed to parse: $parsedConfig" }
            val result = Evaluator.evaluate(
                pathRegistry, parsedConfig.file, parsedConfig.sourceMap, resolution.environment,
                defaultsRuleResolver = resolution.ruleResolver,
            )
            result.errors shouldBe emptyList()
            val outer = result.definition!!.record.activeExtensions.single { it.blockName == "outer" }
            return outer.record.activeExtensions.single { it.blockName == "inner" }.activationOrigins
        }

        test("a nested activation's origins union every path that suffix-matches the chain") {
            // The chain `[SvcA, Outer]`, which both rules reach.
            innerOriginsFor("svcA { name \"a\" }\n").size shouldBe 2
            // The chain `[SvcB, Outer]`, which only the rule headed by `outer` reaches.
            innerOriginsFor("svcB { name \"b\" outer { } }\n").size shouldBe 1
        }
    }
})
