package xdl.lsp.json

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.DefaultsComposer
import xdl.defaults.presetResolver
import xdl.eval.*
import xdl.json.Json

/**
 * The contributions of defaults to each property that [ContributionsJson] writes, a default that the configuration
 * shadows included, and the paths that key them.
 */
class ContributionsJsonSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    root Host {
                      host {
                        version: String
                        greeting: String = "Hello"
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }
    val host = registry.resolveRoot("host")!!

    test("contributions: a config value shadowing a settings default still lists the default") {
        val versionType = host.rootProperties.first { it.name == "version" }.type
        val settingsDefault = ResolvedDefault(
            value = EffectivePrimitive(PrimitiveValue.Str("1.0"), versionType, 0, 0),
            source = ScopeKey.Root("host"),
            documentName = "settings.gradle.xdl",
            loc = 0, endLoc = 0, layer = "settings",
        )
        val defaults = DefaultsEnvironment.of(mapOf(host to mapOf("version" to settingsDefault)), emptyList())

        // The configuration sets the value that the settings default supplies.
        val parsed = Parser.parse("c.xdl", "host {\n  version \"1.0\"\n}\n") as ParseResult.Valid
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, defaults)
        result.errors shouldBe emptyList()

        val expected = """
            {
              "format": 3,
              "blockName": "host",
              "root": "Host",
              "properties": {
                "version": {
                  "type": "String",
                  "winner": {
                    "kind": "config",
                    "label": "config"
                  },
                  "contributions": [
                    {
                      "kind": "default",
                      "layer": "settings",
                      "scope": "root host",
                      "value": "\"1.0\"",
                      "document": "settings.gradle.xdl"
                    }
                  ]
                },
                "greeting": {
                  "type": "String",
                  "winner": {
                    "kind": "schemaDefault",
                    "label": "default"
                  },
                  "contributions": []
                }
              }
            }
        """.trimIndent() + "\n"

