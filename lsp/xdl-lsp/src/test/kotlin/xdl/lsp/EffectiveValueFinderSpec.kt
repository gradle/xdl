package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.CompositionElement
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectivePoison
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveProperty
import xdl.eval.ElementProvenance
import xdl.eval.Evaluator
import xdl.eval.PoisonContributor
import xdl.eval.PoisonedMapEntry
import xdl.eval.PrimitiveValue
import xdl.eval.Provenance
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ScopeKey
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildRegistry
import xdl.lsp.support.crossFileFixture

/**
 * The node of an effective tree under a cursor of the configuration, by [EffectiveValueFinder]. Its tests check the
 * config-origin rule of `docs/specs/effective-view.md` §8.2 on a ghost and on an element that a rule contributed,
 * whose offsets are in another document.
 */
class EffectiveValueFinderSpec : FunSpec({

    fun definitionOf(): xdl.eval.EffectiveDefinition {
        val registry = buildRegistry(listOf(LspDoc("file:///s.xdls", "root T {\n  t {\n    name: String\n  }\n}\n")))
        // With the padding, the record spans offset 150, inside the ghost's range in the first test. Without it, the
        // finder rejects that cursor at the record's range, before it reaches the ghost.
        val config = "t {\n  name \"x\"\n" + " ".repeat(190) + "\n}\n"
        val parsed = DataParser.parse("file:///app.xdl", config)
        check(parsed is DataParseResult.Valid)
        return Evaluator.evaluate(registry, parsed.file, parsed.sourceMap).definition!!
    }

    test("a ghost's foreign-document value range is never matched by a config cursor") {
        val def = definitionOf()
        val strType = def.record.properties.first { it.name == "name" }.type
        // A ghost whose value spans offsets 100 to 199 in the defaults document. In the configuration, offset 150 is in
        // the padding, inside no written property.
        val ghost = EffectiveProperty(
            name = "version",
            type = strType,
            value = EffectivePrimitive(PrimitiveValue.Str("9.9"), strType, 100, 200),
            provenance = Provenance.UserDefault(ScopeKey.Root("t"), "file:///defaults.xdl", 100, 200, "settings"),
            nameLoc = -1,
            nameEndLoc = -1,
        )
        val doctored = def.copy(record = def.record.copy(properties = def.record.properties + ghost))

        EffectiveValueFinder.find(doctored, 150).shouldBeNull()
    }

    test("a real config property is still found alongside an injected ghost") {
        val def = definitionOf()
        val strType = def.record.properties.first { it.name == "name" }.type
        val ghost = EffectiveProperty(
            name = "version",
            type = strType,
            value = EffectivePrimitive(PrimitiveValue.Str("9.9"), strType, 100, 200),
            provenance = Provenance.UserDefault(ScopeKey.Root("t"), "file:///defaults.xdl", 100, 200, "settings"),
            nameLoc = -1,
            nameEndLoc = -1,
        )
        val doctored = def.copy(record = def.record.copy(properties = def.record.properties + ghost))
        // Offset 7 is inside the written `name`.
        EffectiveValueFinder.find(doctored, 7).shouldBeInstanceOf<FoundNode.Property>()
    }

    context("composition FoundNodes") {
        val composableSchema = """
            package demo
            root Cfg {
              cfg {
                tags: [String]?
                versions: [String: String]?
              }
            }
            root Host {
              host {
                defaults: [default]?
              }
            }
        """.trimIndent() + "\n"

        val hostDoc = """
            host {
              defaults [
                cfg { tags { append ["from-settings"] } }
                cfg { versions { put [a: "from-settings-a"] } }
              ]
            }
        """.trimIndent() + "\n"

        val config = """
            cfg {
              tags { append ["from-config"] }
              versions { put [b: "from-config-b"] }
            }
        """.trimIndent() + "\n"

        fun composedDefinition() =
            crossFileFixture(
                "file:///s.xdls" to composableSchema,
                "file:///host.xdl" to hostDoc,
                "file:///app.xdl" to config,
                withDefaults = true,
            ).effectiveDefinitions.getValue("file:///app.xdl")

        test("a config-origin composed list element resolves to CompositionElement") {
            val def = composedDefinition()
            val cursor = config.indexOf("\"from-config\"") + 2
            val found = EffectiveValueFinder.find(def, cursor).shouldBeInstanceOf<FoundNode.CompositionElement>()
            val element = found.list.elements[found.index]
            element.provenance.origin shouldBe CompositionOrigin.Config
            (element.value as EffectivePrimitive).value shouldBe PrimitiveValue.Str("from-config")
        }

        test("a config-origin composed map entry's VALUE resolves to CompositionEntry") {
            val def = composedDefinition()
            val cursor = config.indexOf("\"from-config-b\"") + 2
            val found = EffectiveValueFinder.find(def, cursor).shouldBeInstanceOf<FoundNode.CompositionEntry>()
            found.entry.provenance?.origin shouldBe CompositionOrigin.Config
            (found.entry.value as EffectivePrimitive).value shouldBe PrimitiveValue.Str("from-config-b")
        }

        test("a config-origin composed map entry's KEY resolves to CompositionEntry (keys now descend)") {
            val def = composedDefinition()
            val cursor = config.indexOf("b:") // on the key `b`
            val found = EffectiveValueFinder.find(def, cursor).shouldBeInstanceOf<FoundNode.CompositionEntry>()
            (found.entry.key as EffectivePrimitive).value shouldBe PrimitiveValue.Str("b")
        }

        test("a composed list's opening resolves to ComposedListOpening at config's own written value") {
            val def = composedDefinition()
            val cursor = config.indexOf('{', config.indexOf("tags"))
            EffectiveValueFinder.find(def, cursor).shouldBeInstanceOf<FoundNode.ComposedListOpening>()
        }

        test("a composed map's opening resolves to ComposedMapOpening at config's own written value") {
            val def = composedDefinition()
            val cursor = config.indexOf('{', config.indexOf("versions"))
            EffectiveValueFinder.find(def, cursor).shouldBeInstanceOf<FoundNode.ComposedMapOpening>()
        }

        /**
         * The definition of the ghost tests and its `String` type, from which a test below builds a tree by hand. A
         * hand-built tree checks an arm of the finder for a shape that the evaluator does not always produce.
         */
        fun baseDefinitionWithType(): Pair<xdl.eval.EffectiveDefinition, xdl.eval.ResolvedType> {
            val def = definitionOf()
            return def to def.record.properties.first { it.name == "name" }.type
        }

        test("a foreign-origin composed list element is never classified as CompositionElement, even when the cursor numerically overlaps its range") {
            val (def, strType) = baseDefinitionWithType()
            val listType = ResolvedList(strType)
            // The name range, offsets 60 to 63, precedes the value range, offsets 70 to 119, since the finder reads a
            // property's span from `nameLoc` to `value.endLoc`. The range of the foreign element, offsets 100 to 114,
            // and that of the configuration's element, offsets 80 to 90, are both inside the value range. Only the
            // config-origin rule then leaves the foreign element out.
            val foreignValue = EffectivePrimitive(PrimitiveValue.Str("from-settings"), strType, 100, 115)
            val configValue = EffectivePrimitive(PrimitiveValue.Str("from-config"), strType, 80, 91)
            val composed = EffectiveComposedList(
                elements = listOf(
                    CompositionElement(foreignValue, ElementProvenance(CompositionOrigin.Contribution("file:///settings.gradle.xdl", "settings", 0), CompositionOp.APPEND)),
                    CompositionElement(configValue, ElementProvenance(CompositionOrigin.Config, CompositionOp.APPEND)),
                ),
                removed = emptyList(),
                type = listType,
                loc = 70,
                endLoc = 120,
            )
            val prop = EffectiveProperty("tags", listType, composed, Provenance.Composed, nameLoc = 60, nameEndLoc = 64)
            val doctored = def.copy(record = def.record.copy(properties = listOf(prop)))

            // A cursor in the foreign element's range.
            EffectiveValueFinder.find(doctored, 105).shouldBeNull()
            // A cursor in the range of the configuration's element.
            val found = EffectiveValueFinder.find(doctored, 85).shouldBeInstanceOf<FoundNode.CompositionElement>()
            found.index shouldBe 1
            found.list.elements[found.index].value shouldBe configValue
        }

        test("a PoisonedMapEntry's key with a real range resolves to PoisonEntry") {
            val (def, strType) = baseDefinitionWithType()
            val mapType = ResolvedMap(strType, strType)
            // The value range, offsets 70 to 119, follows the name range, as in the previous test.
            val poisonedKey = EffectivePrimitive(PrimitiveValue.Str("conflict"), strType, 80, 88)
            val poisonEntry = PoisonedMapEntry(
                poisonedKey,
                listOf(PoisonContributor("a = \"x\""), PoisonContributor("b = \"y\"")),
                "incomparable — neither depends on the other",
            )
            val composed = EffectiveComposedMap(entries = listOf(poisonEntry), removed = emptyList(), type = mapType, loc = 70, endLoc = 120)
            val prop = EffectiveProperty("versions", mapType, composed, Provenance.Composed, nameLoc = 60, nameEndLoc = 68)
            val doctored = def.copy(record = def.record.copy(properties = listOf(prop)))

            val found = EffectiveValueFinder.find(doctored, 84).shouldBeInstanceOf<FoundNode.PoisonEntry>()
            found.entry shouldBe poisonEntry
        }

        test("a PoisonedMapEntry with a synthesized (-1) key is unreachable") {
            val (def, strType) = baseDefinitionWithType()
            val mapType = ResolvedMap(strType, strType)
            val poisonedKey = EffectivePrimitive(PrimitiveValue.Str("conflict"), strType, -1, -1)
            val poisonEntry = PoisonedMapEntry(poisonedKey, listOf(PoisonContributor("a"), PoisonContributor("b")), "detail")
            val composed = EffectiveComposedMap(entries = listOf(poisonEntry), removed = emptyList(), type = mapType, loc = 70, endLoc = 120)
            val prop = EffectiveProperty("versions", mapType, composed, Provenance.Composed, nameLoc = 60, nameEndLoc = 68)
            val doctored = def.copy(record = def.record.copy(properties = listOf(prop)))

            // Offset 71 is inside the map's value range, offsets 70 to 119, but not at its opening at 70, and inside
            // no key range.
            EffectiveValueFinder.find(doctored, 71).shouldBeNull()
        }

        test("a per-(key,leaf) poison with a real range resolves to PoisonValue (defensive — not yet producible by the evaluator)") {
            val (def, strType) = baseDefinitionWithType()
            val poison = EffectivePoison(listOf(PoisonContributor("a"), PoisonContributor("b")), "incomparable", strType, 10, 18)
            val prop = EffectiveProperty("conflict", strType, poison, Provenance.Composed, nameLoc = 0, nameEndLoc = 8)
            val doctored = def.copy(record = def.record.copy(properties = listOf(prop)))

            val found = EffectiveValueFinder.find(doctored, 14).shouldBeInstanceOf<FoundNode.PoisonValue>()
            found.poison shouldBe poison
        }
    }
})
