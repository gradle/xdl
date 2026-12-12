package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.eval.CompositionOrigin
import xdl.eval.EffectivePrimitive
import xdl.lsp.support.crossFileFixture

/**
 * The cursor in a container property of a `[default]` rule body, which [EffectiveValueFinder] reads in the view that
 * the written descriptor projects to (`project` in `ContainerProjection.kt` of `:xdl-eval`). The dump of a golden
 * renders no range, so these tests are the check of the ranges of that view.
 *
 * Each element and entry of the view passes the config-origin rule of the finder (`docs/specs/effective-view.md`
 * §8.2). A cursor on an element or an entry of a sticky op resolves to a `FoundNode.CompositionElement` or a
 * `FoundNode.CompositionEntry`, which carries its op and its origin.
 */
class RuleBodyContainerNavigationSpec : FunSpec({

    val schema = """
        package demo
        record Dep {
          module: String
          version: String?
        }
        root Cfg {
          cfg {
            tags: [String]?
            versions: [String: String]?
            nested: [String: [String]]?
            deps: [String: Dep]?
          }
        }
        root Host {
          host {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    // The tests find each cursor by a search of this text.
    val config = """
        host {
          defaults [
            cfg { versions [groovy: "4.0"] }
            cfg { nested [groovy: ["core"]] }
            cfg { tags ["alpha"] }
            cfg { deps [groovy: { module "org.groovy:groovy" }] }
            cfg { tags { append ["core"] } }
            cfg { versions { put [scala: "3.3"] } }
          ]
        }
    """.trimIndent() + "\n"

    fun found(cursor: Int) =
        crossFileFixture("file:///s.xdls" to schema, "file:///app.xdl" to config, withDefaults = true)
            .effectiveDefinitions.getValue("file:///app.xdl")
            .let { EffectiveValueFinder.find(it, cursor) }

    fun primitiveAt(cursor: Int) = found(cursor).shouldBeInstanceOf<FoundNode.PrimitiveBody>().primitive

    test("a bare-literal map's KEY resolves") {
        primitiveAt(config.indexOf("groovy: \"4.0\"") + 2).value.toString() shouldBe "Str(v=groovy)"
    }

    test("a bare-literal map's VALUE resolves") {
        // A cursor in the value of a projected entry, whose range spans its key and its value. A range of only the key
        // would keep `findInMapEntry` from descending into the value.
        val p = primitiveAt(config.indexOf("\"4.0\"") + 2)
        p.value.toString() shouldBe "Str(v=4.0)"
        p.loc shouldBe config.indexOf("\"4.0\"")
    }

    test("a nested container inside a map value is navigable") {
        // A nested list, whose range is the range it is written at, and not the range of the enclosing key.
        primitiveAt(config.indexOf("[\"core\"]]") + 2).value.toString() shouldBe "Str(v=core)"
    }

    test("a bare-literal list's element resolves") {
        primitiveAt(config.indexOf("\"alpha\"") + 2).value.toString() shouldBe "Str(v=alpha)"
    }

    test("a [K: Record] leaf NAME resolves to its property") {
        // A leaf of a record value, which carries the range it is written at, and is not a ghost (`isGhost`).
        found(config.indexOf("module \"org.groovy") + 1)
            .shouldBeInstanceOf<FoundNode.Property>().property.name shouldBe "module"
    }

    test("a [K: Record] leaf VALUE resolves") {
        primitiveAt(config.indexOf("\"org.groovy:groovy\"") + 2).value.toString() shouldBe "Str(v=org.groovy:groovy)"
    }

    test("the rule-body property NAME of a sticky-op container still resolves") {
        found(config.indexOf("tags { append") + 1)
            .shouldBeInstanceOf<FoundNode.Property>().property.name shouldBe "tags"
    }

    test("a primitive inside a sticky list op's value is reachable through the derived view (as CompositionElement, P1 S8)") {
        // An element of an `append`, with its origin.
        val found = found(config.indexOf("append [\"core\"]") + 9).shouldBeInstanceOf<FoundNode.CompositionElement>()
        val element = found.list.elements[found.index]
        (element.value as EffectivePrimitive).value.toString() shouldBe "Str(v=core)"
        element.provenance.origin shouldBe CompositionOrigin.Config
    }

    test("a primitive inside a sticky map op's value is reachable through the derived view (as CompositionEntry, P1 S8)") {
        val entry = found(config.indexOf("\"3.3\"") + 2).shouldBeInstanceOf<FoundNode.CompositionEntry>()
        (entry.entry.value as EffectivePrimitive).value.toString() shouldBe "Str(v=3.3)"
    }

    test("an op-record map's put KEY now resolves to CompositionEntry (P1 S8 fix — see file header KDoc)") {
        val entry = found(config.indexOf("scala: \"3.3\"") + 2).shouldBeInstanceOf<FoundNode.CompositionEntry>()
        (entry.entry.key as EffectivePrimitive).value.toString() shouldBe "Str(v=scala)"
    }
})
