package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import xdl.eval.DefaultsEnvironment
import xdl.eval.QName
import xdl.lsp.support.crossFileFixture
import xdl.lsp.support.offsetOf
import xdl.lsp.support.prepareRenameAt
import xdl.lsp.support.referencesAt
import xdl.lsp.support.rangeOf

/**
 * Hover, goto, find-references and rename at a qualified rule head, which resolves by its qualified name as
 * `:xdl-defaults` resolves it (`docs/specs/defaults-as-typed-data.md` §3.1). Hover covers the whole head, and
 * find-references and rename its last segment ([AstWalk.collectRuleHeadLocations]).
 *
 * The schemas declare `Dup` and `Rec` in two packages, so that a bare head is ambiguous and only a qualified head
 * resolves.
 */
class QualifiedHeadNavigationSpec : FunSpec({

    val aUri = "file:///a.xdls"
    val bUri = "file:///b.xdls"
    val configUri = "file:///settings.gradle.xdl"

    val aSchema = """
        package a

        trait Dup { da: Bool? }

        trait Solo { ds: Bool? }

        record Rec { av: Int? }

        root Ta with Dup { ta { name: String } }

        root Tc with Solo { tc { name: String } }

        root Host {
          host {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    val bSchema = """
        package b

        trait Dup { db: Bool? }

        record Rec { bv: Int? }

        root Tb with Dup { tb { name: String } }
    """.trimIndent() + "\n"

    val config = """
        host {
          defaults [
            a.Dup { da true }
            b.Rec { bv 2 }
            Solo { ds true }
          ]
        }
    """.trimIndent() + "\n"

    val fx = crossFileFixture(aUri to aSchema, bUri to bSchema, configUri to config)

    val parsedConfig = fx.xdlDocs.single()

    val slots = RuleSlots.of(parsedConfig.file, fx.registry, parsedConfig.descriptorRole)

    fun ruleHeadRefs(pkg: String): List<Location> =
        AstWalk.collectRuleHeadLocations(ConfigRefQuery.Decl(QName(listOf(pkg, "Dup")), DeclKind.Trait), fx.xdlDocs) {
            fx.registry
        }

    test("a qualified head resolves absolutely where the bare name would be ambiguous") {
        RuleHeads.ruleHeadMatchesFor("Dup", fx.registry).size shouldBe 2
        RuleHeads.resolveRuleHeadIdent("Dup", compound = false, fx.registry) shouldBe null

        for (q in listOf("a.Dup", "b.Dup")) {
            RuleHeads.resolveRuleHeadIdent(q, compound = false, fx.registry)
                .shouldBeInstanceOf<RuleHeads.RuleHeadMatch.Trt>().t.qname.toString() shouldBe q
        }
    }

    test("a qualified head that names nothing resolves to nothing rather than widening") {
        RuleHeads.ruleHeadMatchesFor("nosuch.Dup", fx.registry) shouldBe emptySet()
        // The package `b` and the root `Ta` exist, but `b` declares no `Ta`.
        RuleHeads.ruleHeadMatchesFor("b.Ta", fx.registry) shouldBe emptySet()
    }

    test("the head element carries the dotted text and the LAST segment's range, from anywhere in the head") {
        val expected = NamedElement.RuleHeadName("a.Dup", config.rangeOf("a.Dup", "Dup"), RuleSlot.Ambient, compound = false)
        val start = config.offsetOf("a.Dup")
        for (offset in start until start + "a.Dup".length) {
            NamedElementFinder.find(parsedConfig.file, offset, parsedConfig.sourceMap, slots) shouldBe expected
        }
    }

    test("find-references on a qualified head reports the last segment only") {
        ruleHeadRefs("a") shouldBe listOf(Location(configUri, config.rangeOf("a.Dup", "Dup")))
        // `b.Dup`, which the configuration does not name.
        ruleHeadRefs("b") shouldBe emptyList()
    }

    test("the live lane reads a rule head in its slot's reading, a trait head included") {
        // On the live path, a rule head is a `NamedElement.RuleHeadName`, which hover and goto read through its slot.
        // `CursorTarget.xdlHit` gives it no hit. The functions of a rule head, which run before it, give the hit.
        val element = NamedElementFinder.find(parsedConfig.file, config.offsetOf("a.Dup"), parsedConfig.sourceMap, slots)!!

        HoverProvider.compute(element, fx.registry, fx.index)!!.contents.right.value shouldContain "**a.Dup**"
        DefinitionProvider.compute(element, fx.registry, fx.index) shouldBe Location(aUri, aSchema.rangeOf("trait Dup", "Dup"))
        CursorTarget.xdlHit(element, fx.registry, fx.index) shouldBe null
    }

    test("goto on a qualified record head lands on that package's declaration") {
        val element = NamedElementFinder.find(parsedConfig.file, config.offsetOf("b.Rec"), parsedConfig.sourceMap, slots)!!

        DefinitionProvider.compute(element, fx.registry, fx.index) shouldBe
            Location(bUri, Range(Position(4, 7), Position(4, 10)))
    }

    test("a trait-headed rule's property resolves on the live path, both spellings") {
        // With no cached tree, the live path resolves a property of a rule headed by a trait through a carrier of the
        // trait (`carrierOf` in `OwnerResolver.kt`).
        fun liveHover(needle: String): String {
            val element = NamedElementFinder.find(parsedConfig.file, config.offsetOf(needle), parsedConfig.sourceMap, slots)
                ?: error("no element at '$needle'")
            element.shouldBeInstanceOf<NamedElement.PropertyName>()
            return HoverProvider.compute(element, fx.registry, fx.index)?.contents?.right?.value
                ?: error("no hover at '$needle'")
        }

        // `a.Dup` is one of the two traits named `Dup`, and `Ta` carries it.
        liveHover("da true").let { it shouldContain "da"; it shouldContain "Bool" }

        // The bare `Solo` is declared once, and `Tc` carries it.
        liveHover("ds true").let { it shouldContain "ds"; it shouldContain "Bool" }
    }

    test("a bare rule head naming a shared root block name resolves no owner, not an extension of that block name") {
        // `app` is a block name of two roots, which a bare rule head reads as ambiguous
        // (`docs/specs/root-block-names.md` §6.1). The extension `AppExt` has the same block name.
        val shared = crossFileFixture(
            "file:///sa.xdls" to """
                package sa
                trait Solo { s: Bool? }
                root App { app { v: Int? } }
                root Host { host { defaults: [default]? } }
                extension AppExt for Solo { app { x: Int? } }
            """.trimIndent() + "\n",
            "file:///sb.xdls" to "package sb\nroot App { app { w: Int? } }\n",
            "file:///shared.gradle.xdl" to "host {\n  defaults [\n    app { x 1 }\n  ]\n}\n",
        )
        val doc = shared.xdlDocs.single()
        val text = "host {\n  defaults [\n    app { x 1 }\n  ]\n}\n"
        val sharedSlots = RuleSlots.of(doc.file, shared.registry, doc.descriptorRole)
        val element = NamedElementFinder.find(doc.file, text.indexOf("x 1"), doc.sourceMap, sharedSlots)!!
        element.shouldBeInstanceOf<NamedElement.PropertyName>()

        HoverProvider.compute(element, shared.registry, shared.index) shouldBe null
        DefinitionProvider.compute(element, shared.registry, shared.index) shouldBe null
    }

    context("a rule head read off the cached tree") {
        // Heads of two components, read off the cached tree through `EffectiveValueFinder`. Hover and goto at a
        // component name that component, as a rename started there does.
        val caUri = "file:///ca.xdls"
        val cbUri = "file:///cb.xdls"
        val cUri = "file:///compound.gradle.xdl"
        val caSchema = """
            package a

            trait Dup { da: Bool? }

            trait Named { dn: Bool? }

            root Both with Dup & b.Dup { both { name: String } }

            root Tn with Dup & Named { tn { name: String } }

            root JavaLibrary { javaLib { name: String? } }

            root Host {
              host {
                defaults: [default]?
              }
            }
        """.trimIndent() + "\n"
        val cbSchema = """
            package b

            trait Dup { db: Bool? }
        """.trimIndent() + "\n"
        val cConfig = """
            host {
              defaults [
                a.Dup & b.Dup { da true }
                a.Dup & Named { dn true }
                Named & a.Dup { }
                a.JavaLibrary { name "x" }
              ]
            }
        """.trimIndent() + "\n"
        val cfx = crossFileFixture(caUri to caSchema, cbUri to cbSchema, cUri to cConfig)
        val cDoc = cfx.xdlDocs.single()
        val cSlots = RuleSlots.of(cDoc.file, cfx.registry, cDoc.descriptorRole)
        val definition = cfx.effectiveDefinitions.getValue(cUri)

        fun found(offset: Int): FoundNode? = EffectiveValueFinder.find(definition, offset)

        fun hoverAt(offset: Int) = found(offset)?.let {
            EffectiveValueHover.compute(it, cDoc.sourceMap, cfx.index, DefaultsEnvironment.EMPTY, cfx.registry)
        }

        fun gotoAt(offset: Int) = found(offset)?.let { EffectiveValueDefinition.compute(it, cfx.index) }

        val aDup = Location(caUri, caSchema.rangeOf("trait Dup", "Dup"))
        val bDup = Location(cbUri, cbSchema.rangeOf("trait Dup", "Dup"))
        val named = Location(caUri, caSchema.rangeOf("trait Named", "Named"))

        /**
         * A component of the head [row], as [written], with its declaration [decl] and its [qname]. [other] is the
         * qname of the other component of [row].
         */
        data class Component(val row: String, val written: String, val decl: Location, val qname: String, val other: String)

        val components = listOf(
            Component("a.Dup & b.Dup", "a.Dup", aDup, "a.Dup", "b.Dup"),
            Component("a.Dup & b.Dup", "b.Dup", bDup, "b.Dup", "a.Dup"),
            Component("a.Dup & Named", "a.Dup", aDup, "a.Dup", "a.Named"),
            Component("a.Dup & Named", "Named", named, "a.Named", "a.Dup"),
        )

        /** The range of the last segment of [c], found by offset, since its text also matches the other `Dup`. */
        fun lastSegmentOf(c: Component): Range {
            val end = cConfig.offsetOf(c.row, c.written) + c.written.length
            return Positions.rangeFor(end - c.written.substringAfterLast('.').length, end, cDoc.sourceMap)
        }

        for (c in components) {
            test("'${c.written}' in '${c.row}' hovers and navigates as itself, over its last segment") {
                val start = cConfig.offsetOf(c.row, c.written)
                // Each offset of the component, its package qualifier included.
                for (offset in start until start + c.written.length) {
                    val hover = hoverAt(offset) ?: error("no hover at $offset in '${c.written}'")
                    hover.range shouldBe lastSegmentOf(c)
                    hover.contents.right.value shouldContain "**${c.qname}**"
                    hover.contents.right.value.contains("**${c.other}**") shouldBe false
                    gotoAt(offset) shouldBe c.decl
                }
                // A rename prepared there has the range of the hover.
                cfx.prepareRenameAt(cUri, start)!!.cursorRange shouldBe lastSegmentOf(c)
            }
        }

        test("a cursor between components answers nothing, cached or live") {
            for (row in listOf("a.Dup & b.Dup", "a.Dup & Named")) {
                val amp = cConfig.offsetOf(row, " & ")
                for (offset in amp until amp + 3) {
                    found(offset) shouldBe null
                    NamedElementFinder.find(cDoc.file, offset, cDoc.sourceMap, cSlots) shouldBe null
                }
            }
        }

        test("the live element is the component under the cursor too, over its last segment") {
            for (c in components) {
                val start = cConfig.offsetOf(c.row, c.written)
                for (offset in start until start + c.written.length) {
                    NamedElementFinder.find(cDoc.file, offset, cDoc.sourceMap, cSlots) shouldBe
                        NamedElement.RuleHeadName(c.written, lastSegmentOf(c), RuleSlot.Ambient, compound = true)
                }
            }
        }

        test("the two spellings of one intersection find each other") {
            // `a.Dup & Named` and `Named & a.Dup` are one rule key (`docs/specs/root-block-names.md` §7). The head
            // `a.Dup & b.Dup` shares a member with them, and stands for another intersection.
            fun heads(row: String): List<Location> {
                val first = row.substringBefore(" & ")
                val second = row.substringAfter(" & ")
                return listOf(first, second).map { c ->
                    val end = cConfig.offsetOf(row, c) + c.length
                    Location(cUri, Positions.rangeFor(end - c.substringAfterLast('.').length, end, cDoc.sourceMap))
                }
            }
            val expected = (heads("a.Dup & Named") + heads("Named & a.Dup")).toSet()

            cfx.referencesAt(cUri, cConfig.offsetOf("a.Dup & Named")).toSet() shouldBe expected
            cfx.referencesAt(cUri, cConfig.offsetOf("Named & a.Dup")).toSet() shouldBe expected
        }

        test("a solo qualified head hovers over the range prepareRename reports") {
            val start = cConfig.offsetOf("a.JavaLibrary")
            val lastSegment = cConfig.rangeOf("a.JavaLibrary", "JavaLibrary")
            for (offset in start until start + "a.JavaLibrary".length) {
                val hover = hoverAt(offset) ?: error("no hover at $offset")
                hover.range shouldBe lastSegment
                hover.contents.right.value shouldContain "**a.JavaLibrary**"
                gotoAt(offset) shouldBe Location(caUri, caSchema.rangeOf("root JavaLibrary", "JavaLibrary"))
            }
            cfx.prepareRenameAt(cUri, start)!!.cursorRange shouldBe lastSegment
        }
    }

    test("a qualified head hovers as the declaration it names, not its same-named sibling") {
        val element = NamedElementFinder.find(parsedConfig.file, config.offsetOf("b.Rec"), parsedConfig.sourceMap, slots)!!

        val hover = HoverProvider.compute(element, fx.registry, fx.index)!!.contents.right.value

        hover shouldContain "b.Rec"
        hover.contains("a.Rec") shouldBe false
    }
})
