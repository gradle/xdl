package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.data.ast.ConfigFile
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The reading of a document against a host that its caller gives, by [DefaultsComposer.extract],
 * [DefaultsComposer.extractPresets] and [DefaultsComposer.contributionsFor]. The host of the schema,
 * `boot.PluginDescriptor`, shares its block name `plugin` with the root `dep.X`.
 */
class HostExplicitExtractionSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "boot.xdls",
                    """
                    package boot
                    root PluginDescriptor {
                      plugin {
                        defaults: [default]?
                        presets: [String: default]?
                      }
                    }
                    """.trimIndent(),
                ),
                NamedSchema(
                    "dep.xdls",
                    """
                    package dep
                    root X {
                      plugin {
                        x: Int?
                      }
                    }
                    """.trimIndent(),
                ),
                NamedSchema(
                    "a.xdls",
                    """
                    package a
                    root JavaLibrary {
                      javaLib {
                        version: String?
                      }
                    }
                    """.trimIndent(),
                ),
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    fun parse(text: String): ConfigFile =
        (Parser.parse("p.xdl", text) as ParseResult.Valid).file

    val descriptor = parse(
        """
        plugin {
          defaults [
            javaLib { version "1" }
          ]
          presets [
            fast: javaLib { version "2" }
          ]
        }
        """.trimIndent() + "\n",
    )

    val host = registry.rootAtTopLevel("boot.plugin")

    test("a bare head under a shared block name hosts nothing when read as the top level reads it") {
        registry.resolveRoot("plugin") shouldBe null
        DefaultsComposer.extract("p.xdl", descriptor, registry).shouldBeEmpty()
        DefaultsComposer.extractPresets("p.xdl", descriptor, registry).shouldBeEmpty()
    }

    test("the same body read against an explicit host yields its rules and presets") {
        host shouldNotBe null
        DefaultsComposer.extract("p.xdl", descriptor, registry, host)
            .flatMap { it.rules }.map { it.head.single().text } shouldBe listOf("javaLib")
        DefaultsComposer.extractPresets("p.xdl", descriptor, registry, host)
            .flatMap { it.entries }.map { it.name } shouldBe listOf("fast")
    }

    test("contributionsFor threads the host to both slots") {
        val contributions = DefaultsComposer.contributionsFor(
            "p.xdl", descriptor, registry, LayerId("plugin"), ContributorId("p"), host,
        )
        contributions.flatMap { it.rules }.size shouldBe 1
        contributions.flatMap { it.presetRules }.map { it.name } shouldBe listOf("fast")
    }

    test("a slot the host does not declare is not extracted, whatever the body writes") {
        // TODO: Write a rule into a new `[default]`-typed slot of `dep.X`, so that the test fails for an extraction
        // that reads every root of the head. Today the body assigns no slot, and the test tries no other body, so such
        // an extraction passes it.
        val other = parse("plugin {\n  x 1\n}\n")
        DefaultsComposer.contributionsFor(
            "p.xdl", other, registry, LayerId("plugin"), ContributorId("p"), host,
        ).shouldBeEmpty()
    }
})
