package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain as stringShouldContain
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser

/**
 * The evaluation of the selected properties of a root body, [Evaluator.evaluateSelectingNested], whose contract is in
 * its doc comment.
 */
class EvaluateSelectingNestedSpec : FunSpec({

    val bootstrapSchema = NamedSchema(
        documentName = "settings.xdls",
        source = """
            root Settings {
              settings {
                pluginManagement: PluginManagement?
                plugins: Plugins?
                rootProject: RootProject?
              }
            }

            record PluginManagement {
              repositories: [String]?
            }

            record Plugins {
              ids: [String]?
            }

            record RootProject {
              name: String
            }
        """.trimIndent(),
    )

    fun registry(): SchemaRegistry {
        val build = SchemaRegistry.build(listOf(bootstrapSchema))
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        return build.registry
    }

    fun parse(source: String): DataParseResult.Valid {
        val parsed = DataParser.parse("settings.gradle.xdl", source)
        check(parsed is DataParseResult.Valid) { "config failed to parse: $parsed" }
        return parsed
    }

    val selected = setOf("pluginManagement", "plugins")

    test("selecting mode tolerates unknown top-level names outside the selected set") {
        // `customExtension` stands for the block of a plugin, which the bootstrap schema does not declare.
        val config = parse(
            """
            settings {
              pluginManagement {
                repositories ["acme"]
              }
              plugins {
                ids ["java"]
              }
              customExtension {
                foo 1
              }
            }
            """.trimIndent()
        )

        val plain = Evaluator.evaluate(registry(), config.file, config.sourceMap)
        plain.errors.map { it.message } shouldContain "unknown property 'customExtension'"

        val selecting = Evaluator.evaluateSelectingNested(
            registry(), config.file, config.sourceMap, only = selected,
        )
        selecting.errors shouldBe emptyList()
        selecting.definition shouldNotBe null

        val dump = EffectiveDefinitionDumper.dump(selecting.definition!!)
        dump stringShouldContain "pluginManagement"
        dump stringShouldContain "plugins"
    }

    test("a typo inside a selected nested block still raises an unknown-property error") {
        val config = parse(
            """
            settings {
              pluginManagement {
                repositoryes ["acme"]
              }
            }
            """.trimIndent()
        )

        val selecting = Evaluator.evaluateSelectingNested(
            registry(), config.file, config.sourceMap, only = selected,
        )
        selecting.errors.any { it.message.startsWith("unknown property 'repositoryes'") } shouldBe true
    }

    test("selected nested blocks are still fully validated — type errors surface") {
        // `ids 42`, an `Int` for a `[String]` property inside the selected `plugins`.
        val config = parse(
            """
            settings {
              plugins {
                ids 42
              }
            }
            """.trimIndent()
        )

        val selecting = Evaluator.evaluateSelectingNested(
            registry(), config.file, config.sourceMap, only = selected,
        )
        selecting.errors.any { it.message.stringContainsTypeMismatch() } shouldBe true
    }

    test("selecting mode skips a PRESENT non-selected block — no spurious missing-required from its nested required props") {
        // `rootProject {}`, a declared block outside the selection, whose record requires `name`.
        val config = parse(
            """
            settings {
              rootProject {}
            }
            """.trimIndent()
        )
        val selecting = Evaluator.evaluateSelectingNested(
            registry(), config.file, config.sourceMap, only = selected,
        )
        selecting.errors shouldBe emptyList()
    }
})

private fun String.stringContainsTypeMismatch(): Boolean = contains("type mismatch")
