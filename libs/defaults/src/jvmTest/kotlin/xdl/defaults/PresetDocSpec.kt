package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The doc comment of a preset, which extraction reads into [NamedRule.doc], and which [PresetLayer.doc] takes from the
 * definition site (`docs/specs/presets-spec.md` §13). No dump of the golden scenarios writes [PresetLayer.doc], so
 * the test reads the composed [PresetTable].
 */
class PresetDocSpec : FunSpec({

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

    context("extraction") {
        test("extractPresets reads a documented map entry's doc into NamedRule.doc; a doc-less entry gets null") {
            val registry = registry()
            val src = """
                host {
                  presets [
                    /// A tuned Java library.
                    javaTool: javaLib { javaVersion 17 }
                    javaOther: javaLib { javaVersion 11 }
                  ]
                }
            """.trimIndent()
            val parsed = parse("settings.gradle.xdl", src)
            val inputs = DefaultsComposer.extractPresets("settings.gradle.xdl", parsed.file, registry)
            val entries = inputs.single().entries

            entries.single { it.name == "javaTool" }.doc shouldBe "A tuned Java library."
            entries.single { it.name == "javaOther" }.doc shouldBe null
        }

        test("extractPresets coalesces a multi-line doc into one '\\n'-joined NamedRule.doc, mirroring the schema side") {
            val registry = registry()
            val src = """
                host {
                  presets [
                    /// Line one.
                    /// Line two.
                    javaTool: javaLib { javaVersion 17 }
                  ]
                }
            """.trimIndent()
            val parsed = parse("settings.gradle.xdl", src)
            val inputs = DefaultsComposer.extractPresets("settings.gradle.xdl", parsed.file, registry)

            inputs.single().entries.single().doc shouldBe "Line one.\nLine two."
        }

        test("extraction never consults the registry beyond the property/head shape it already reads (no evaluation dependency)") {
            // The head `notAType` names nothing in the schema; see `docs/specs/defaults-as-typed-data.md` §4.2.
            val registry = registry()
            val src = """
                host {
                  presets [
                    /// Doc survives even though the head is unresolvable.
                    javaMissing: notAType { }
                  ]
                }
            """.trimIndent()
            val parsed = parse("settings.gradle.xdl", src)
            val inputs = DefaultsComposer.extractPresets("settings.gradle.xdl", parsed.file, registry)

            inputs.single().entries.single().doc shouldBe "Doc survives even though the head is unresolvable."
        }
    }

    context("composition: the winner rule") {
        test(
            "PresetLayer.doc is the definition-site anchor's doc; two incomparable same-head contributors " +
                "whose entries differ ONLY in doc still MERGE cleanly (no poison, no warning)",
        ) {
            val registry = registry()
            val pluginA = parse(
                "plugin-a",
                """
                host {
                  presets [
                    /// From plugin A.
                    javaTool: javaLib { javaVersion 17 }
                  ]
                }
                """.trimIndent(),
            )
            val pluginB = parse(
                "plugin-b",
                """
                host {
                  presets [
                    /// From plugin B.
                    javaTool: javaLib { javaVersion 17 }
                  ]
                }
                """.trimIndent(),
            )

            val contributions = listOf(
                Contribution(
                    LayerId("plugin"), ContributorId("plugin-a"), "plugin-a",
                    rules = emptyList(),
                    presetRules = DefaultsComposer.extractPresets("plugin-a", pluginA.file, registry).single().entries,
                ),
                Contribution(
                    LayerId("plugin"), ContributorId("plugin-b"), "plugin-b",
                    rules = emptyList(),
                    presetRules = DefaultsComposer.extractPresets("plugin-b", pluginB.file, registry).single().entries,
                ),
            )
            val resolution = DefaultsComposer.resolve(contributions, Layers.single(LayerId("plugin")), AuthorityOrder.NONE, registry)

            // See `docs/specs/presets-spec.md` §13.
            resolution.environment.warnings shouldBe emptyList()
            resolution.environment.errors shouldBe emptyList()

            val entry = resolution.presets["javaTool"]
            entry.shouldBeInstanceOf<PresetLayer>()
            val layer = entry
            // `plugin-a` is the first of two incomparable contributors, the definition site; see
            // `PresetLayer.documentName`.
            layer.documentName shouldBe "plugin-a"
            layer.doc shouldBe "From plugin A."
        }

        test("PresetLayer.doc is null when the definition-site anchor's own entry has no doc, even if another contributor's does") {
            val registry = registry()
            val pluginA = parse(
                "plugin-a",
                """
                host {
                  presets [
                    javaTool: javaLib { javaVersion 17 }
                  ]
                }
                """.trimIndent(),
            )
            val pluginB = parse(
                "plugin-b",
                """
                host {
                  presets [
                    /// From plugin B — must NOT win; plugin-a anchors this name.
                    javaTool: javaLib { javaVersion 17 }
                  ]
                }
                """.trimIndent(),
            )

            val contributions = listOf(
                Contribution(
                    LayerId("plugin"), ContributorId("plugin-a"), "plugin-a",
                    rules = emptyList(),
                    presetRules = DefaultsComposer.extractPresets("plugin-a", pluginA.file, registry).single().entries,
                ),
                Contribution(
                    LayerId("plugin"), ContributorId("plugin-b"), "plugin-b",
                    rules = emptyList(),
                    presetRules = DefaultsComposer.extractPresets("plugin-b", pluginB.file, registry).single().entries,
                ),
            )
            val resolution = DefaultsComposer.resolve(contributions, Layers.single(LayerId("plugin")), AuthorityOrder.NONE, registry)

            resolution.environment.warnings shouldBe emptyList()
            val layer = resolution.presets["javaTool"] as PresetLayer
            layer.documentName shouldBe "plugin-a"
            layer.doc shouldBe null
        }
    }
})
