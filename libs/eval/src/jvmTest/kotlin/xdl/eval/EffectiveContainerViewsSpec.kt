package xdl.eval

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.core.spec.style.FunSpec

private val stringType = ResolvedPrimitive(PrimitiveKind.String)
private fun str(s: String): EffectivePrimitive = EffectivePrimitive(PrimitiveValue.Str(s), stringType, -1, -1)
private fun contribution(doc: String) = CompositionOrigin.Contribution(doc, "settings", 0)

/**
 * The read views of [EffectiveSequence] and [EffectiveAssociation] over the four container nodes, which add no field to
 * a node.
 */
class EffectiveContainerViewsSpec : FunSpec({

    test("the views add zero fields to the four container nodes") {
        EffectiveList::class.java.declaredFields.map { it.name } shouldContainExactly
            listOf("elements", "type", "loc", "endLoc")
        EffectiveMap::class.java.declaredFields.map { it.name } shouldContainExactly
            listOf("entries", "type", "loc", "endLoc")
        EffectiveComposedList::class.java.declaredFields.map { it.name } shouldContainExactly
            listOf(
                "elements", "removed", "type", "loc", "endLoc",
                "windowClip", "sealedBy", "configWroteRemove", "configRemoveLoc", "configRemoveEndLoc", "unmatchedRemoves",
            )
        EffectiveComposedMap::class.java.declaredFields.map { it.name } shouldContainExactly
            listOf(
                "entries", "removed", "type", "loc", "endLoc",
                "windowClip", "sealedBy", "configWroteRemove", "configRemoveLoc", "configRemoveEndLoc", "unmatchedRemoves",
            )
    }

    test("data-class semantics are untouched: toString shape and equality") {
        val a = EffectiveList(listOf(str("x")), ResolvedList(stringType), 0, 10)
        val b = EffectiveList(listOf(str("x")), ResolvedList(stringType), 0, 10)
        a shouldBe b
        a.hashCode() shouldBe b.hashCode()
        a.toString().startsWith("EffectiveList(elements=") shouldBe true
        a.toString().contains("values=") shouldBe false
        a.toString().contains("origins=") shouldBe false
        EffectiveMap(emptyList(), ResolvedMap(stringType, stringType), 0, 1).toString()
            .startsWith("EffectiveMap(entries=") shouldBe true
    }

    test("EffectiveList's views project elements and a constant Config origin") {
        val a = str("a")
        val b = str("b")
        val list: EffectiveSequence = EffectiveList(listOf(a, b), ResolvedList(stringType), 0, 10)
        list.values shouldContainExactly listOf(a, b)
        list.origins shouldContainExactly listOf(CompositionOrigin.Config, CompositionOrigin.Config)
        list.values.size shouldBe list.origins.size
    }

    test("EffectiveComposedList's views project each element's value and origin") {
        val a = str("a")
        val b = str("b")
        val foreign = contribution("settings.gradle.xdl")
        val composed: EffectiveSequence = EffectiveComposedList(
            listOf(
                CompositionElement(a, ElementProvenance(foreign, CompositionOp.SEED)),
                CompositionElement(b, ElementProvenance(CompositionOrigin.Config, CompositionOp.APPEND)),
            ),
            emptyList(), ResolvedList(stringType), 0, 10,
        )
        composed.values shouldContainExactly listOf(a, b)
        composed.origins shouldContainExactly listOf(foreign, CompositionOrigin.Config)
    }

    test("EffectiveMap's views project keys, values and a constant Config origin") {
        val k = str("k")
        val v = str("v")
        val map: EffectiveAssociation = EffectiveMap(
            listOf(EffectiveMapEntry(k, v, 0, 5)), ResolvedMap(stringType, stringType), 0, 10,
        )
        map.keys shouldContainExactly listOf(k)
        map.values shouldContainExactly listOf(v)
        map.origins shouldContainExactly listOf(CompositionOrigin.Config)
    }

    test("EffectiveComposedMap: a poisoned entry keeps its key but reads null value AND null origin") {
        val k1 = str("k1")
        val v1 = str("v1")
        val k2 = str("k2")
        val composed: EffectiveAssociation = EffectiveComposedMap(
            listOf(
                CleanMapEntry(k1, v1, ElementProvenance(CompositionOrigin.Config, CompositionOp.PUT)),
                PoisonedMapEntry(k2, emptyList(), "conflict"),
            ),
            emptyList(), ResolvedMap(stringType, stringType), 0, 10,
        )
        composed.keys shouldContainExactly listOf(k1, k2)
        composed.values shouldContainExactly listOf(v1, null)
        composed.origins shouldContainExactly listOf(CompositionOrigin.Config, null)
    }

    test("EffectiveComposedMap: a nested-fold CleanMapEntry reads a null origin, not a fabricated one") {
        val k = str("k")
        val nested = EffectiveComposedList(
            listOf(CompositionElement(str("x"), ElementProvenance(CompositionOrigin.Config, CompositionOp.SEED))),
            emptyList(), ResolvedList(stringType), 0, 5,
        )
        val composed: EffectiveAssociation = EffectiveComposedMap(
            listOf(CleanMapEntry(k, nested, provenance = null)),
            emptyList(), ResolvedMap(stringType, ResolvedList(stringType)), 0, 10,
        )
        composed.values shouldContainExactly listOf(nested)
        composed.origins shouldContainExactly listOf(null)
    }
})
