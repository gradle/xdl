package xdl.lsp.json

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.DefaultsComposer
import xdl.defaults.presetResolver
import xdl.eval.*

/**
 * The tree of values, types and provenance that [EffectiveDefinitionJson] writes for an [EffectiveDefinition],
 * composed containers and their poison included.
 */
class EffectiveDefinitionJsonSpec : FunSpec({

    val schema = """
        root Greeting {
          greetingApp {
            greeting: String = "Hello"
            recipient: String
            volume: Int = 3
            tags: [String]
            aliases: [String: String]
            server: Server
            level: Level
          }
        }

        record Server {
          port: Int = 8080
        }

        type Level = Low | High

        record Low { n: Int }
        record High { n: Int }
    """.trimIndent()

    val registry = run {
        val build = SchemaRegistry.build(listOf(NamedSchema("schema.xdls", schema)))
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    fun evalJson(config: String): String {
        val parsed = Parser.parse("c.xdl", config) as ParseResult.Valid
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap)
        val def = requireNotNull(result.definition) { "no definition; errors=${result.errors}" }
        return EffectiveDefinitionJson.serialize(def)
    }

    test("effective JSON captures values, types, provenance, and union branch") {
        val config = """
            greetingApp {
              recipient "world"
              volume 9
              tags ["a", "b"]
              aliases ["x": "1"]
              server { port 9090 }
              level High { n 2 }
            }
        """.trimIndent()

        val expected = """
            {
              "format": 3,
              "blockName": "greetingApp",
              "root": "Greeting",
              "properties": [
                {
                  "name": "greeting",
                  "type": "String",
                  "provenance": {
                    "kind": "schemaDefault",
                    "label": "default"
                  },
                  "value": {
                    "kind": "primitive",
                    "primitiveKind": "String",
                    "value": "Hello"
                  }
                },
                {
                  "name": "recipient",
                  "type": "String",
                  "provenance": {
                    "kind": "config",
                    "label": "config"
                  },
                  "value": {
                    "kind": "primitive",
                    "primitiveKind": "String",
                    "value": "world"
                  }
                },
                {
                  "name": "volume",
                  "type": "Int",
                  "provenance": {
                    "kind": "config",
                    "label": "config"
                  },
                  "value": {
                    "kind": "primitive",
                    "primitiveKind": "Int",
                    "value": 9
                  }
                },
                {
                  "name": "tags",
                  "type": "[String]",
                  "provenance": {
                    "kind": "config",
                    "label": "config"
                  },
                  "value": {
                    "kind": "list",
                    "elements": [
                      {
                        "kind": "primitive",
                        "primitiveKind": "String",
                        "value": "a"
                      },
                      {
                        "kind": "primitive",
                        "primitiveKind": "String",
                        "value": "b"
                      }
                    ]
                  }
                },
                {
                  "name": "aliases",
                  "type": "[String: String]",
                  "provenance": {
                    "kind": "config",
                    "label": "config"
                  },
                  "value": {
                    "kind": "map",
                    "entries": [
                      {
                        "key": {
                          "kind": "primitive",
                          "primitiveKind": "String",
                          "value": "x"
                        },
                        "value": {
                          "kind": "primitive",
                          "primitiveKind": "String",
                          "value": "1"
                        }
                      }
                    ]
                  }
                },
                {
                  "name": "server",
                  "type": "Server",
                  "provenance": {
                    "kind": "config",
                    "label": "config"
                  },
                  "value": {
                    "kind": "record",
                    "type": "Server",
                    "properties": [
                      {
                        "name": "port",
                        "type": "Int",
                        "provenance": {
                          "kind": "config",
                          "label": "config"
                        },
                        "value": {
                          "kind": "primitive",
                          "primitiveKind": "Int",
                          "value": 9090
                        }
                      }
                    ],
                    "extensions": []
                  }
                },
                {
                  "name": "level",
                  "type": "Level",
                  "branch": "High",
                  "provenance": {
                    "kind": "config",
                    "label": "config"
                  },
                  "value": {
                    "kind": "record",
                    "type": "High",
                    "properties": [
                      {
                        "name": "n",
                        "type": "Int",
                        "provenance": {
                          "kind": "config",
                          "label": "config"
                        },
                        "value": {
                          "kind": "primitive",
                          "primitiveKind": "Int",
                          "value": 2
                        }
                      }
                    ],
                    "extensions": []
                  }
                }
              ],
              "extensions": []
            }
        """.trimIndent() + "\n"

        evalJson(config) shouldBe expected
    }

    context("number literals") {
        val numberRegistry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "metrics.xdls",
                        """
                        root Metrics {
                          metrics {
                            ratio: Float
                            whole: Float
                            count: Int
                          }
                        }
                        """.trimIndent(),
                    )
                )
            )
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            build.registry
        }

        test("numbers: Int is integral, Float renders as a JSON number and collapses when whole") {
            // `whole` is a `Float` that the export writes as `2` (see the `Float` arm of `primitiveNode` in
            // `EffectiveDefinitionJson.kt`).
            val config = "metrics {\n  ratio 1.5\n  whole 2.0\n  count 7\n}\n"
            val parsed = Parser.parse("c.xdl", config) as ParseResult.Valid
            val result = Evaluator.evaluate(numberRegistry, parsed.file, parsed.sourceMap)
            result.errors shouldBe emptyList()

            val expected = """
                {
                  "format": 3,
                  "blockName": "metrics",
                  "root": "Metrics",
                  "properties": [
                    {
                      "name": "ratio",
                      "type": "Float",
                      "provenance": {
                        "kind": "config",
                        "label": "config"
                      },
                      "value": {
                        "kind": "primitive",
                        "primitiveKind": "Float",
                        "value": 1.5
                      }
                    },
                    {
                      "name": "whole",
                      "type": "Float",
                      "provenance": {
                        "kind": "config",
                        "label": "config"
                      },
                      "value": {
                        "kind": "primitive",
                        "primitiveKind": "Float",
                        "value": 2
                      }
                    },
                    {
                      "name": "count",
                      "type": "Int",
                      "provenance": {
                        "kind": "config",
                        "label": "config"
                      },
                      "value": {
                        "kind": "primitive",
                        "primitiveKind": "Int",
                        "value": 7
                      }
                    }
                  ],
                  "extensions": []
                }
            """.trimIndent() + "\n"

            EffectiveDefinitionJson.serialize(result.definition!!) shouldBe expected
        }
    }

    context("composed-container full fidelity") {
        val composedSchema = """
            root Host {
              host {
                items: [String]
              }
            }
        """.trimIndent()

        val composedRegistry = run {
            val build = SchemaRegistry.build(listOf(NamedSchema("host.xdls", composedSchema)))
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            build.registry
        }
        val hostRoot = composedRegistry.resolveRoot("host")!!

        fun strLit(s: String) = EffectivePrimitive(PrimitiveValue.Str(s), ResolvedPrimitive(PrimitiveKind.String), -1, -1)
        fun pluginOrigin(doc: String) = ContainerOrigin(
            documentName = doc, loc = 0, endLoc = 0, layer = "plugin", label = doc,
            scope = ScopeKey.Root("host"), contributor = doc,
        )

        test("composed list: element origin + op, and the removed sidecar, serialize with full fidelity") {
            // A plugin appends `"alpha"`, and the configuration appends `"beta"` and removes `"alpha"`.
            val descriptors = listOf(ListDescriptor(append = listOf(strLit("alpha"))))
            val cell = ListComposedCell(
                origins = listOf(pluginOrigin("plugin.xdl")),
                descriptors = descriptors,
                fold = foldList(descriptors),
                cellPoison = null,
            )
            val defaults = DefaultsEnvironment.of(mapOf(hostRoot to mapOf("items" to cell)), errors = emptyList())
            val config = """
                host {
                  items { append ["beta"] remove ["alpha"] }
                }
            """.trimIndent()
            val parsed = Parser.parse("c.xdl", config) as ParseResult.Valid
            val result = Evaluator.evaluate(composedRegistry, parsed.file, parsed.sourceMap, defaults)
            result.errors shouldBe emptyList()
            val json = EffectiveDefinitionJson.serialize(result.definition!!)

            val expected = """
                {
                  "format": 3,
                  "blockName": "host",
                  "root": "Host",
                  "properties": [
                    {
                      "name": "items",
                      "type": "[String]",
                      "provenance": {
                        "kind": "composed",
                        "label": "composed"
                      },
                      "value": {
                        "kind": "composedList",
                        "elements": [
                          {
                            "op": "APPEND",
                            "origin": {
                              "kind": "config"
                            },
                            "value": {
                              "kind": "primitive",
                              "primitiveKind": "String",
                              "value": "beta"
                            }
                          }
                        ],
                        "removed": [
                          {
                            "value": "\"alpha\"",
                            "removedBy": {
                              "kind": "config"
                            },
                            "addedBy": {
                              "kind": "contribution",
                              "document": "plugin.xdl",
                              "layer": "plugin",
                              "rank": 0,
                              "scope": "root host"
                            }
                          }
                        ]
                      }
                    }
                  ],
                  "extensions": []
                }
            """.trimIndent() + "\n"
            json shouldBe expected
        }

        test("a rule's remove that drops nothing is under unmatchedRemoves, and the configuration's own is not") {
            // A plugin appends `"alpha"` and removes `"gamma"`, which nothing adds. The configuration removes `"zeta"`,
            // which nothing adds either, and its text shows that remove.
            val descriptors = listOf(ListDescriptor(append = listOf(strLit("alpha")), remove = listOf(strLit("gamma"))))
            val cell = ListComposedCell(
                origins = listOf(pluginOrigin("plugin.xdl")),
                descriptors = descriptors,
                fold = foldList(descriptors),
                cellPoison = null,
            )
            val defaults = DefaultsEnvironment.of(mapOf(hostRoot to mapOf("items" to cell)), errors = emptyList())
            val config = """
                host {
                  items { remove ["zeta"] }
                }
            """.trimIndent()
            val parsed = Parser.parse("c.xdl", config) as ParseResult.Valid
            val result = Evaluator.evaluate(composedRegistry, parsed.file, parsed.sourceMap, defaults)
            result.errors shouldBe emptyList()
            val json = EffectiveDefinitionJson.serialize(result.definition!!)

            json shouldContain """
                        "removed": [],
                        "unmatchedRemoves": [
                          {
                            "value": "\"gamma\"",
                            "removedBy": {
                              "kind": "contribution",
                              "document": "plugin.xdl",
                              "layer": "plugin",
                              "rank": 0,
                              "scope": "root host"
                            }
                          }
                        ]
            """.trimIndent().prependIndent("        ")
            json shouldNotContain "zeta"
        }
    }

    context("composed containers, through the REAL pipeline") {
        // The tests of this context compose their defaults with `resolveDefaults`, as the server composes them (see
        // the file comment of `JsonGoldenFixtures.kt`).

        test("composed map: entry origin + op, the overrides list, and the removed sidecar") {
            // The settings layer is above the plugin's. Its new `put` of `junit` gives an `overrides` entry, and its
            // `remove` of `groovy` reaches the plugin's entry, which gives one `removed:` entry naming both.
            val registry = registryOf(
                """
                package demo
                trait Versions { versions: [String: String]? }
                root Catalog with Versions {
                  catalog {
                    name: String
                  }
                }
                root Host { host { defaults: [default]? } }
                """.trimIndent()
            )
            val defaults = resolveDefaults(
                registry,
                DefaultsSource(
                    "plugin-base", "plugin",
                    """
                    host {
                      defaults [
                        Versions { versions { put [groovy: "4.0", junit: "5.10"] } }
                      ]
                    }
                    """.trimIndent(),
                ),
                DefaultsSource(
                    "settings.gradle.xdl", "settings",
                    """
                    host {
                      defaults [
                        Versions { versions { put [junit: "5.11", kotlin: "2.3"] remove ["groovy"] } }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            // No `versions` is written in the configuration, and the cell projects all the same.
            val parsed = Parser.parse("c.xdl", "catalog {\n  name \"c\"\n}\n") as ParseResult.Valid
            val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, defaults.environment)
            result.errors shouldBe emptyList()

            val expected = """
                {
                  "format": 3,
                  "blockName": "catalog",
                  "root": "Catalog",
                  "properties": [
                    {
                      "name": "name",
                      "type": "String",
                      "provenance": {
                        "kind": "config",
                        "label": "config"
                      },
                      "value": {
                        "kind": "primitive",
                        "primitiveKind": "String",
                        "value": "c"
                      }
                    },
                    {
                      "name": "versions",
                      "type": "[String: String]",
                      "provenance": {
                        "kind": "composed",
                        "label": "composed"
                      },
                      "value": {
                        "kind": "composedMap",
                        "entries": [
                          {
                            "key": {
                              "kind": "primitive",
                              "primitiveKind": "String",
                              "value": "junit"
                            },
                            "op": "PUT",
                            "origin": {
                              "kind": "contribution",
                              "document": "settings.gradle.xdl",
                              "layer": "settings",
                              "rank": 3,
                              "scope": "trait Versions"
                            },
                            "overrides": [
                              {
                                "kind": "contribution",
                                "document": "plugin-base",
                                "layer": "plugin",
                                "rank": 3,
                                "scope": "trait Versions"
                              }
                            ],
                            "value": {
                              "kind": "primitive",
                              "primitiveKind": "String",
                              "value": "5.11"
                            }
                          },
                          {
                            "key": {
                              "kind": "primitive",
                              "primitiveKind": "String",
                              "value": "kotlin"
                            },
                            "op": "PUT",
                            "origin": {
                              "kind": "contribution",
                              "document": "settings.gradle.xdl",
                              "layer": "settings",
                              "rank": 3,
                              "scope": "trait Versions"
                            },
                            "value": {
                              "kind": "primitive",
                              "primitiveKind": "String",
                              "value": "2.3"
                            }
                          }
                        ],
                        "removed": [
                          {
                            "key": {
                              "kind": "primitive",
                              "primitiveKind": "String",
                              "value": "groovy"
                            },
                            "removedBy": {
                              "kind": "contribution",
                              "document": "settings.gradle.xdl",
                              "layer": "settings",
                              "rank": 3,
                              "scope": "trait Versions"
                            },
                            "addedBy": {
                              "kind": "contribution",
                              "document": "plugin-base",
                              "layer": "plugin",
                              "rank": 3,
                              "scope": "trait Versions"
                            }
                          }
                        ]
                      }
                    }
                  ],
                  "extensions": []
                }
            """.trimIndent() + "\n"

            EffectiveDefinitionJson.serialize(result.definition!!) shouldBe expected
        }

        test("composed list: the seal window reports both the floor and the lock") {
            // Four contributors, one per layer. The `reset` of settings drops the append of the plugin, and the
            // `restrict` of project keeps out the append of init. Only the `window` node reports these two.
            val registry = registryOf(
                """
                package demo
                trait Tags { tags: [String]? }
                root Lib with Tags {
                  lib {
                    name: String
                  }
                }
                root Host { host { defaults: [default]? } }
                """.trimIndent()
            )
            val defaults = resolveDefaults(
                registry,
                DefaultsSource("plugin-a", "plugin", "host {\n  defaults [\n    Tags { tags { append [\"a\"] } }\n  ]\n}\n"),
                DefaultsSource("settings.gradle.xdl", "settings", "host {\n  defaults [\n    Tags { tags { reset [\"s\"] } }\n  ]\n}\n"),
                DefaultsSource("project-lock", "project", "host {\n  defaults [\n    Tags { tags { restrict [\"s\", \"p\"] } }\n  ]\n}\n"),
                DefaultsSource("init.gradle.xdl", "init", "host {\n  defaults [\n    Tags { tags { append [\"z\"] } }\n  ]\n}\n"),
            )
            val parsed = Parser.parse("c.xdl", "lib {\n  name \"w\"\n}\n") as ParseResult.Valid
            val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, defaults.environment)
            result.errors shouldBe emptyList()

            val expected = """
                {
                  "format": 3,
                  "blockName": "lib",
                  "root": "Lib",
                  "properties": [
                    {
                      "name": "name",
                      "type": "String",
                      "provenance": {
                        "kind": "config",
                        "label": "config"
                      },
                      "value": {
                        "kind": "primitive",
                        "primitiveKind": "String",
                        "value": "w"
                      }
                    },
                    {
                      "name": "tags",
                      "type": "[String]",
                      "provenance": {
                        "kind": "composed",
                        "label": "composed"
                      },
                      "value": {
                        "kind": "composedList",
                        "elements": [
                          {
                            "op": "SEED",
                            "origin": {
                              "kind": "contribution",
                              "document": "project-lock",
                              "layer": "project",
                              "rank": 3,
                              "scope": "trait Tags"
                            },
                            "value": {
                              "kind": "primitive",
                              "primitiveKind": "String",
                              "value": "s"
                            }
                          },
                          {
                            "op": "SEED",
                            "origin": {
                              "kind": "contribution",
                              "document": "project-lock",
                              "layer": "project",
                              "rank": 3,
                              "scope": "trait Tags"
                            },
                            "value": {
                              "kind": "primitive",
                              "primitiveKind": "String",
                              "value": "p"
                            }
                          }
                        ],
                        "removed": [],
                        "window": {
                          "floorOrigin": {
                            "kind": "contribution",
                            "document": "settings.gradle.xdl",
                            "layer": "settings",
                            "rank": 3,
                            "scope": "trait Tags"
                          },
                          "unobservedBelow": 1,
                          "lockOrigin": {
                            "kind": "contribution",
                            "document": "project-lock",
                            "layer": "project",
                            "rank": 3,
                            "scope": "trait Tags"
                          },
                          "unobservedAbove": 1
                        }
                      }
                    }
                  ],
                  "extensions": []
                }
            """.trimIndent() + "\n"

            EffectiveDefinitionJson.serialize(result.definition!!) shouldBe expected
        }
    }

    context("poison leaf") {
        test("a surviving poisoned leaf serializes with its detail, contributors, and escapes") {
            // Two plugins that no authority orders write one key of a `[String: Lib]` map and disagree on one leaf
            // (`docs/specs/composable-defaults-spec.md` §6.5). That leaf poisons and its sibling composes. The tree
            // still projects, beside the located error of §6.4.
            val registry = registryOf(
                """
                package demo
                record Lib { module: String?  ref: String? }
                root T { t { libs: [String: Lib]? } }
                root Host { host { defaults: [default]? } }
                """.trimIndent()
            )
            val defaults = resolveDefaults(
                registry,
                DefaultsSource(
                    "plugin-a", "plugin",
                    "host {\n  defaults [\n    t { libs { put [groovy: { module \"g\"  ref \"1.0\" }] } }\n  ]\n}\n",
                ),
                DefaultsSource(
                    "plugin-b", "plugin",
                    "host {\n  defaults [\n    t { libs { put [groovy: { module \"h\"  ref \"1.0\" }] } }\n  ]\n}\n",
                ),
            )
            val parsed = Parser.parse("c.xdl", "t { }\n") as ParseResult.Valid
            val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, defaults.environment)
            result.errors.size shouldBe 1

            val expected = """
                {
                  "format": 3,
                  "blockName": "t",
                  "root": "T",
                  "properties": [
                    {
                      "name": "libs",
                      "type": "[String: Lib]",
                      "provenance": {
                        "kind": "composed",
                        "label": "composed"
                      },
                      "value": {
                        "kind": "composedMap",
                        "entries": [
                          {
                            "key": {
                              "kind": "primitive",
                              "primitiveKind": "String",
                              "value": "groovy"
                            },
                            "op": "PUT",
                            "origin": {
                              "kind": "contribution",
                              "document": "plugin-b",
                              "layer": "plugin",
                              "rank": 0,
                              "scope": "root t"
                            },
                            "value": {
                              "kind": "record",
                              "type": "Lib",
                              "properties": [
                                {
                                  "name": "module",
                                  "type": "String",
                                  "provenance": {
                                    "kind": "composed",
                                    "label": "composed"
                                  },
                                  "value": {
                                    "kind": "poison",
                                    "detail": "incomparable — neither depends on the other; escapes: a reset at a strictly higher point, or an authority edge between them",
                                    "contributors": [
                                      {
                                        "label": "plugin-a = \"g\"",
                                        "document": "plugin-a",
                                        "valueLiteral": "\"g\""
                                      },
                                      {
                                        "label": "plugin-b = \"h\"",
                                        "document": "plugin-b",
                                        "valueLiteral": "\"h\""
                                      }
                                    ],
                                    "escapes": [
                                      "reset-above",
                                      "authority-edge"
                                    ]
                                  }
                                },
                                {
                                  "name": "ref",
                                  "type": "String",
                                  "provenance": {
                                    "kind": "userDefault",
                                    "layer": "plugin",
                                    "scope": "root t",
                                    "label": "plugin default for root t"
                                  },
                                  "value": {
                                    "kind": "primitive",
                                    "primitiveKind": "String",
                                    "value": "1.0"
                                  }
                                }
                              ],
                              "extensions": []
                            }
                          }
                        ],
                        "removed": []
                      }
                    }
                  ],
                  "extensions": []
                }
            """.trimIndent() + "\n"

            EffectiveDefinitionJson.serialize(result.definition!!) shouldBe expected
        }
    }

    context("presets") {
        test("a preset-invoked property reports Provenance.Preset; the ambient default beside it stays a userDefault") {
            // The example of `docs/specs/presets-spec.md` §0. One settings document declares a `presets` slot and
            // an ambient `defaults` slot over one root, and the configuration invokes the preset. `javaVersion`
            // reports the definition site of the preset (§7), and `debug` the ambient default.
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
                  "properties": [
                    {
                      "name": "javaVersion",
                      "type": "Int",
                      "provenance": {
                        "kind": "preset",
                        "preset": "java17Lib",
                        "layer": "settings",
                        "scope": "root javaLib",
                        "label": "settings preset 'java17Lib' for root javaLib"
                      },
                      "value": {
                        "kind": "primitive",
                        "primitiveKind": "Int",
                        "value": 17
                      }
                    },
                    {
                      "name": "debug",
                      "type": "Bool",
                      "provenance": {
                        "kind": "userDefault",
                        "layer": "settings",
                        "scope": "root javaLib",
                        "label": "settings default for root javaLib"
                      },
                      "value": {
                        "kind": "primitive",
                        "primitiveKind": "Bool",
                        "value": false
                      }
                    }
                  ],
                  "extensions": []
                }
            """.trimIndent() + "\n"

            EffectiveDefinitionJson.serialize(result.definition!!) shouldBe expected
        }
    }

    context("the [default]-typed property") {
        test("a [default]-typed property serializes each rule's head, scope, and body") {
            // One rule for each kind of target, a root, an extension, a trait and a record. Each rule node holds its
            // head as written and, apart from it, the scope that the head resolves to, since one scope has several
            // spellings. The tree holds the rule nodes only with a `DefaultsRuleResolver`, here
            // `DefaultsComposer.ruleResolver`.
            val registry = registryOf(
                """
                package demo
                trait Component { publishJavadoc: Bool? }
                record Library { coordinates: String }
                root JavaLibrary with Component {
                  javaLibrary {
                    name: String
                    javaVersion: Int = 8
                  }
                }
                extension Checkstyle for Component {
                  checkstyle {
                    configFile: String?
                  }
                }
                root Host { host { defaults: [default]? } }
                """.trimIndent()
            )
            val config = """
                host {
                  defaults [
                    javaLibrary { javaVersion 17 }
                    checkstyle { configFile "cfg/cs.xml" }
                    Component { publishJavadoc true }
                    Library { coordinates "g:a:1" }
                  ]
                }
            """.trimIndent() + "\n"
            val parsed = Parser.parse("settings.gradle.xdl", config) as ParseResult.Valid
            val result = Evaluator.evaluate(
                registry, parsed.file, parsed.sourceMap,
                defaultsRuleResolver = DefaultsComposer.ruleResolver,
            )
            result.errors shouldBe emptyList()

            val expected = """
                {
                  "format": 3,
                  "blockName": "host",
                  "root": "Host",
                  "properties": [
                    {
                      "name": "defaults",
                      "type": "[default]",
                      "provenance": {
                        "kind": "config",
                        "label": "config"
                      },
                      "value": {
                        "kind": "defaultsRules",
                        "rules": [
                          {
                            "head": "javaLibrary",
                            "scope": "root javaLibrary",
                            "properties": [
                              {
                                "name": "javaVersion",
                                "type": "Int",
                                "provenance": {
                                  "kind": "config",
                                  "label": "config"
                                },
                                "value": {
                                  "kind": "primitive",
                                  "primitiveKind": "Int",
                                  "value": 17
                                }
                              }
                            ]
                          },
                          {
                            "head": "checkstyle",
                            "scope": "extension checkstyle",
                            "properties": [
                              {
                                "name": "configFile",
                                "type": "String",
                                "provenance": {
                                  "kind": "config",
                                  "label": "config"
                                },
                                "value": {
                                  "kind": "primitive",
                                  "primitiveKind": "String",
                                  "value": "cfg/cs.xml"
                                }
                              }
                            ]
                          },
                          {
                            "head": "Component",
                            "scope": "trait Component",
                            "properties": [
                              {
                                "name": "publishJavadoc",
                                "type": "Bool",
                                "provenance": {
                                  "kind": "config",
                                  "label": "config"
                                },
                                "value": {
                                  "kind": "primitive",
                                  "primitiveKind": "Bool",
                                  "value": true
                                }
                              }
                            ]
                          },
                          {
                            "head": "Library",
                            "scope": "record Library",
                            "properties": [
                              {
                                "name": "coordinates",
                                "type": "String",
                                "provenance": {
                                  "kind": "config",
                                  "label": "config"
                                },
                                "value": {
                                  "kind": "primitive",
                                  "primitiveKind": "String",
                                  "value": "g:a:1"
                                }
                              }
                            ]
                          }
                        ]
                      }
                    }
                  ],
                  "extensions": []
                }
            """.trimIndent() + "\n"

            EffectiveDefinitionJson.serialize(result.definition!!) shouldBe expected
        }
    }
})
