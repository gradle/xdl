package xdl.defaults

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.subsequence
import io.kotest.property.checkAll
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.DiagnosticCodes
import xdl.eval.EffectiveDefinitionDumper
import xdl.eval.EvalErrorFormatter
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The layers of the golden scenarios of this module. The settings document defines the presets, and the project
 * configuration invokes them.
 */
private val LADDER = Layers.of(listOf("plugin", "settings", "project", "init").map { LayerId(it) })

/**
 * The law of a re-invocation (`docs/specs/presets-spec.md` §6.4). The invocation of a preset where it is applied
 * already gives what its body written there with no preset name gives. A bundle applies the preset and customizes it,
 * as in `b: app { pre { … } }`. The configuration then writes `b { pre {} }` or `b { hot {} }` at an activation
 * position, and `lb { dep t {} }` or `lb { dep {} }` at a value position. The two spellings give the same values,
 * order, provenance, error positions and diagnostics, with one exception. The spelling by the block name of the
 * extension warns with `W-PRESET-RESPECIFIED`, and the re-invocation does not. The test removes that warning before it
 * compares, and asserts that only the spelling by the block name has it.
 *
 * Each iteration draws the list ops of the preset, and optionally a scalar and a map put, the list ops of an ambient
 * rule, and the customization of the bundle. The name of the preset is as long as the block name of the extension, so
 * that the columns of the errors of the two spellings are equal. The scenarios of
 * `eval-scenarios/presets-reinvocation.yaml` and `eval-scenarios/presets-respecification.yaml` hold named cases of the
 * law.
 */
class PresetReinvocationPropertySpec : FunSpec({
    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "app.xdls",
                    """
                    root App { app { port: Int = 1 } }
                    extension Hot for App {
                      hot {
                        interval: Int = 5
                        names: [String]?
                        env: [String: String]?
                      }
                    }
                    record Dep { tags: [String]? }
                    root Lib { lib { dep: Dep? } }
                    root Host {
                      host {
                        defaults: [default]?
                        presets: [String: default]?
                      }
                    }
                    """.trimIndent(),
                ),
            ),
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    // One op record over a `[String]` property, with each kind of op at most once. The values come from a small
    // alphabet, so that the removes, the seeds and the appends collide. It is empty when no op is drawn.
    val listOps: Arb<String> = arbitrary {
        val kinds = Arb.subsequence(listOf("prepend", "append", "remove", "reset")).bind()
        val ops = ArrayList<String>(kinds.size)
        for (kind in kinds) {
            val values = Arb.list(Arb.element("a", "b", "c"), 1..2).bind()
            ops += "$kind [${values.joinToString(", ") { "\"$it\"" }}]"
        }
        ops.joinToString(", ")
    }

    class Case(val presetOps: String, val scalar: Int?, val put: Boolean, val ambientOps: String, val bundleOps: String)

    val cases: Arb<Case> = arbitrary {
        Case(
            presetOps = listOps.bind(),
            scalar = if (Arb.boolean().bind()) Arb.int(0..9).bind() else null,
            put = Arb.boolean().bind(),
            ambientOps = listOps.bind(),
            bundleOps = listOps.bind(),
        )
    }

    fun opsOn(property: String, ops: String): String = if (ops.isEmpty()) "" else "$property { $ops }"

    // The dump of the effective definition and every diagnostic. With `dropRespecified`, the warnings of
    // `W-PRESET-RESPECIFIED` are left out.
    fun observe(settings: String, config: String, dropRespecified: Boolean = false): String {
        val parsedSettings = Parser.parse("settings.xdl", settings)
        check(parsedSettings is ParseResult.Valid) { "settings failed to parse: $parsedSettings\n$settings" }
        val contributions = DefaultsComposer.contributionsFor(
            "settings.xdl", parsedSettings.file, registry, LayerId("settings"), ContributorId("settings.xdl"),
        )
        val resolution = DefaultsComposer.resolve(contributions, LADDER, AuthorityOrder.NONE, registry)
        val parsedConfig = Parser.parse("config", config)
        check(parsedConfig is ParseResult.Valid) { "config failed to parse: $parsedConfig\n$config" }
        val result = Evaluator.evaluate(
            registry, parsedConfig.file, parsedConfig.sourceMap, resolution.environment,
            resolution.ruleResolver, resolution.presetResolver("project"),
        )
        val errors = EvalErrorFormatter.format(result.errors, parsedConfig.sourceMap)
        val warnings = (resolution.environment.warnings.map { "${it.documentName}:${it.loc}: ${it.message}" } +
            result.warnings.filter { !dropRespecified || it.code != DiagnosticCodes.W_PRESET_RESPECIFIED }
                .map { "${it.documentName}:${it.loc}: ${it.message}" }).joinToString("\n")
        return (result.definition?.let(EffectiveDefinitionDumper::dump) ?: "<no definition>") +
            "\n--- errors\n" + errors + "\n--- warnings\n" + warnings
    }

    fun extensionSettings(c: Case, viaPreset: Boolean): String {
        val presetBody = listOfNotNull(
            c.scalar?.let { "interval $it" },
            opsOn("names", c.presetOps).ifEmpty { null },
            if (c.put) "env { put [k: \"v\"] }" else null,
        ).joinToString("\n")
        val bundleHead = if (viaPreset) "pre" else "hot"
        return """
            |host {
            |  defaults [
            |    ${if (c.ambientOps.isEmpty()) "" else "Hot { ${opsOn("names", c.ambientOps)} }"}
            |  ]
            |  presets [
            |    pre: hot {
            |      $presetBody
            |    }
            |    b: app { $bundleHead { ${opsOn("names", c.bundleOps)} } }
            |  ]
            |}
            |""".trimMargin()
    }

    fun recordSettings(c: Case, viaPreset: Boolean): String {
        val bundleValue = if (viaPreset) "t" else ""
        return """
            |host {
            |  defaults [
            |    ${if (c.ambientOps.isEmpty()) "" else "Dep { ${opsOn("tags", c.ambientOps)} }"}
            |  ]
            |  presets [
            |    t: Dep { ${opsOn("tags", c.presetOps)} }
            |    lb: lib { dep $bundleValue { ${opsOn("tags", c.bundleOps)} } }
            |  ]
            |}
            |""".trimMargin()
    }

    test("re-invoking an extension preset its bundle applies equals writing its body by the extension name") {
        checkAll(300, cases) { c ->
            val settings = extensionSettings(c, viaPreset = true)
            withClue("settings:\n$settings") {
                val reinvoked = observe(settings, "b {\n  pre {}\n}\n")
                reinvoked shouldNotContain "is still applied here"
                observe(settings, "b {\n  hot {}\n}\n") shouldContain "is still applied here"
                reinvoked shouldBe observe(settings, "b {\n  hot {}\n}\n", dropRespecified = true)
            }
        }
    }

    test("re-invoking a record preset its bundle places equals writing its body as a plain block") {
        checkAll(300, cases) { c ->
            val settings = recordSettings(c, viaPreset = true)
            withClue("settings:\n$settings") {
                observe(settings, "lb {\n  dep t {}\n}\n") shouldBe observe(settings, "lb {\n  dep {}\n}\n")
            }
        }
    }
})
