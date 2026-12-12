package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedDefault
import xdl.eval.SchemaRegistry

/**
 * The facts of head refinement (`docs/specs/presets-spec.md` §17.3) that the dumps of the golden scenarios of
 * `presets-refinement.yaml` do not show, read in the composed [PresetTable].
 */
class PresetHeadRefinementSpec : FunSpec({

    val schema = NamedSchema(
        documentName = "schema.xdls",
        source = """
            root Host {
              host {
                presets: [String: default]?
              }
            }
            root JavaLibrary {
              javaLib {
                javaVersion: Int = 11
                debug: Bool = true
              }
            }
        """.trimIndent(),
    )

    fun registry(): SchemaRegistry {
        val build = SchemaRegistry.build(listOf(schema))
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        return build.registry
    }

    fun parse(documentName: String, source: String): ParseResult.Valid {
        val parsed = Parser.parse(documentName, source)
        check(parsed is ParseResult.Valid) { "$documentName failed to parse: $parsed" }
        return parsed
    }

    fun table(source: String): PresetTable {
        val registry = registry()
        val parsed = parse("settings.gradle.xdl", source)
        val layer = LayerId("settings")
        val contributions =
            DefaultsComposer.contributionsFor("settings.gradle.xdl", parsed.file, registry, layer, ContributorId("settings"))
        return DefaultsComposer.resolve(contributions, Layers.single(layer), AuthorityOrder.NONE, registry).presets
    }

    test("a refined name's resolved scope IS the base's — the identity §5.1's head agreement compares") {
        // No dump writes the identity of a scope.
        val table = table(
            """
            host {
              presets [
                base: javaLib { javaVersion 17 }
                refined: base { debug false }
              ]
            }
            """.trimIndent(),
        )

        val base = table["base"].shouldBeInstanceOf<PresetLayer>()
        val refined = table["refined"].shouldBeInstanceOf<PresetLayer>()
        refined.scope shouldBeSameInstanceAs base.scope
    }

    test("refining a poisoned name whole-poisons the refiner, chain-named (§14 propagation via a head)") {
        val table = table(
            """
            host {
              presets [
                cyc: cyc { }
                refiner: cyc { }
              ]
            }
            """.trimIndent(),
        )

        // The golden scenario of this input stops at its `defaultsErrors:` (`EvalScenario.DefaultsErrors`). The head of
        // `refiner` resolves to no scope; see `propagatePoison` in `PresetComposer.kt`.
        table["cyc"].shouldBeInstanceOf<PoisonedPreset>().detail shouldBe "preset reference cycle: cyc → cyc"
        val refiner = table["refiner"].shouldBeInstanceOf<PoisonedPreset>()
        refiner.detail shouldBe "references poisoned preset 'cyc' (via preset reference cycle: cyc → cyc)"
        refiner.contributors.map { it.label } shouldBe listOf("refiner")
    }

    test("a cross-plugin refinement's inherited leaf keeps the BASE plugin's definition site") {
        // The dumps write the layer of a scalar cell and not its document, and both plugins are at one layer. The
        // base's cells enter the fold of `plugin-b.xdl` as inherited points (`docs/specs/presets-spec.md` §17.2).
        val registry = registry()
        val pluginA = parse(
            "plugin-a.xdl",
            """
            host {
              presets [
                aBase: javaLib { javaVersion 17 }
              ]
            }
            """.trimIndent(),
        )
        val pluginB = parse(
            "plugin-b.xdl",
            """
            host {
              presets [
                refined: aBase { debug false }
              ]
            }
            """.trimIndent(),
        )
        val layer = LayerId("plugin")
        val contributions =
            DefaultsComposer.contributionsFor("plugin-a.xdl", pluginA.file, registry, layer, ContributorId("plugin-a.xdl")) +
                DefaultsComposer.contributionsFor("plugin-b.xdl", pluginB.file, registry, layer, ContributorId("plugin-b.xdl"))
        // `plugin-b.xdl` depends on `plugin-a.xdl`.
        val authority = AuthorityOrder.reachability(
            mapOf(ContributorId("plugin-b.xdl") to setOf(ContributorId("plugin-a.xdl"))),
        )
        val resolution = DefaultsComposer.resolve(contributions, Layers.single(layer), authority, registry)

        resolution.environment.warnings shouldBe emptyList()
        resolution.environment.errors shouldBe emptyList()

        val refined = resolution.presets["refined"].shouldBeInstanceOf<PresetLayer>()
        val cells = refined.environment.forScope(refined.scope)
        // The inherited cell keeps its definition site and its innermost preset; see `stampPreset` in
        // `PresetActivation.kt`.
        val inherited = cells.getValue("javaVersion").shouldBeInstanceOf<ResolvedDefault>()
        inherited.documentName shouldBe "plugin-a.xdl"
        inherited.preset shouldBe "aBase"
        // The activation of `refined` stamps its written cell, which in the table has no preset yet.
        val written = cells.getValue("debug").shouldBeInstanceOf<ResolvedDefault>()
        written.documentName shouldBe "plugin-b.xdl"
        written.preset shouldBe null
    }
})
