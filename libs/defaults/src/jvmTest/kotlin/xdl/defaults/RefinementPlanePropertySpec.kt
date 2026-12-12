package xdl.defaults

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.subsequence
import io.kotest.property.checkAll
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.EffectiveDefinitionDumper
import xdl.eval.EvalErrorFormatter
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

private val LADDER = Layers.of(listOf("plugin", "settings", "project", "init").map { LayerId(it) })

/**
 * The law of a refinement (`docs/specs/presets-spec.md` §17.2 and §17.3). Inside one preset, a preset that the body of
 * a refinement references ranks above the base that the refinement inherits, as a literal of that body does. For
 * example, `refined: bundle { thermals r {} }` gives the values of `refined: bundle { thermals { … } }` with the
 * content of `r` written there. This holds whatever the base and `r` set, such as a scalar that both set, list ops on
 * one list, or nothing. The provenance of each value names its source, which differs, so the test compares the values
 * and the errors only.
 *
 * The base bundle is in the plugin layer and the refinement in the settings layer. The base preset can refine another
 * preset, and a settings rule can write ops on the same list. The law then also holds where the activation folds the
 * points of the preset over an ambient cell (§6.3).
 */
class RefinementPlanePropertySpec : FunSpec({
    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "climate.xdls",
                    """
                    root ClimateControl { climateControl { thermals: Heating? } }
                    record Heating { upTo: Int, fanSpeed: Int?, rooms: [String]? }
                    root Host { host { defaults: [default]?, presets: [String: default]? } }
                    """.trimIndent(),
                ),
            ),
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    // One op record over `rooms`, with each kind of op at most once. The values come from a small alphabet, so that the
    // removes and the appends collide. It is empty when no op is drawn.
    val listOps: Arb<String> = arbitrary {
        val kinds = Arb.subsequence(listOf("prepend", "append", "remove", "reset")).bind()
        val ops = ArrayList<String>(kinds.size)
        for (kind in kinds) {
            val values = Arb.list(Arb.element("a", "b", "c"), 1..2).bind()
            ops += "$kind [${values.joinToString(", ") { "\"$it\"" }}]"
        }
        ops.joinToString(", ")
    }

    class Case(
        val baseUpTo: Int,
        val baseFan: Int?,
        val baseOps: String,
        val refUpTo: Int,
        val refOps: String,
        val chainOps: String?,
        val ambientOps: String,
    )

    val cases: Arb<Case> = arbitrary {
        Case(
            baseUpTo = Arb.int(20..40).bind(),
            baseFan = if (Arb.int(0..1).bind() == 0) null else Arb.int(1..5).bind(),
            baseOps = listOps.bind(),
            refUpTo = Arb.int(20..40).bind(),
            refOps = listOps.bind(),
            chainOps = if (Arb.int(0..1).bind() == 0) null else listOps.bind(),
            ambientOps = listOps.bind(),
        )
    }

    fun body(upTo: Int, fan: Int?, ops: String): String =
        listOfNotNull("upTo $upTo", fan?.let { "fanSpeed $it" }, if (ops.isEmpty()) null else "rooms { $ops }").joinToString(", ")

    // The values and the errors, with the provenance of each value left out. The layer of each document is its name
    // before the `.`.
    fun observe(docs: List<Pair<String, String>>, configText: String): String {
        val contributions = docs.flatMap { (doc, src) ->
            val parsed = Parser.parse(doc, src)
            check(parsed is ParseResult.Valid) { "$doc failed to parse: $parsed\n$src" }
            val layer = doc.substringBefore('.')
            DefaultsComposer.contributionsFor(doc, parsed.file, registry, LayerId(layer), ContributorId(doc))
        }
        val resolution = DefaultsComposer.resolve(contributions, LADDER, AuthorityOrder.NONE, registry)
        val config = Parser.parse("config", configText)
        check(config is ParseResult.Valid)
        val result = Evaluator.evaluate(
            registry, config.file, config.sourceMap, resolution.environment,
            resolution.ruleResolver, resolution.presetResolver("project"),
        )
        val dump = result.definition?.let(EffectiveDefinitionDumper::dump) ?: "<no definition>"
        val values = dump.lines().joinToString("\n") { it.replace(Regex(""" \([^()]*\)$"""), "") }
        val composeErrors = resolution.environment.warnings.filter { "conflicting" in it.message }.map { it.message.substringBefore(':') }
        return values + "\n--- errors\n" + EvalErrorFormatter.format(result.errors, config.sourceMap).lines()
            .joinToString("\n") { it.substringBefore(" on '") } + "\n--- compose conflicts\n" + composeErrors.joinToString("\n")
    }

    fun observe(plugin: String, settings: String): String =
        observe(listOf("plugin.xdl" to plugin, "settings.xdl" to settings), "refined {}\n")

    test("a reference in a refinement's body gives the values its contents written there would") {
        checkAll(300, cases) { c ->
            val base = when (c.chainOps) {
                null -> "b: Heating { ${body(c.baseUpTo, c.baseFan, c.baseOps)} }"
                else -> "b0: Heating { ${body(c.baseUpTo, null, c.chainOps)} }\n    b: b0 { ${body(c.baseUpTo, c.baseFan, c.baseOps)} }"
            }
            val ambient = if (c.ambientOps.isEmpty()) "" else "  defaults [ climateControl { thermals { rooms { ${c.ambientOps} } } } ]\n"
            val plugin = """
                |host {
                |  presets [
                |    $base
                |    bundle: climateControl { thermals b {} }
                |  ]
                |}
                |""".trimMargin()
            val viaReference = """
                |host {
                |$ambient  presets [
                |    r: Heating { ${body(c.refUpTo, null, c.refOps)} }
                |    refined: bundle { thermals r {} }
                |  ]
                |}
                |""".trimMargin()
            val written = """
                |host {
                |$ambient  presets [
                |    refined: bundle { thermals { ${body(c.refUpTo, null, c.refOps)} } }
                |  ]
                |}
                |""".trimMargin()
            withClue("plugin:\n$plugin\nsettings:\n$viaReference") {
                observe(plugin, viaReference) shouldBe observe(plugin, written)
            }
        }
    }
    test("a refinement chain invoked over an ambient list folds as its op records written at successive layers") {
        // A chain of three presets, each of which refines the one before with an op record on `rooms`, is invoked over
        // an ambient rule on `rooms`. It folds as the three op records written as rules at three layers above that rule
        // (`docs/specs/presets-spec.md` §6.3 and §17.3). The layers order the rules with no tie, so a tie among the
        // points of the preset shows as a conflict, or as a `remove` that strikes another set. The sites of the errors
        // differ, so the test compares the values and whether there is an error.
        checkAll(300, listOps, listOps, listOps, listOps, Arb.int(0..1)) { ambient, ops0, ops1, ops2, split ->
            fun rule(ops: String) = "host { defaults [ climateControl { thermals { rooms { $ops } } } ] }\n"
            fun preset(name: String, head: String, ops: String) = "$name: $head { ${if (ops.isEmpty()) "" else "rooms { $ops }"} }"
            val chain = listOf(preset("c0", "Heating", ops0), preset("c1", "c0", ops1), preset("c2", "c1", ops2))
            // The chain's first link is in the plugin layer or with the rest, so a chain of one contributor and one of
            // two are both drawn.
            val pluginPresets = if (split == 1) chain.take(1) else emptyList()
            val settingsPresets = chain.drop(pluginPresets.size)
            val viaPresets = listOfNotNull(
                ("plugin.xdl" to "host {\n${if (ambient.isEmpty()) "" else "  defaults [ climateControl { thermals { rooms { $ambient } } } ]\n"}" +
                    "  presets [\n${pluginPresets.joinToString("") { "    $it\n" }}  ]\n}\n"),
                "settings.xdl" to "host {\n  presets [\n${settingsPresets.joinToString("") { "    $it\n" }}  ]\n}\n",
            )
            val asRules = listOf("plugin.xdl" to ambient, "settings.xdl" to ops0, "project.xdl" to ops1, "init.xdl" to ops2)
                .filter { it.second.isNotEmpty() }.map { (doc, ops) -> doc to rule(ops) }
            fun valuesAndErrorCount(observed: String): String {
                val values = observed.substringBefore("\n--- errors\n")
                val errors = observed.substringAfter("\n--- errors\n").lines().count { it.isNotBlank() && !it.startsWith("---") }
                return values + "\n--- has errors: " + (errors > 0)
            }
            withClue("presets:\n${viaPresets.joinToString("\n") { it.second }}") {
                valuesAndErrorCount(observe(viaPresets, "climateControl { thermals c2 {} }\n")) shouldBe
                    valuesAndErrorCount(observe(asRules, "climateControl { thermals {} }\n"))
            }
        }
    }
})
