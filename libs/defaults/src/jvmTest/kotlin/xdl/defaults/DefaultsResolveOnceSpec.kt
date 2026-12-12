package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveList
import xdl.eval.EffectiveRecord
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The rule resolver of [DefaultsComposer.resolve], which returns by reference the tree of a rule that the build of the
 * environment resolved. When the evaluator evaluates the document of such a rule with this resolver, it embeds that
 * tree ([EffectiveDefaultsEntry]), and the rule resolves once. The tests compare trees by identity, against
 * [DefaultsComposer.ruleResolver], which resolves again at each call, and by equality.
 */
class DefaultsResolveOnceSpec : FunSpec({

    val schema = NamedSchema(
        documentName = "schema.xdls",
        source = """
            root Host {
              host {
                defaults: [default]?
                presets: [String: default]?
              }
            }
            root Widget {
              widget {
                size: Int = 1
              }
            }
            record Inner { p: String }
            root Gadget {
              gadget {
                inner: Inner
              }
            }
        """.trimIndent(),
    )

    val configSource = """
        host {
          defaults [
            widget { size 5 }
          ]
        }
    """.trimIndent()

    fun registry(): SchemaRegistry {
        val build = SchemaRegistry.build(listOf(schema))
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        return build.registry
    }

    fun parseConfig(): ParseResult.Valid {
        val parsed = Parser.parse("settings.gradle.xdl", configSource)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        return parsed
    }

    test("the resolution's rule resolver resolves an input rule once and shares it") {
        val registry = registry()
        val parsed = parseConfig()
        val inputs = DefaultsComposer.extract("settings.gradle.xdl", parsed.file, registry)
        inputs.size shouldBe 1
        val rule = inputs[0].rules.single()

        val resolution = DefaultsComposer.resolve(registry, inputs, "settings")

        val a = resolution.ruleResolver.resolve(registry, rule)
        val b = resolution.ruleResolver.resolve(registry, rule)
        (a === b) shouldBe true
        val live1 = DefaultsComposer.ruleResolver.resolve(registry, rule)
        val live2 = DefaultsComposer.ruleResolver.resolve(registry, rule)
        (live1 === live2) shouldBe false

        (a == live1) shouldBe true
    }

    test("evaluating the same parsed file embeds the build's resolution by reference") {
        val registry = registry()
        val parsed = parseConfig()
        val inputs = DefaultsComposer.extract("settings.gradle.xdl", parsed.file, registry)
        val resolution = DefaultsComposer.resolve(registry, inputs, "settings")

        val result = Evaluator.evaluate(
            registry, parsed.file, parsed.sourceMap, resolution.environment,
            defaultsRuleResolver = resolution.ruleResolver,
        )
        result.errors shouldBe emptyList()
        val definition = result.definition
        definition shouldNotBe null

        val embeddedList = definition!!.record.properties
            .single { it.name == "defaults" }.value as EffectiveList
        val embedded = embeddedList.elements.single() as EffectiveDefaultsEntry

        val cached = resolution.ruleResolver.resolve(registry, inputs[0].rules.single())
        (embedded === cached) shouldBe true
    }

    test("the resolve-once fold embeds a NESTED-RECORD rule body by reference (B5 decomposition)") {
        val registry = registry()
        val src = """
            host {
              defaults [
                gadget { inner { p "x" } }
              ]
            }
        """.trimIndent()
        val parsed = Parser.parse("settings.gradle.xdl", src)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        val inputs = DefaultsComposer.extract("settings.gradle.xdl", parsed.file, registry)
        val rule = inputs[0].rules.single()
        val resolution = DefaultsComposer.resolve(registry, inputs, "settings")

        val a = resolution.ruleResolver.resolve(registry, rule)
        val b = resolution.ruleResolver.resolve(registry, rule)
        (a === b) shouldBe true
        (a == DefaultsComposer.ruleResolver.resolve(registry, rule)) shouldBe true

        val innerProp = a!!.properties.single { it.name == "inner" }
        val innerRecord = innerProp.value as EffectiveRecord
        innerRecord.properties.single().name shouldBe "p"
    }

    test("the resolution's rule resolver resolves a NAMED preset rule once and shares it (P2 follow-up)") {
        // The rule of a preset, whose tree the composition of the preset table resolves
        // (`DefaultsComposer.buildEnvironment`).
        val registry = registry()
        val namedConfigSource = """
            host {
              presets [
                myWidget: widget { size 5 }
              ]
            }
        """.trimIndent()
        val parsed = Parser.parse("settings.gradle.xdl", namedConfigSource)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        val presetInputs = DefaultsComposer.extractPresets("settings.gradle.xdl", parsed.file, registry)
        presetInputs.size shouldBe 1
        val rule = presetInputs[0].entries.single().rule

        val resolution = DefaultsComposer.resolve(registry, emptyList(), "settings", presetInputs)

        val a = resolution.ruleResolver.resolve(registry, rule)
        val b = resolution.ruleResolver.resolve(registry, rule)
        (a === b) shouldBe true
        val live1 = DefaultsComposer.ruleResolver.resolve(registry, rule)
        val live2 = DefaultsComposer.ruleResolver.resolve(registry, rule)
        (live1 === live2) shouldBe false
        (a == live1) shouldBe true

        // The evaluator embeds the tree as it resolved, since the entry of the preset has no `///` doc
        // (`attachEntryDoc` in `EvaluatorImpl`).
        val result = Evaluator.evaluate(
            registry, parsed.file, parsed.sourceMap, resolution.environment,
            defaultsRuleResolver = resolution.ruleResolver,
        )
        result.errors shouldBe emptyList()
        val definition = result.definition
        definition shouldNotBe null
        val presetsMap = definition!!.record.properties.single { it.name == "presets" }.value as xdl.eval.EffectiveMap
        val embedded = presetsMap.entries.single().value as EffectiveDefaultsEntry
        (embedded === a) shouldBe true
    }

    test("a rule that was not a build input falls back to a fresh live resolution (identity-scoped cache)") {
        val registry = registry()
        val inputs = DefaultsComposer.extract("settings.gradle.xdl", parseConfig().file, registry)
        val resolution = DefaultsComposer.resolve(registry, inputs, "settings")
        val cached = resolution.ruleResolver.resolve(registry, inputs[0].rules.single())

        // A second parse, whose rule equals the rule of the input and is another object.
        val reparsedRule = DefaultsComposer.extract("other.gradle.xdl", parseConfig().file, registry)[0].rules.single()
        val x = resolution.ruleResolver.resolve(registry, reparsedRule)
        val y = resolution.ruleResolver.resolve(registry, reparsedRule)
        (x === y) shouldBe false
        (x == cached) shouldBe true
    }
})
