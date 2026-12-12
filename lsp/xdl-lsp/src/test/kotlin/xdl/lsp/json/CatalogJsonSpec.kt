package xdl.lsp.json

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.eval.*
import xdl.json.Json
import xdl.lsp.ParsedSchema
import xdl.lsp.Universe

/**
 * The schema catalog that [CatalogJson] writes for a [Universe], with its relationship arrays of dotted qnames. The
 * tests build the universe as the server does, since [CatalogJson] takes the universe whole, its aliases included.
 */
class CatalogJsonSpec : FunSpec({

    /** The universe of [schemas], each a document name and a text, built by [Universe.build] as a rebuild does. */
    fun universeOf(vararg schemas: Pair<String, String>): Universe {
        val parsed = schemas.map { (documentName, source) ->
            ParsedNamedSchema.parse(NamedSchema(documentName, source))
                ?: error("schema did not parse: $documentName")
        }
        return Universe.build(
            registryInputs = parsed,
            indexInputs = parsed.map { ParsedSchema("file:///${it.documentName}", it.file, it.sourceMap) },
        )
    }

    fun universeOf(documentName: String, source: String): Universe = universeOf(documentName to source)

    /**
     * The strings of the array [field], which must be present, so that an assertion of an empty list also asserts
     * the field.
     */
    fun Json.Obj.strings(field: String): List<String> =
        this[field]!!.arrayItems().mapNotNull { it.stringOrNull() }

    /** The nodes of the top-level section [name], such as `roots`. */
    fun Json.Obj.section(name: String): List<Json.Obj> = this[name]!!.arrayItems().map { it as Json.Obj }

    /** Each node's [field] strings, keyed by the node's `qname`. */
    fun List<Json.Obj>.byQName(field: String) = associate { it["qname"]?.stringOrNull() to it.strings(field) }

    val schema = """
        root Greeting with Bar {
          greetingApp {
            greeting: String = "Hello"
            port: Port
            level: Level
          }
        }

        trait Bar

        extension foo for Bar {
          foo {
            enabled: Bool = true
          }
        }

        record Dep {
          name: String
        }

        type Level = Low | High
        record Low { n: Int }
        record High { n: Int }

        type Port = Int where it in 1..65535
    """.trimIndent()

    val universe = universeOf("greet.xdls", schema)

    test("catalog JSON resolves roots, extensions, traits, records, unions, refinements + relationships") {
        val expected = """
            {
              "format": 3,
              "roots": [
                {
                  "name": "greetingApp",
                  "qname": "Greeting",
                  "closed": false,
                  "traits": [
                    "Bar"
                  ],
                  "applicableExtensions": [
                    "foo"
                  ],
                  "properties": [
                    {
                      "name": "greeting",
                      "type": "String",
                      "optional": false,
                      "hasDefault": true
                    },
                    {
                      "name": "port",
                      "type": "Port",
                      "optional": false,
                      "hasDefault": false
                    },
                    {
                      "name": "level",
                      "type": "Level",
                      "optional": false,
                      "hasDefault": false
                    }
                  ]
                }
              ],
              "extensions": [
                {
                  "name": "foo",
                  "qname": "foo",
                  "closed": false,
                  "targetTraits": [
                    "Bar"
                  ],
                  "bodyTraits": [],
                  "declaredIn": "greet.xdls",
                  "appliesTo": [
                    "Greeting"
                  ],
                  "applicableExtensions": [],
                  "properties": [
                    {
                      "name": "enabled",
                      "type": "Bool",
                      "optional": false,
                      "hasDefault": true
                    }
                  ]
                }
              ],
              "traits": [
                {
                  "name": "Bar",
                  "qname": "Bar",
                  "closed": false,
                  "properties": []
                }
              ],
              "records": [
                {
                  "name": "Dep",
                  "qname": "Dep",
                  "closed": false,
                  "traits": [],
                  "applicableExtensions": [],
                  "properties": [
                    {
                      "name": "name",
                      "type": "String",
                      "optional": false,
                      "hasDefault": false
                    }
                  ]
                },
                {
                  "name": "High",
                  "qname": "High",
                  "closed": false,
                  "traits": [],
                  "applicableExtensions": [],
                  "properties": [
                    {
                      "name": "n",
                      "type": "Int",
                      "optional": false,
                      "hasDefault": false
                    }
                  ]
                },
                {
                  "name": "Low",
                  "qname": "Low",
                  "closed": false,
                  "traits": [],
                  "applicableExtensions": [],
                  "properties": [
                    {
                      "name": "n",
                      "type": "Int",
                      "optional": false,
                      "hasDefault": false
                    }
                  ]
                }
              ],
              "unions": [
                {
                  "name": "Level",
                  "qname": "Level",
                  "branches": [
                    "Low",
                    "High"
                  ]
                }
              ],
              "refinements": [
                {
                  "name": "Port",
                  "qname": "Port",
                  "base": "Int",
                  "predicate": "in 1..65535"
                }
              ]
            }
        """.trimIndent() + "\n"

        CatalogJson.serialize(universe) shouldBe expected
    }

    test("an alias no property references is still catalogued") {
        // An alias that no property names, which the catalog lists resolved, as it lists every declared alias
        // (`SchemaAliases.of`).
        val declaredOnly = universeOf(
            "greet.xdls",
            """
                root Greeting {
                  greetingApp {
                    greeting: String = "Hello"
                  }
                }

                type Unused = Alpha | Beta
                record Alpha { a: Int }
                record Beta { b: Int }

                type UnusedPort = Int where it in 1..65535
            """.trimIndent(),
        )

        val json = CatalogJson.serialize(declaredOnly)

        json shouldContain "\"name\": \"Unused\""
        json shouldContain "\"Alpha\""
        json shouldContain "\"Beta\""
        json shouldContain "\"name\": \"UnusedPort\""
        json shouldContain "\"predicate\": \"in 1..65535\""
    }

    test("a transparent alias gets no catalog entry") {
        // `Small` resolves to `Int`, which keeps no trace of the alias (see `SchemaAliases`).
        val transparent = universeOf(
            "small.xdls",
            """
                root Greeting {
                  greetingApp {
                    size: Small
                  }
                }

                type Small = Int
            """.trimIndent(),
        )

        val json = CatalogJson.serialize(transparent)

        json shouldContain "\"unions\": []"
        json shouldContain "\"refinements\": []"
        json shouldContain "\"type\": \"Int\""
    }

    test("closed declarations are catalogued as closed, open ones as open") {
        val mixed = universeOf(
            "closed.xdls",
            """
                closed trait Sealed
                trait Open

                closed root Shut with Sealed {
                  shut {
                    a: Int
                  }
                }

                root Ajar with Open {
                  ajar {
                    b: Int
                  }
                }

                closed record Locked { c: Int }
                record Unlocked { d: Int }

                closed extension Fixed for Open {
                  fixed {
                    e: Int
                  }
                }
            """.trimIndent(),
        )

        val json = CatalogJson.serialize(mixed)

        // The name and the `closed` flag of each declaration node. Only a declaration node has a `qname`, so the
        // pattern matches no property.
        val closedByName = Regex("""[{]\s*"name": "([^"]+)",\s*"qname": "[^"]+",\s*"closed": (true|false)""")
            .findAll(json)
            .associate { it.groupValues[1] to it.groupValues[2].toBoolean() }

        closedByName shouldBe mapOf(
            "ajar" to false,   // root Ajar
            "shut" to true,    // closed root Shut
            "fixed" to true,   // closed extension Fixed
            "Open" to false,   // trait Open
            "Sealed" to true,  // closed trait Sealed
            "Locked" to true,  // closed record Locked
            "Unlocked" to false, // record Unlocked
        )
    }

    test("appliesTo tells a root, a record and an extension of one simple name apart") {
        // `a.Host`, a root, and `b.Host`, a record, have one simple name, and their entries of `appliesTo` differ only
        // in their qnames (see `CatalogJson`). The node of an extension also lists the extensions applicable to its
        // body.
        val mixed = universeOf(
            "a.xdls" to """
                package a

                trait Anchor

                root Host with Anchor {
                  host {
                    lib: Library
                  }
                }

                record Library {
                  group: String
                }

                extension Base for Anchor {
                  base {
                    v: Int
                  }
                }

                extension Multi for Host & Library & Base {
                  multi {
                    m: Int
                  }
                }
            """.trimIndent(),
            "b.xdls" to """
                package b

                record Host {
                  x: Int
                }

                extension Twin for a.Host & Host {
                  twin {
                    t: Int
                  }
                }
            """.trimIndent(),
        )

        val root = Json.parse(CatalogJson.serialize(mixed)) as Json.Obj

        val extensions = root.section("extensions")
        extensions.map { it["qname"]?.stringOrNull() } shouldBe listOf("a.Base", "a.Multi", "b.Twin")
        // `name` is the block name, and the relationship arrays hold qnames.
        extensions.map { it["name"]?.stringOrNull() } shouldBe listOf("base", "multi", "twin")
        extensions.byQName("appliesTo") shouldBe mapOf(
            "a.Base" to listOf("a.Host"),                           // via the trait it targets
            "a.Multi" to listOf("a.Base", "a.Host", "a.Library"),   // one target of each kind
            "b.Twin" to listOf("a.Host", "b.Host"),                 // a root and a record, one simple name
        )
        // Only the `for` clause of `Multi` names the body of another extension, `Base`.
        extensions.byQName("applicableExtensions") shouldBe mapOf(
            "a.Base" to listOf("a.Multi"),
            "a.Multi" to emptyList(),
            "b.Twin" to emptyList(),
        )

        // The root lists the three extensions whose `appliesTo` names it.
        val host = root.section("roots").single()
        host.strings("applicableExtensions") shouldBe listOf("a.Base", "a.Multi", "b.Twin")
    }

    test("appliesTo tells two same-kind targets in different packages apart") {
        // `a.Dep` and `b.Dep`, two records of one simple name in two packages, both carry the targeted trait. Their two
        // entries differ only in the qname, spelled as the `qname` of each `records` node.
        val crossPackage = universeOf(
            "a.xdls" to """
                package a

                trait H

                record Dep with H {
                  x: Int
                }

                extension Audit for H {
                  audit {
                    n: Int
                  }
                }
            """.trimIndent(),
            "b.xdls" to """
                package b

                import a

                record Dep with H {
                  y: Int
                }
            """.trimIndent(),
        )

        val root = Json.parse(CatalogJson.serialize(crossPackage)) as Json.Obj

        val audit = root.section("extensions").single()
        audit["qname"]?.stringOrNull() shouldBe "a.Audit"
        audit.strings("appliesTo") shouldBe listOf("a.Dep", "b.Dep")

        // Each entry is the `qname` of one `records` node, and the record of package `b` names the trait of
        // package `a` by its qname.
        val records = root.section("records")
        records.map { it["qname"]?.stringOrNull() } shouldBe listOf("a.Dep", "b.Dep")
        records.map { it.strings("traits") } shouldBe listOf(listOf("a.H"), listOf("a.H"))
    }

    // Two packages that each declare `Hooked` and `Dep`, with relationships across the package boundary. A simple
    // name in a relationship array would name two declarations here.
    val crossPackage = universeOf(
        "lib.xdls" to """
            package lib

            trait Hooked
            trait Audited

            record Dep with Hooked {
              name: String
            }

            extension Audit with Audited for Hooked {
              audit {
                n: Int
              }
            }
        """.trimIndent(),
        "app.xdls" to """
            package app

            import lib

            trait Hooked

            root Service with lib.Hooked {
              service {
                dep: lib.Dep
              }
            }

            record Dep with Hooked {
              name: String
            }

            extension Extra for Audit {
              extra {
                w: Int
              }
            }
        """.trimIndent(),
    )

    test("a cross-package trait, target trait and applicable extension are dotted qnames") {
        // See `CatalogJson`. Each relationship array here but `bodyTraits` crosses the package boundary or names one
        // of two declarations of one simple name.
        val root = Json.parse(CatalogJson.serialize(crossPackage)) as Json.Obj

        val service = root.section("roots").single()
        service["name"]?.stringOrNull() shouldBe "service"
        service["qname"]?.stringOrNull() shouldBe "app.Service"
        service.strings("traits") shouldBe listOf("lib.Hooked")
        service.strings("applicableExtensions") shouldBe listOf("lib.Audit")

        root.section("records").byQName("traits") shouldBe mapOf(
            "app.Dep" to listOf("app.Hooked"),  // `with Hooked` in package app
            "lib.Dep" to listOf("lib.Hooked"),  // the same source text in package lib
        )

        val extensions = root.section("extensions")
        extensions.map { it["qname"]?.stringOrNull() } shouldBe listOf("app.Extra", "lib.Audit")
        extensions.byQName("targetTraits") shouldBe mapOf(
            "app.Extra" to emptyList(),          // a direct target, with no trait
            "lib.Audit" to listOf("lib.Hooked"),
        )
        extensions.byQName("bodyTraits") shouldBe mapOf(
            "app.Extra" to emptyList(),
            "lib.Audit" to listOf("lib.Audited"),
        )
        extensions.byQName("appliesTo") shouldBe mapOf(
            "app.Extra" to listOf("lib.Audit"),                 // a direct target, an extension
            "lib.Audit" to listOf("app.Service", "lib.Dep"),    // the two carriers of `lib.Hooked`
        )
        extensions.byQName("applicableExtensions") shouldBe mapOf(
            "app.Extra" to emptyList(),
            "lib.Audit" to listOf("app.Extra"),
        )
    }

    test("every relationship entry addresses a node the catalog carries") {
        // Each entry of each relationship array is the `qname` of a node of the catalog, in the section of its kind.
        // The fixture has simple names in two packages, where a simple name would not address one node.
        val root = Json.parse(CatalogJson.serialize(crossPackage)) as Json.Obj
        fun qnamesIn(vararg sections: String) =
            sections.flatMap { root.section(it) }.mapNotNull { it["qname"]?.stringOrNull() }.toSet()

        val scopes = qnamesIn("roots", "records", "extensions")
        val extensions = qnamesIn("extensions")
        val traits = qnamesIn("traits")
        // The sections hold declarations of one simple name in two packages.
        scopes shouldBe setOf("app.Service", "app.Dep", "lib.Dep", "app.Extra", "lib.Audit")
        traits shouldBe setOf("app.Hooked", "lib.Audited", "lib.Hooked")

        val nodes = root.section("roots") + root.section("records") + root.section("extensions")
        // Unlike `strings`, it accepts a missing field, since not every kind carries every relationship array.
        fun swept(field: String) = nodes.flatMap { it[field]?.arrayItems().orEmpty().mapNotNull(Json::stringOrNull) }

        // Each array has an entry in some node, so that each check of a subset below checks an entry. Other tests
        // of this class assert the values of each node.
        val fields = listOf("appliesTo", "applicableExtensions", "traits", "targetTraits", "bodyTraits")
        fields.filter { swept(it).isEmpty() } shouldBe emptyList()

        (swept("appliesTo").toSet() - scopes) shouldBe emptySet<String>()
        (swept("applicableExtensions").toSet() - extensions) shouldBe emptySet<String>()
        (swept("traits").toSet() - traits) shouldBe emptySet<String>()
        (swept("targetTraits").toSet() - traits) shouldBe emptySet<String>()
        (swept("bodyTraits").toSet() - traits) shouldBe emptySet<String>()
    }

    test("two roots declaring one block name are both catalogued") {
        // Two roots of one block name are two nodes with two `qname`s, and the `appliesTo` entry of an extension that
        // targets one of them addresses its node.
        val universe = universeOf(
            "a.xdls" to """
                package a
                root App { app { fromA: Int? } }
                extension Direct for App { direct { } }
            """.trimIndent(),
            "b.xdls" to """
                package b
                root App { app { fromB: Int? } }
            """.trimIndent(),
        )
        val root = Json.parse(CatalogJson.serialize(universe)) as Json.Obj
        val roots = root.section("roots")
        roots.map { it["qname"]?.stringOrNull() } shouldBe listOf("a.App", "b.App")
        roots.map { it["name"]?.stringOrNull() } shouldBe listOf("app", "app")
        roots.byQName("applicableExtensions") shouldBe mapOf(
            "a.App" to listOf("a.Direct"),
            "b.App" to emptyList(),
        )
        root.section("extensions").byQName("appliesTo") shouldBe mapOf("a.Direct" to listOf("a.App"))
    }

    test("a record lists the extensions applicable to it") {
        // The body of a record is an extensible scope, as the body of a root is (see `CatalogJson`).
        val root = Json.parse(CatalogJson.serialize(crossPackage)) as Json.Obj

        // `lib.Dep with Hooked` carries `lib.Hooked`, which `lib.Audit` targets, and `app.Dep with Hooked`
        // carries `app.Hooked`, which nothing targets. The two records have the same text in two packages.
        root.section("records").byQName("applicableExtensions") shouldBe mapOf(
            "app.Dep" to emptyList(),
            "lib.Dep" to listOf("lib.Audit"),
        )
    }

    test("a self-targeting extension is its own appliesTo and its own applicableExtensions") {
        // An extension that names itself as its target (`docs/specs/extension-targets.md` §2.4), which the catalog
        // reports as any other direct target.
        val universe = universeOf(
            "self.xdls",
            """
                root T {
                  t {
                  }
                }

                extension E for E {
                  e {
                  }
                }
            """.trimIndent(),
        )
        val root = Json.parse(CatalogJson.serialize(universe)) as Json.Obj
        val ext = root.section("extensions").single()
        ext["qname"]?.stringOrNull() shouldBe "E"
        ext["name"]?.stringOrNull() shouldBe "e"      // the block name
        ext.strings("appliesTo") shouldBe listOf("E")
        ext.strings("applicableExtensions") shouldBe listOf("E")
        // `for E` names only the extension, and nothing applies to the root.
        val rootNode = root.section("roots").single()
        rootNode.strings("applicableExtensions") shouldBe emptyList()
    }

    test("catalog serialization is deterministic (registry is effectively immutable)") {
        // The alias sections take their order from the sort in `SchemaAliases.of`.
        CatalogJson.serialize(universe) shouldBe CatalogJson.serialize(universe)
    }
})
