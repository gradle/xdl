package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.EffectiveRecord
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The activation origins of the extensions that an invocation activates where its preset is applied already
 * (`docs/specs/presets-spec.md` §6.4). One written activation is one [xdl.eval.ActivationOrigin], whatever number of
 * routes reach it, and an invocation keeps the ambient origins of the activation that it makes. The scenarios of
 * `eval-scenarios/presets-reinvocation.yaml` hold the same configurations, and their dump has no activation origins.
 */
class PresetReinvocationOriginsSpec : FunSpec({
    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "app.xdls",
                    """
                    root App { app { port: Int = 1 } }
                    extension Hot for App { hot { interval: Int = 5 } }
                    extension Deep for Hot { deep { level: Int = 0 } }
                    root Host { host { presets: [String: default]? } }
                    """.trimIndent(),
                ),
            ),
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }
    val settings = "host {\n  presets [\n    deps: hot { deep { level 1 } }\n    stack: app { deps {} }\n  ]\n}\n"
    val resolution = run {
        val parsed = Parser.parse("settings.xdl", settings) as ParseResult.Valid
        val contributions = DefaultsComposer.contributionsFor(
            "settings.xdl", parsed.file, registry, LayerId("settings"), ContributorId("settings.xdl"),
        )
        DefaultsComposer.resolve(contributions, Layers.single(LayerId("settings")), AuthorityOrder.NONE, registry)
    }

    // The offsets in the settings document of the activation origins of each active extension, by block name, depth
    // first.
    fun originsOf(config: String): Map<String, List<Int>> {
        val parsed = Parser.parse("config", config) as ParseResult.Valid
        val result = Evaluator.evaluate(
            registry, parsed.file, parsed.sourceMap, resolution.environment, resolution.ruleResolver,
            resolution.presetResolver("settings"),
        )
        result.errors shouldBe emptyList()
        val out = LinkedHashMap<String, List<Int>>()
        fun walk(record: EffectiveRecord) {
            for (ext in record.activeExtensions) {
                ext.activationOrigins.forEach { it.documentName shouldBe "settings.xdl" }
                out[ext.blockName] = ext.activationOrigins.map { it.loc }
                walk(ext.record)
            }
        }
        walk(result.definition!!.record)
        return out
    }

    val stackActivatesHot = settings.indexOf("deps {}")
    val depsActivatesDeep = settings.indexOf("deep {")

    test("the bundle alone reports each activation once") {
        originsOf("stack {}\n") shouldBe mapOf("hot" to listOf(stackActivatesHot), "deep" to listOf(depsActivatesDeep))
    }

    test("re-invoking the bundle's preset reports the nested activation once and keeps the bundle's") {
        originsOf("stack {\n  deps {}\n}\n") shouldBe
            mapOf("hot" to listOf(stackActivatesHot), "deep" to listOf(depsActivatesDeep))
    }

    test("an invocation with no ambient activation reports only the layer's nested one") {
        originsOf("app {\n  deps {}\n}\n") shouldBe mapOf("hot" to emptyList(), "deep" to listOf(depsActivatesDeep))
    }
})
