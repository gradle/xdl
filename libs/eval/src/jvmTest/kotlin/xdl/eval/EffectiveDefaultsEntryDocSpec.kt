package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ast.Identifier
import xdl.data.ast.QualifiedName as ConfigQualifiedName

/**
 * The `///` doc of a rule, which [EffectiveDefinitionDumper] and [EffectiveViewRenderer] write above the rule, in a
 * `[default]` list and in a `[String: default]` map (`docs/specs/presets-spec.md` §13). This spec builds each tree by
 * hand, since both read only the tree.
 */
class EffectiveDefaultsEntryDocSpec : FunSpec({

    fun head(name: String) = listOf(ConfigQualifiedName(listOf(Identifier(name, 0, 0)), 0, 0))
    fun intProp(name: String, value: Long) = EffectiveProperty(
        name, ResolvedPrimitive(PrimitiveKind.Int),
        EffectivePrimitive(PrimitiveValue.Int(value), ResolvedPrimitive(PrimitiveKind.Int), -1, -1),
        Provenance.Config, -1, -1,
    )

    fun rule(scopeName: String, doc: String?, javaVersion: Long): EffectiveDefaultsEntry = EffectiveDefaultsEntry(
        scope = ScopeKey.Root(scopeName),
        ownerScope = null,
        head = head(scopeName),
        properties = listOf(intProp("javaVersion", javaVersion)),
        loc = 0,
        endLoc = 0,
        doc = doc,
    )

    context("EffectiveDefinitionDumper") {
        test("dumper: a documented [default] list rule renders '///' above its '[i]:' line; a doc-less sibling is unchanged") {
            val list = EffectiveList(
                elements = listOf(
                    rule("javaLib", "A tuned Java library.\nSecond line.", 21),
                    rule("javaLib", null, 11),
                ),
                type = ResolvedList(ResolvedDefaultRule), loc = 0, endLoc = 0,
            )
            val property = EffectiveProperty("defaults", ResolvedList(ResolvedDefaultRule), list, Provenance.Config, -1, -1)

            val dumped = EffectiveDefinitionDumper.dumpProperty(property)

            dumped shouldBe buildString {
                append("defaults: [default] (config)\n")
                append("  /// A tuned Java library.\n")
                append("  /// Second line.\n")
                append("  [0]: javaLib (root javaLib)\n")
                append("    javaVersion: Int = 21 (config)\n")
                append("  [1]: javaLib (root javaLib)\n")
                append("    javaVersion: Int = 11 (config)\n")
            }
        }

        test("dumper: a documented [String: default] preset map entry renders '///' above its key line; a doc-less sibling is unchanged") {
            fun entry(key: String, doc: String?, javaVersion: Long) = EffectiveMapEntry(
                key = EffectivePrimitive(PrimitiveValue.Str(key), ResolvedPrimitive(PrimitiveKind.String), -1, -1),
                value = rule("javaLib", doc, javaVersion),
                loc = 0, endLoc = 0,
            )
            val map = EffectiveMap(
                entries = listOf(
                    entry("java21Lib", "A tuned Java library.", 21),
                    entry("java17Lib", null, 17),
                ),
                type = ResolvedMap(ResolvedPrimitive(PrimitiveKind.String), ResolvedDefaultRule), loc = 0, endLoc = 0,
            )
            val property = EffectiveProperty(
                "presets", ResolvedMap(ResolvedPrimitive(PrimitiveKind.String), ResolvedDefaultRule), map, Provenance.Config, -1, -1,
            )

            val dumped = EffectiveDefinitionDumper.dumpProperty(property)

            dumped shouldBe buildString {
                append("presets: [String: default] (config)\n")
                append("  /// A tuned Java library.\n")
                append("  \"java21Lib\": javaLib (root javaLib)\n")
                append("    javaVersion: Int = 21 (config)\n")
                append("  \"java17Lib\": javaLib (root javaLib)\n")
                append("    javaVersion: Int = 17 (config)\n")
            }
        }

        test("dumper: a doc-less rule list/map renders byte-identical to before this feature (no '///' line at all)") {
            val list = EffectiveList(elements = listOf(rule("javaLib", null, 11)), type = ResolvedList(ResolvedDefaultRule), loc = 0, endLoc = 0)
            val property = EffectiveProperty("defaults", ResolvedList(ResolvedDefaultRule), list, Provenance.Config, -1, -1)

            EffectiveDefinitionDumper.dumpProperty(property) shouldBe
                "defaults: [default] (config)\n  [0]: javaLib (root javaLib)\n    javaVersion: Int = 11 (config)\n"
        }
    }

    context("EffectiveViewRenderer") {
        val root = ResolvedRoot(QName(listOf("Host")), "host", emptyList(), emptySet())

        test("effective view: a documented [default] list rule renders '///' above its entry; a doc-less sibling is unchanged") {
            val list = EffectiveList(
                elements = listOf(rule("javaLib", "A tuned Java library.", 21), rule("javaLib", null, 11)),
                type = ResolvedList(ResolvedDefaultRule), loc = 0, endLoc = 0,
            )
            val property = EffectiveProperty("defaults", ResolvedList(ResolvedDefaultRule), list, Provenance.Config, -1, -1)
            val record = EffectiveRecord(listOf(property), emptyList(), root, -1, -1, 0, 0)
            val definition = EffectiveDefinition("host", root, record)

            val rendered = EffectiveViewRenderer.render(definition).text

            rendered shouldBe buildString {
                append("host {\n")
                append("  defaults [\n")
                append("    /// A tuned Java library.\n")
                append("    javaLib {\n")
                append("      javaVersion 21\n")
                append("    },\n")
                append("    javaLib {\n")
                append("      javaVersion 11\n")
                append("    },\n")
                append("  ]\n")
                append("}\n")
            }
        }

        test("effective view: a documented [String: default] preset entry renders '///' above its entry; a doc-less sibling is unchanged") {
            fun entry(key: String, doc: String?, javaVersion: Long) = EffectiveMapEntry(
                key = EffectivePrimitive(PrimitiveValue.Str(key), ResolvedPrimitive(PrimitiveKind.String), -1, -1),
                value = rule("javaLib", doc, javaVersion),
                loc = 0, endLoc = 0,
            )
            val map = EffectiveMap(
                entries = listOf(entry("java21Lib", "A tuned Java library.", 21), entry("java17Lib", null, 17)),
                type = ResolvedMap(ResolvedPrimitive(PrimitiveKind.String), ResolvedDefaultRule), loc = 0, endLoc = 0,
            )
            val property = EffectiveProperty(
                "presets", ResolvedMap(ResolvedPrimitive(PrimitiveKind.String), ResolvedDefaultRule), map, Provenance.Config, -1, -1,
            )
            val record = EffectiveRecord(listOf(property), emptyList(), root, -1, -1, 0, 0)
            val definition = EffectiveDefinition("host", root, record)

            val rendered = EffectiveViewRenderer.render(definition).text

            rendered shouldBe buildString {
                append("host {\n")
                append("  presets [\n")
                append("    /// A tuned Java library.\n")
                append("    \"java21Lib\": javaLib {\n")
                append("      javaVersion 21\n")
                append("    },\n")
                append("    \"java17Lib\": javaLib {\n")
                append("      javaVersion 17\n")
                append("    },\n")
                append("  ]\n")
                append("}\n")
            }
        }
    }
})
