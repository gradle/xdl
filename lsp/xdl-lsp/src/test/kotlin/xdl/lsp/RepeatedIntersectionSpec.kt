package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import xdl.defaults.PresetTable
import xdl.lsp.support.crossFileFixture
import xdl.lsp.support.offsetOf
import xdl.lsp.support.targetAt

/**
 * A compound rule head that names one trait twice, which names nothing in the editor as in `:xdl-defaults`
 * ([RuleHeads.ruleHeadCompoundTraits], `docs/specs/defaults-as-typed-data.md` §3.1). Its body completes nothing, and
 * its head is not a reference origin. A repeat is of a declaration and not of a spelling, so it is written in the
 * configuration as `Dup & Dup` and as `Dup & a.Dup`.
 */
class RepeatedIntersectionSpec : FunSpec({

    val aUri = "file:///a.xdls"
    val configUri = "file:///settings.gradle.xdl"

    val aSchema = """
        package a

        trait Dup { da: Bool? }

        trait Named { dn: Bool? }

        root Host {
          host {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    /** One rule for each shape of head. */
    val config = """
        host {
          defaults [
            Dup & Named { }
            Dup & Dup { }
            Dup & a.Dup { }
          ]
        }
    """.trimIndent() + "\n"

    val fx = crossFileFixture(aUri to aSchema, configUri to config)

    test("a repeated component's rule body completes nothing") {
        fun itemsInBodyAfter(head: String): List<String> {
            val open = config.indexOf("{", config.offsetOf(head)) + 1
            val ctx = CompletionContext.probe(config, open)
            return Completions.computeFor(ctx, fx.registry, fx.index, PresetTable.EMPTY).map { it.label }
        }

        // Every body is empty. The control offers the properties of both components, so the two empty lists come
        // from the repeat and not from the compound head.
        itemsInBodyAfter("Dup & Named") shouldBe listOf("da", "dn")
        itemsInBodyAfter("Dup & Dup") shouldBe emptyList()
        itemsInBodyAfter("Dup & a.Dup") shouldBe emptyList()
    }

    test("a repeated component's rule head is no reference origin") {
        fun targetAtHead(head: String): RefTarget? = fx.targetAt(configUri, config.offsetOf(head), cached = false)

        // An intersection of two traits keys a `ScopeKey.Trait`, and is an origin.
        targetAtHead("Dup & Named").shouldNotBeNull()
        // A repeat keys nothing, in either spelling.
        targetAtHead("Dup & Dup") shouldBe null
        targetAtHead("Dup & a.Dup") shouldBe null
    }

    test("an ambiguous written component excludes nothing from the continuation") {
        // The continuation after `&` leaves out the trait that each written component names
        // (`docs/specs/defaults-as-typed-data.md` §3.1). Two packages declare `Dup`, so the bare `Dup` names no
        // trait.
        val two = crossFileFixture(aUri to aSchema, "file:///b.xdls" to "package b\n\ntrait Dup { db: Bool? }\n")
        fun continuation(row: String): List<String> {
            val text = "host {\n  defaults [\n    $row\n  ]\n}\n"
            val cursor = text.indexOf('|')
            val ctx = CompletionContext.probe(text.removeRange(cursor, cursor + 1), cursor)
            return Completions.computeFor(ctx, two.registry, two.index, PresetTable.EMPTY).map { it.label }
        }

        continuation("Dup & a.|") shouldBe listOf("Dup", "Named")
        // The control, where the qualified spelling names one trait.
        continuation("a.Dup & a.|") shouldBe listOf("Named")
        continuation("a.Dup & b.|") shouldBe listOf("Dup")
    }
})
