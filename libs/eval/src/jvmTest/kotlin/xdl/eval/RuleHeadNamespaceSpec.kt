package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The pools of rule heads of the registry, over a trait of each kind and over a block name that two roots share. See
 * [isQuotationOnly] for the rule on a quotation-only trait.
 */
class RuleHeadNamespaceSpec : FunSpec({

    val source = NamedSchema(
        "s.xdls",
        """
        package demo
        trait OnlyDefaults { defaults: [default]? }
        trait OnlyPresets { presets: [String: default]? }
        trait MixedSlots { extra: [default]?, mixedTag: String? }
        trait Marker { }
        trait Real { tag: String? }
        root Host with OnlyDefaults & OnlyPresets & MixedSlots & Marker & Real {
          host {
          }
        }
        """.trimIndent() + "\n",
    )

    fun registry(): SchemaRegistry {
        val result = SchemaRegistry.build(listOf(source))
        check(result is RegistryBuildResult.Built) { "build failed: $result" }
        return result.registry
    }

    test("knownRuleHeadNames excludes quotation-only traits and keeps every other trait") {
        val names = registry().knownRuleHeadNames()
        names.contains("OnlyDefaults") shouldBe false
        names.contains("OnlyPresets") shouldBe false
        names.contains("MixedSlots") shouldBe true
        names.contains("Marker") shouldBe true
        names.contains("Real") shouldBe true
        names.contains("host") shouldBe true
    }

    test("ruleHeadTraitsWithSimpleName drops a quotation-only trait, traitsWithSimpleName keeps it") {
        val r = registry()
        r.traitsWithSimpleName("OnlyDefaults").map { it.qname.last } shouldBe listOf("OnlyDefaults")
        r.ruleHeadTraitsWithSimpleName("OnlyDefaults") shouldBe emptyList()
        r.ruleHeadTraitsWithSimpleName("OnlyPresets") shouldBe emptyList()
        r.ruleHeadTraitsWithSimpleName("MixedSlots").map { it.qname.last } shouldBe listOf("MixedSlots")
        r.ruleHeadTraitsWithSimpleName("Marker").map { it.qname.last } shouldBe listOf("Marker")
        r.ruleHeadTraitsWithSimpleName("Real").map { it.qname.last } shouldBe listOf("Real")
    }

    test("a name is a rule head if ANY trait spelling it is not quotation-only") {
        // Two traits named `OnlyDefaults` in two packages, one of them quotation-only.
        val other = NamedSchema(
            "o.xdls",
            """
            package other
            trait OnlyDefaults { tag: String? }
            root App with OnlyDefaults {
              app {
              }
            }
            """.trimIndent() + "\n",
        )
        val built = SchemaRegistry.build(listOf(source, other))
        check(built is RegistryBuildResult.Built) { "build failed: $built" }
        val r = built.registry
        r.traitsWithSimpleName("OnlyDefaults").map { it.qname.toString() }.sorted() shouldBe
            listOf("demo.OnlyDefaults", "other.OnlyDefaults")
        r.ruleHeadTraitsWithSimpleName("OnlyDefaults").map { it.qname.toString() } shouldBe
            listOf("other.OnlyDefaults")
        r.knownRuleHeadNames().contains("OnlyDefaults") shouldBe true
    }

    test("the compound-component pool keeps every trait, quotation-only ones included") {
        val names = registry().knownTraitNames()
        names.contains("OnlyDefaults") shouldBe true
        names.contains("OnlyPresets") shouldBe true
        names.contains("Marker") shouldBe true
    }

    test("a block name two roots share leaves both head pools") {
        // See `SchemaRegistry.knownRuleHeadNames`.
        val built = SchemaRegistry.build(
            listOf(
                NamedSchema("a.xdls", "package a\nroot AppA { app { } }\n"),
                NamedSchema("b.xdls", "package b\nroot AppB { app { } }\n"),
            ),
        )
        check(built is RegistryBuildResult.Built) { "build failed: $built" }
        val r = built.registry
        for (pool in listOf(r.knownRuleHeadNames(), r.knownConcreteRuleHeadNames())) {
            pool.contains("app") shouldBe false
            pool.contains("AppA") shouldBe true
            pool.contains("AppB") shouldBe true
        }
        r.knownBlockNames() shouldBe listOf("app")
    }
})
