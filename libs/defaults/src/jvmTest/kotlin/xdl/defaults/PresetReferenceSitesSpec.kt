package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The reference sites of [presetReferenceSites], with their ranges, and the visibility errors of
 * [presetVisibilityViolations] (`docs/specs/presets-spec.md` §15.1).
 */
class PresetReferenceSitesSpec : FunSpec({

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

    test("an activation-position reference to a table name is a site at the reference's own range") {
        // TODO: Write the reference at a value position, as `dep base {}` at a record-typed property that the schema
        // declares, so that a test covers a value-position site. Today this test and the test
        // "an activation-position bare reference is a site too" both write an activation.
        val registry = registry()
        val src = """
            host {
              presets [
                base: javaLib { javaVersion 11 }
                app: javaLib {
                  base {}
                }
              ]
            }
        """.trimIndent()
        val parsed = parse("own.xdl", src)
        val presetInputs = DefaultsComposer.extractPresets("own.xdl", parsed.file, registry)

        val sites = presetReferenceSites(presetInputs, tableNames = setOf("base", "app"), registry = registry)

        sites.map { it.name } shouldBe listOf("base")
        val site = sites.single()
        src.substring(site.loc, site.endLoc) shouldBe "base"
    }

    test("a schema-shadowed name is NOT a site even when it is also a table name") {
        val registry = registry()
        val src = """
            host {
              presets [
                app: javaLib {
                  javaLib { javaVersion 9 }
                }
              ]
            }
        """.trimIndent()
        val parsed = parse("own.xdl", src)
        val presetInputs = DefaultsComposer.extractPresets("own.xdl", parsed.file, registry)

        // `javaLib` is the block name of a root, and a name of the table too.
        val sites = presetReferenceSites(presetInputs, tableNames = setOf("javaLib", "app"), registry = registry)

        sites shouldBe emptyList()
    }

    test("a name absent from tableNames is NOT a site") {
        val registry = registry()
        val src = """
            host {
              presets [
                app: javaLib {
                  notInTable {}
                }
              ]
            }
        """.trimIndent()
        val parsed = parse("own.xdl", src)
        val presetInputs = DefaultsComposer.extractPresets("own.xdl", parsed.file, registry)

        val sites = presetReferenceSites(presetInputs, tableNames = setOf("app"), registry = registry)

        sites shouldBe emptyList()
    }

    test("an activation-position bare reference is a site too") {
        val registry = registry()
        val src = """
            host {
              presets [
                app: javaLib {
                  base {}
                }
              ]
            }
        """.trimIndent()
        val parsed = parse("own.xdl", src)
        val presetInputs = DefaultsComposer.extractPresets("own.xdl", parsed.file, registry)

        val sites = presetReferenceSites(presetInputs, tableNames = setOf("base", "app"), registry = registry)

        sites.map { it.name } shouldBe listOf("base")
    }

    context("a rule's own head") {
        // See `docs/specs/presets-spec.md` §17.3.

        test("a rule's own HEAD naming a table entry is a site at the head's own range") {
            val registry = registry()
            val src = """
                host {
                  presets [
                    base: javaLib { javaVersion 11 }
                    app: base { javaVersion 17 }
                  ]
                }
            """.trimIndent()
            val parsed = parse("own.xdl", src)
            val presetInputs = DefaultsComposer.extractPresets("own.xdl", parsed.file, registry)

            val sites = presetReferenceSites(presetInputs, tableNames = setOf("base", "app"), registry = registry)

            sites.map { it.name } shouldBe listOf("base")
            sites.single().loc shouldBe src.indexOf("app: base") + "app: ".length
        }

        test("an undeclared cross-plugin HEAD reference is a §15.1 visibility violation") {
            val registry = registry()
            val src = """
                host {
                  presets [
                    app: base { javaVersion 17 }
                  ]
                }
            """.trimIndent()
            val parsed = parse("own.xdl", src)
            val presetInputs = DefaultsComposer.extractPresets("own.xdl", parsed.file, registry)

            val violations = presetVisibilityViolations(
                ownDocumentName = "own.xdl",
                ownPresetInputs = presetInputs,
                allowed = setOf("app"),
                ownerByName = mapOf("base" to "com.example.other"),
                registry = registry,
            )

            violations.map { it.message } shouldBe listOf(
                "preset 'base' is defined by plugin 'com.example.other', which this plugin does not " +
                    "declare; add it to plugins [ … ] to reference it"
            )
        }
    }
})
