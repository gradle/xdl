package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The functions of [CompositionRendering] other than [CompositionRendering.windowClipLines], and [renderScopeLabel],
 * which this spec calls on hand-built nodes, with no registry and no parse. [EvalGoldenSpec] reaches them through the
 * dump. This spec asserts each one apart from the dump, as a caller outside the dump calls it.
 */
class CompositionRenderingSpec : FunSpec({

    val stringType = ResolvedPrimitive(PrimitiveKind.String)

    test("a trait-intersection label qualifies only the colliding members") {
        fun key(vararg qnames: String) = ScopeKey.Trait(TraitMembers.of(qnames.map { QName(it.split(".")) }))

        // See `renderScopeLabel`.
        renderScopeLabel(key("a.Dup", "b.Named")) shouldBe "trait Dup & Named"
        renderScopeLabel(key("a.Dup", "b.Dup")) shouldBe "trait a.Dup & b.Dup"
        renderScopeLabel(key("a.Dup", "b.Dup", "c.Named")) shouldBe "trait a.Dup & b.Dup & Named"
        renderScopeLabel(key("a.Dup")) shouldBe "trait Dup"
    }

    test("provenanceLabel renders the four non-preset provenance kinds") {
        CompositionRendering.provenanceLabel(Provenance.SchemaDefault) shouldBe "default"
        CompositionRendering.provenanceLabel(Provenance.Config) shouldBe "config"
        CompositionRendering.provenanceLabel(Provenance.Composed) shouldBe "composed"
        CompositionRendering.provenanceLabel(
            Provenance.UserDefault(
                source = ScopeKey.Root("host"),
                documentName = "settings.gradle.xdl",
                loc = 0,
                endLoc = 0,
                layer = "settings",
            )
        ) shouldBe "settings default for root host"
    }

    test("originSuffix renders config bare and a contribution with its layer") {
        CompositionRendering.originSuffix(CompositionOrigin.Config) shouldBe "config"
        CompositionRendering.originSuffix(
            CompositionOrigin.Contribution(documentName = "settings.gradle.xdl", layer = "settings", rank = 0)
        ) shouldBe "settings.gradle.xdl, settings"
    }

    test("entrySuffix chains overrides and agrees onto the winning origin") {
        val winner = CompositionOrigin.Contribution(documentName = "settings.gradle.xdl", layer = "settings", rank = 1)
        val overridden = CompositionOrigin.Contribution(documentName = "plugin.xdls", layer = "plugin", rank = 0)
        val agreeing = CompositionOrigin.Contribution(documentName = "init.gradle.xdl", layer = "init", rank = 2)
        val entry = CleanMapEntry(
            key = EffectivePrimitive(PrimitiveValue.Str("k"), stringType, 0, 0),
            value = EffectivePrimitive(PrimitiveValue.Str("v"), stringType, 0, 0),
            provenance = ElementProvenance(winner, CompositionOp.PUT),
            overrides = listOf(overridden),
            agrees = listOf(agreeing),
        )
        CompositionRendering.entrySuffix(entry) shouldBe
            "settings.gradle.xdl, settings; overrides plugin.xdls, plugin; also init.gradle.xdl, init"
    }

    test("originSuffix/entrySuffix apply renderDoc to the document name, leaving the layer untouched") {
        val basename: (String) -> String = { it.substringAfterLast('/') }
        CompositionRendering.originSuffix(
            CompositionOrigin.Contribution(documentName = "file:///ws/settings.gradle.xdl", layer = "settings", rank = 0),
            basename,
        ) shouldBe "settings.gradle.xdl, settings"

        val winner = CompositionOrigin.Contribution(documentName = "file:///ws/settings.gradle.xdl", layer = "settings", rank = 1)
        val overridden = CompositionOrigin.Contribution(documentName = "file:///ws/plugin.xdls", layer = "plugin", rank = 0)
        val entry = CleanMapEntry(
            key = EffectivePrimitive(PrimitiveValue.Str("k"), stringType, 0, 0),
            value = EffectivePrimitive(PrimitiveValue.Str("v"), stringType, 0, 0),
            provenance = ElementProvenance(winner, CompositionOp.PUT),
            overrides = listOf(overridden),
        )
        CompositionRendering.entrySuffix(entry, basename) shouldBe
            "settings.gradle.xdl, settings; overrides plugin.xdls, plugin"
    }

    test("contributionWord pluralizes on count") {
        CompositionRendering.contributionWord(1) shouldBe "contribution"
        CompositionRendering.contributionWord(0) shouldBe "contributions"
        CompositionRendering.contributionWord(2) shouldBe "contributions"
    }

    test("showsBranchForChildren is true only for a union element/value type") {
        val union = ResolvedUnion(QName(listOf("U")), listOf(stringType, ResolvedPrimitive(PrimitiveKind.Int)))
        CompositionRendering.showsBranchForChildren(ResolvedList(union)) shouldBe true
        CompositionRendering.showsBranchForChildren(ResolvedList(stringType)) shouldBe false
        CompositionRendering.showsBranchForChildren(ResolvedMap(stringType, union)) shouldBe true
        CompositionRendering.showsBranchForChildren(ResolvedMap(stringType, stringType)) shouldBe false
        CompositionRendering.showsBranchForChildren(stringType) shouldBe false
    }

    test("entrySuffix is null for a nested-composition entry (no single controlling origin)") {
        val entry = CleanMapEntry(
            key = EffectivePrimitive(PrimitiveValue.Str("k"), stringType, 0, 0),
            value = EffectivePrimitive(PrimitiveValue.Str("v"), stringType, 0, 0),
            provenance = null,
        )
        CompositionRendering.entrySuffix(entry) shouldBe null
    }

    test("inlinePoison joins contributor labels with ' vs '") {
        CompositionRendering.inlinePoison(listOf(PoisonContributor("trait A"), PoisonContributor("trait B"))) shouldBe
            "(poisoned: trait A vs trait B)"
    }

    test("compactValue renders a plain list/map as a bracket/brace literal") {
        val list = EffectiveList(
            elements = listOf(
                EffectivePrimitive(PrimitiveValue.Str("a"), stringType, 0, 0),
                EffectivePrimitive(PrimitiveValue.Str("b"), stringType, 0, 0),
            ),
            type = ResolvedList(stringType),
            loc = 0,
            endLoc = 0,
        )
        CompositionRendering.compactValue(list) shouldBe "[\"a\", \"b\"]"

        val map = EffectiveMap(
            entries = listOf(
                EffectiveMapEntry(
                    key = EffectivePrimitive(PrimitiveValue.Str("k"), stringType, 0, 0),
                    value = EffectivePrimitive(PrimitiveValue.Int(1), ResolvedPrimitive(PrimitiveKind.Int), 0, 0),
                    loc = 0,
                    endLoc = 0,
                )
            ),
            type = ResolvedMap(stringType, ResolvedPrimitive(PrimitiveKind.Int)),
            loc = 0,
            endLoc = 0,
        )
        CompositionRendering.compactValue(map) shouldBe "{\"k\": 1}"
    }

    test("mapKeyLiteral renders a bare primitive key with no trailing colon") {
        CompositionRendering.mapKeyLiteral(EffectivePrimitive(PrimitiveValue.Str("groovy-core"), stringType, 0, 0)) shouldBe
            "\"groovy-core\""
    }

    test("composedValueTail renders one primitive composed-list element's line, suffix and all") {
        val element = EffectivePrimitive(PrimitiveValue.Str("-Xmx4g"), stringType, 0, 0)
        val suffix = CompositionRendering.originSuffix(
            CompositionOrigin.Contribution(documentName = "settings.gradle.xdl", layer = "settings", rank = 0)
        )
        CompositionRendering.composedValueTail(element, suffix) shouldBe
            "\"-Xmx4g\" (settings.gradle.xdl, settings)"
    }

    test("composedValueTail shows the union branch type name when the container asks for it") {
        val element = EffectivePrimitive(PrimitiveValue.Int(8), ResolvedPrimitive(PrimitiveKind.Int), 0, 0)
        CompositionRendering.composedValueTail(element, suffix = "config", showType = true) shouldBe "Int = 8 (config)"
    }

    test("composedValueTail on a nested composition prints only its own header, ignoring suffix") {
        val nested = EffectiveComposedList(
            elements = emptyList(),
            removed = emptyList(),
            type = ResolvedList(stringType),
            loc = 0,
            endLoc = 0,
        )
        CompositionRendering.composedValueTail(nested, suffix = "config, settings") shouldBe "[String] (composed)"
    }

    test("composedValueTail on a record prints its type name plus suffix, no literal") {
        val recordType = ResolvedRecord(QName(listOf("Pizza")))
        val record = EffectiveRecord(
            properties = emptyList(),
            activeExtensions = emptyList(),
            type = recordType,
            nameLoc = -1,
            nameEndLoc = -1,
            loc = 0,
            endLoc = 0,
        )
        CompositionRendering.composedValueTail(record, suffix = "config") shouldBe "Pizza (config)"
    }

    test("composedValueTail on a per-(key,leaf) poison ignores suffix") {
        val poison = EffectivePoison(
            contributors = listOf(PoisonContributor("a"), PoisonContributor("b")),
            detail = "(incomparable)",
            type = stringType,
            loc = 0,
            endLoc = 0,
        )
        CompositionRendering.composedValueTail(poison, suffix = "config") shouldBe "(poisoned: a vs b)"
    }
})
