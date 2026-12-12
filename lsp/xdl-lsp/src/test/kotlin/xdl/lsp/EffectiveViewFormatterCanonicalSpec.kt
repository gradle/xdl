package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.ContainerOrigin
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveViewRenderer
import xdl.eval.Evaluator
import xdl.eval.ListComposedCell
import xdl.eval.ListDescriptor
import xdl.eval.MapComposedCell
import xdl.eval.MapDescriptor
import xdl.eval.MapValueContribution
import xdl.eval.NamedSchema
import xdl.eval.PrimitiveKind
import xdl.eval.PrimitiveValue
import xdl.eval.RecordLeafContribution
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedPrimitive
import xdl.eval.ResolvedRecord
import xdl.eval.SchemaRegistry
import xdl.eval.ScopeKey
import xdl.eval.foldList
import xdl.eval.foldMap
import xdl.format.Formatter

/**
 * The formatter-canonical gate of the effective view (`docs/specs/effective-view.md` §3.7), by which the rendered
 * text is its own canonical form. The fixtures are those of the round-trip gate of §3.7, built again here, since this
 * module does not reach the test sources of `:xdl-eval`.
 *
 * Deliberate: the gate is in this module, which depends on `:xdl-eval` and `:xdl-format`, and not in `:xdl-eval`, which
 * takes no dependency on `:xdl-format` in production.
 */
class EffectiveViewFormatterCanonicalSpec : FunSpec({

    fun canonical(text: String) = Formatter.format(text, Formatter.Language.Xdl)

    test("a rich composed fixture (scalar + composed list w/ remove + composed map of union/nested-list records + extension) renders formatter-canonical") {
        val schema = """
            root Host with Buildable {
              host {
                scalar: Int = 1
                items: [String]
                deps: [String: Dep]
              }
            }

            trait Buildable

            extension Toolchain for Buildable {
              toolchain {
                vendor: String = "adoptium"
              }
            }

            record Dep {
              jdk: JdkVendor
              tags: [String]
            }

            type JdkVendor = Corretto | Zulu

            record Corretto {
              version: String
            }

            record Zulu {
              edition: String
            }
        """.trimIndent()

        val build = SchemaRegistry.build(listOf(NamedSchema("schema.xdls", schema)))
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        val registry = build.registry
        val host = registry.resolveRoot("host")!!
        val depType = (host.rootProperties.first { it.name == "deps" }.type as ResolvedMap).value as ResolvedRecord

        fun strLit(s: String) = EffectivePrimitive(PrimitiveValue.Str(s), ResolvedPrimitive(PrimitiveKind.String), -1, -1)
        fun pluginOrigin(doc: String) = ContainerOrigin(
            documentName = doc, loc = 0, endLoc = 0, layer = "plugin", label = doc,
            scope = ScopeKey.Root("host"), contributor = "plugin",
        )

        val itemsDescriptors = listOf(ListDescriptor(append = listOf(strLit("alpha"))))
        val itemsCell = ListComposedCell(
            origins = listOf(pluginOrigin("plugin.xdl")),
            descriptors = itemsDescriptors,
            fold = foldList(itemsDescriptors),
            cellPoison = null,
        )
        val depsDescriptors = listOf(
            MapDescriptor(
                put = listOf(
                    strLit("core") to MapValueContribution.NestedRecord(
                        depType,
                        listOf(RecordLeafContribution("tags", MapValueContribution.NestedList(ListDescriptor(append = listOf(strLit("base")))))),
                    ),
                ),
            ),
        )
        val depsCell = MapComposedCell(
            origins = listOf(pluginOrigin("plugin.xdl")),
            descriptors = depsDescriptors,
            fold = foldMap(depsDescriptors),
            cellPoison = null,
        )
        val defaults = DefaultsEnvironment.of(mapOf(host to mapOf("items" to itemsCell, "deps" to depsCell)), errors = emptyList())

        val configText = """
            host {
              scalar 2
              items { append ["beta"] remove ["alpha"] }
              deps [
                "core": { jdk Corretto { version "17" } tags { append ["extra"] } },
                "other": { jdk Zulu { edition "8" } tags ["only"] },
              ]
              toolchain {
              }
            }
        """.trimIndent()

        val parsed = Parser.parse("config", configText)
        check(parsed is ParseResult.Valid) { "config parse failed: $parsed" }
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, defaults)
        result.errors shouldBe emptyList()

        val rendered = EffectiveViewRenderer.render(result.definition!!)
        canonical(rendered.text) shouldBe rendered.text
    }

    test("a long plain list forces the broken multi-line shape, still formatter-canonical") {
        val schema = """
            root Host {
              host {
                tags: [String]
              }
            }
        """.trimIndent()
        val build = SchemaRegistry.build(listOf(NamedSchema("schema.xdls", schema)))
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        val registry = build.registry

        val longTags = (1..20).joinToString(", ") { "\"tag-number-$it-padded-out-long-enough-to-force-a-break\"" }
        val configText = "host {\n  tags [$longTags]\n}\n"
        val parsed = Parser.parse("config", configText)
        check(parsed is ParseResult.Valid) { "config parse failed: $parsed" }
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap)
        result.errors shouldBe emptyList()

        val rendered = EffectiveViewRenderer.render(result.definition!!)
        // The rendered list is broken over several lines. A list on one line would leave that shape unchecked.
        rendered.text.contains("tags [\n") shouldBe true
        canonical(rendered.text) shouldBe rendered.text
    }

    test("an empty record (no live properties) renders '{}' and stays formatter-canonical") {
        val schema = """
            root Host {
              host {
                name: String?
              }
            }
        """.trimIndent()
        val build = SchemaRegistry.build(listOf(NamedSchema("schema.xdls", schema)))
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        val registry = build.registry
        val parsed = Parser.parse("config", "host {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap)
        result.errors shouldBe emptyList()

        val rendered = EffectiveViewRenderer.render(result.definition!!)
        rendered.text shouldBe "host {}\n"
        canonical(rendered.text) shouldBe rendered.text
    }
})