        ContributionsJson.serialize(result.definition!!, defaults) shouldBe expected
    }

    context("presets") {
        test("contributions: a preset-won property reports the preset winner with no ambient contribution") {
            // A property that a preset wins, beside an ambient default of `debug`. Its `winner` is the preset, and
            // its `contributions` list is empty, since the export reads the cells of the ambient environment and a
            // preset's cells hold only in the subtree of its invocation (`docs/specs/presets-spec.md` §6.4).
            val presetRegistry = registryOf(
                """
                package demo
                root Host {
                  host {
                    defaults: [default]?
                    presets: [String: default]?
                  }
                }
                root JavaLibrary {
                  javaLib {
                    javaVersion: Int = 11
                    debug: Bool = true
                  }
                }
                """.trimIndent()
            )
            val resolution = resolveDefaults(
                presetRegistry,
                DefaultsSource(
                    "settings.gradle.xdl", "settings",
                    """
                    host {
                      presets [
                        java17Lib: javaLib { javaVersion 17 }
                      ]
                      defaults [
                        javaLib { debug false }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val parsed = Parser.parse("c.xdl", "java17Lib {}\n") as ParseResult.Valid
            val result = Evaluator.evaluate(
                presetRegistry, parsed.file, parsed.sourceMap, resolution.environment,
                defaultsRuleResolver = DefaultsComposer.ruleResolver,
                presetResolver = resolution.presetResolver("project"),
            )
            result.errors shouldBe emptyList()

            val expected = """
                {
                  "format": 3,
                  "blockName": "javaLib",
                  "root": "JavaLibrary",
                  "properties": {
                    "javaVersion": {
                      "type": "Int",
                      "winner": {
                        "kind": "preset",
                        "preset": "java17Lib",
                        "layer": "settings",
                        "scope": "root javaLib",
                        "label": "settings preset 'java17Lib' for root javaLib"
                      },
                      "contributions": []
                    },
                    "debug": {
                      "type": "Bool",
                      "winner": {
                        "kind": "userDefault",
                        "layer": "settings",
                        "scope": "root javaLib",
                        "label": "settings default for root javaLib"
                      },
                      "contributions": [
                        {
                          "kind": "default",
                          "layer": "settings",
                          "scope": "root javaLib",
                          "value": "false",
                          "document": "settings.gradle.xdl"
                        }
                      ]
                    }
                  }
                }
            """.trimIndent() + "\n"

            ContributionsJson.serialize(result.definition!!, resolution.environment) shouldBe expected
        }
    }

    context("containers") {
        test("contributions: a [String: Record] deep merge reports each merged leaf under a bracketed key") {
            // A record that exists only as an entry of a `[String: Dep]` map, whose leaves each report the
            // contributor that merged it (`docs/specs/composable-defaults-spec.md` §7). The two contributors are
            // at two layers, so that each leaf names its own and the fold order is total.
            val containerRegistry = registryOf(
                """
                package demo
                record Dep { version: String?  scope: String?  tags: [String]? }
                root T { t { deps: [String: Dep]? } }
                root Host { host { defaults: [default]? } }
                """.trimIndent()
            )
            val resolution = resolveDefaults(
                containerRegistry,
                DefaultsSource(
                    "plugin-a", "plugin",
                    """
                    host {
                      defaults [
                        t { deps { put [groovy: { version "4.0"  scope "impl" }] } }
                      ]
                    }
                    """.trimIndent(),
                ),
                DefaultsSource(
                    "settings.gradle.xdl", "settings",
                    """
                    host {
                      defaults [
                        t { deps { put [groovy: { version "4.0"  tags ["x"] }] } }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val parsed = Parser.parse("c.xdl", "t {}\n") as ParseResult.Valid
            val result = Evaluator.evaluate(
                containerRegistry, parsed.file, parsed.sourceMap, resolution.environment,
                defaultsRuleResolver = DefaultsComposer.ruleResolver,
            )
            result.errors shouldBe emptyList()

            val expected = """
                {
                  "format": 3,
                  "blockName": "t",
                  "root": "T",
                  "properties": {
                    "deps": {
                      "type": "[String: Dep]",
                      "winner": {
                        "kind": "composed",
                        "label": "composed"
                      },
                      "contributions": [
                        {
                          "kind": "container",
                          "layer": "plugin",
                          "rank": 0,
                          "document": "plugin-a",
                          "scope": "root t",
                          "ops": {
                            "put": [
                              "\"groovy\""
                            ]
                          }
                        },
                        {
                          "kind": "container",
                          "layer": "settings",
                          "rank": 0,
                          "document": "settings.gradle.xdl",
                          "scope": "root t",
                          "ops": {
                            "put": [
                              "\"groovy\""
                            ]
                          }
                        }
                      ]
                    },
                    "deps[\"groovy\"].version": {
                      "type": "String",
                      "winner": {
                        "kind": "userDefault",
                        "layer": "settings",
                        "scope": "root t",
                        "label": "settings default for root t"
                      },
                      "contributions": []
                    },
                    "deps[\"groovy\"].scope": {
                      "type": "String",
                      "winner": {
                        "kind": "userDefault",
                        "layer": "plugin",
                        "scope": "root t",
                        "label": "plugin default for root t"
                      },
                      "contributions": []
                    },
                    "deps[\"groovy\"].tags": {
                      "type": "[String]",
                      "winner": {
                        "kind": "userDefault",
                        "layer": "settings",
                        "scope": "root t",
                        "label": "settings default for root t"
                      },
                      "contributions": []
                    }
                  }
                }
            """.trimIndent() + "\n"

            ContributionsJson.serialize(result.definition!!, resolution.environment) shouldBe expected
        }

        test("contributions: a plain list of records addresses elements by 0-based fold-order index") {
            // A list written in the configuration that nothing composes, which the export reads as an
            // `EffectiveSequence`, as it reads a composed one. A leaf that the schema defaults reports
            // `schemaDefault` as its winner and no contribution (see `ContributionsJson`).
            val listRegistry = registryOf(
                """
                package demo
                record Elem { name: String  level: Int = 3 }
                root L { l { items: [Elem]? } }
                """.trimIndent()
            )
            val parsed = Parser.parse("c.xdl", "l {\n  items [{ name \"a\" }, { name \"b\" }]\n}\n") as ParseResult.Valid
            val result = Evaluator.evaluate(listRegistry, parsed.file, parsed.sourceMap)
            result.errors shouldBe emptyList()

            val payload = ContributionsJson.serialize(result.definition!!, DefaultsEnvironment.EMPTY)
            propertyKeys(payload) shouldBe listOf(
                "items", "items[0].name", "items[0].level", "items[1].name", "items[1].level",
            )
            propertyAt(payload, "items[1].level")["winner"]!!.objOrNull()!!["kind"] shouldBe Json.Str("schemaDefault")
            propertyAt(payload, "items[1].level")["contributions"] shouldBe Json.Arr(emptyList())
        }

        test("contributions: bracketed steps compose through a container inside a container") {
            val nestedRegistry = registryOf(
                """
                package demo
                record Sub { name: String? }
                record Dep { version: String?  transitive: [Sub]? }
                root T { t { deps: [String: Dep]? } }
                """.trimIndent()
            )
            val config = "t {\n  deps [\"groovy\": { version \"4.0\"  transitive [{ name \"asm\" }] }]\n}\n"
            val parsed = Parser.parse("c.xdl", config) as ParseResult.Valid
            val result = Evaluator.evaluate(nestedRegistry, parsed.file, parsed.sourceMap)
            result.errors shouldBe emptyList()

            propertyKeys(ContributionsJson.serialize(result.definition!!, DefaultsEnvironment.EMPTY)) shouldBe listOf(
                "deps",
                "deps[\"groovy\"].version",
                "deps[\"groovy\"].transitive",
                "deps[\"groovy\"].transitive[0].name",
            )
        }

        test("contributions: a map key rides as its .xdl literal — Symbol, Int, and a dotted String") {
            // Each key in a path is its `.xdl` literal (see `ContributionsJson`), here a `Symbol`, an `Int`, and a
            // `String` with a `.` in it.
            val keyRegistry = registryOf(
                """
                package demo
                record Dep { name: String? }
                root K { k { bySym: [Symbol: Dep]?  byInt: [Int: Dep]?  byStr: [String: Dep]? } }
                """.trimIndent()
            )
            val config = "k {\n  bySym [:alpha: { name \"s\" }]\n  byInt [7: { name \"i\" }]\n" +
                "  byStr [\"com.acme.tool\": { name \"d\" }]\n}\n"
            val parsed = Parser.parse("c.xdl", config) as ParseResult.Valid
            val result = Evaluator.evaluate(keyRegistry, parsed.file, parsed.sourceMap)
            result.errors shouldBe emptyList()

            propertyKeys(ContributionsJson.serialize(result.definition!!, DefaultsEnvironment.EMPTY)) shouldBe listOf(
                "bySym", "bySym[:alpha].name",
                "byInt", "byInt[7].name",
                "byStr", "byStr[\"com.acme.tool\"].name",
            )
        }
    }

    context("poison") {
        test("contributions: a poisoned map entry reports the poison and no winner") {
            // A whole entry that two `put`s of one key with different values poison
            // (`docs/specs/composable-defaults-spec.md` §6.4), which has no value to descend into. It reports at its
            // own path, with a `poisoned` contribution and no `winner`.
            val poisonRegistry = registryOf(
                """
                package demo
                root T { t { deps: [String: String]? } }
                root Host { host { defaults: [default]? } }
                """.trimIndent()
            )
            val resolution = resolveDefaults(
                poisonRegistry,
                DefaultsSource("plugin-a", "plugin", "host {\n  defaults [\n    t { deps { put [groovy: \"4.0\"] } }\n  ]\n}"),
                DefaultsSource("plugin-b", "plugin", "host {\n  defaults [\n    t { deps { put [groovy: \"5.0\"] } }\n  ]\n}"),
            )
            val parsed = Parser.parse("c.xdl", "t {}\n") as ParseResult.Valid
            val result = Evaluator.evaluate(
                poisonRegistry, parsed.file, parsed.sourceMap, resolution.environment,
                defaultsRuleResolver = DefaultsComposer.ruleResolver,
            )

            val payload = ContributionsJson.serialize(result.definition!!, resolution.environment)
            propertyKeys(payload) shouldBe listOf("deps", "deps[\"groovy\"]")
            val entry = propertyAt(payload, "deps[\"groovy\"]")
            entry["winner"] shouldBe null
            entry["type"] shouldBe Json.Str("String")
            val poison = entry["contributions"]!!.arrayItems().single().objOrNull()!!
            poison["kind"] shouldBe Json.Str("poisoned")
            poison["contributors"]!!.arrayItems().size shouldBe 2
        }

        test("contributions: a per-leaf poison inside a merged record entry rides as a poisoned contribution") {
            // A poison of one leaf of a merged record entry, which the cell of the host map holds, and not a cell of
            // the leaf. The leaf reports it as a `poisoned` contribution beside its `composed` winner.
            val poisonRegistry = registryOf(
                """
                package demo
                record Dep { version: String? }
                root T { t { deps: [String: Dep]? } }
                root Host { host { defaults: [default]? } }
                """.trimIndent()
            )
            val resolution = resolveDefaults(
                poisonRegistry,
                DefaultsSource("plugin-a", "plugin", "host {\n  defaults [\n    t { deps { put [groovy: { version \"4.0\" }] } }\n  ]\n}"),
                DefaultsSource("plugin-b", "plugin", "host {\n  defaults [\n    t { deps { put [groovy: { version \"5.0\" }] } }\n  ]\n}"),
            )
            val parsed = Parser.parse("c.xdl", "t {}\n") as ParseResult.Valid
            val result = Evaluator.evaluate(
                poisonRegistry, parsed.file, parsed.sourceMap, resolution.environment,
                defaultsRuleResolver = DefaultsComposer.ruleResolver,
            )

            val payload = ContributionsJson.serialize(result.definition!!, resolution.environment)
            propertyKeys(payload) shouldBe listOf("deps", "deps[\"groovy\"].version")
            val leaf = propertyAt(payload, "deps[\"groovy\"].version")
            leaf["winner"]!!.objOrNull()!!["kind"] shouldBe Json.Str("composed")
            leaf["contributions"]!!.arrayItems().single().objOrNull()!!["kind"] shouldBe Json.Str("poisoned")
        }
    }
})

/** The keys of the `properties` object of [payload], in the order of the payload. */
private fun propertyKeys(payload: String): List<String> =
    Json.parse(payload).objOrNull()!!["properties"]!!.objOrNull()!!.entries.map { it.first }

private fun propertyAt(payload: String, path: String): Json.Obj =
    Json.parse(payload).objOrNull()!!["properties"]!!.objOrNull()!![path]!!.objOrNull()!!
