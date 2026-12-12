package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

private val stringType = ResolvedPrimitive(PrimitiveKind.String)
private fun str(s: String): EffectivePrimitive = EffectivePrimitive(PrimitiveValue.Str(s), stringType, -1, -1)

/**
 * The children that [EffectiveValue.children] gives for each kind of value, with each flag at its default and changed.
 * A wrong child compiles, and changes what a walker of the tree reaches.
 */
class EffectiveValueChildrenSpec : FunSpec({

    test("EffectiveList yields its elements") {
        val a = str("a")
        val b = str("b")
        val list = EffectiveList(listOf(a, b), ResolvedList(stringType), 0, 10)
        list.children().toList() shouldContainExactly listOf(a, b)
    }

    test("EffectiveMap yields key AND value by default") {
        val k = str("k")
        val v = str("v")
        val entry = EffectiveMapEntry(k, v, 0, 5)
        val map = EffectiveMap(listOf(entry), ResolvedMap(stringType, stringType), 0, 10)
        map.children().toList() shouldContainExactly listOf(k, v)
    }

    test("EffectiveMap yields only the value when descendMapKeys is false") {
        val k = str("k")
        val v = str("v")
        val entry = EffectiveMapEntry(k, v, 0, 5)
        val map = EffectiveMap(listOf(entry), ResolvedMap(stringType, stringType), 0, 10)
        map.children(descendMapKeys = false).toList() shouldContainExactly listOf(v)
    }

    test("EffectiveComposedList yields each element's value") {
        val a = str("a")
        val el = CompositionElement(a, ElementProvenance(CompositionOrigin.Config, CompositionOp.SEED))
        val composed = EffectiveComposedList(listOf(el), emptyList(), ResolvedList(stringType), 0, 10)
        composed.children().toList() shouldContainExactly listOf(a)
    }

    test("EffectiveComposedList yields nothing when descendComposedContainers is false") {
        val a = str("a")
        val el = CompositionElement(a, ElementProvenance(CompositionOrigin.Config, CompositionOp.SEED))
        val composed = EffectiveComposedList(listOf(el), emptyList(), ResolvedList(stringType), 0, 10)
        composed.children(descendComposedContainers = false).toList() shouldBe emptyList()
    }

    test("EffectiveComposedMap's CleanMapEntry yields key AND value by default; PoisonedMapEntry yields nothing") {
        val k1 = str("k1")
        val v1 = str("v1")
        val clean = CleanMapEntry(k1, v1, ElementProvenance(CompositionOrigin.Config, CompositionOp.PUT))
        val poisonedKey = str("k2")
        val poisoned = PoisonedMapEntry(poisonedKey, emptyList(), "conflict")
        val composed = EffectiveComposedMap(listOf(clean, poisoned), emptyList(), ResolvedMap(stringType, stringType), 0, 10)
        composed.children().toList() shouldContainExactly listOf(k1, v1)
    }

    test("EffectiveComposedMap's CleanMapEntry yields only the value when descendComposedMapKeys is false") {
        val k1 = str("k1")
        val v1 = str("v1")
        val clean = CleanMapEntry(k1, v1, ElementProvenance(CompositionOrigin.Config, CompositionOp.PUT))
        val composed = EffectiveComposedMap(listOf(clean), emptyList(), ResolvedMap(stringType, stringType), 0, 10)
        composed.children(descendComposedMapKeys = false).toList() shouldContainExactly listOf(v1)
    }

    test("descendComposedMapKeys defaults to descendMapKeys when not overridden") {
        val k1 = str("k1")
        val v1 = str("v1")
        val clean = CleanMapEntry(k1, v1, ElementProvenance(CompositionOrigin.Config, CompositionOp.PUT))
        val composed = EffectiveComposedMap(listOf(clean), emptyList(), ResolvedMap(stringType, stringType), 0, 10)
        composed.children(descendMapKeys = false).toList() shouldContainExactly listOf(v1)
    }

    test("EffectiveComposedMap yields nothing at all when descendComposedContainers is false") {
        val k1 = str("k1")
        val v1 = str("v1")
        val clean = CleanMapEntry(k1, v1, ElementProvenance(CompositionOrigin.Config, CompositionOp.PUT))
        val composed = EffectiveComposedMap(listOf(clean), emptyList(), ResolvedMap(stringType, stringType), 0, 10)
        composed.children(descendComposedContainers = false).toList() shouldBe emptyList()
    }

    test("EffectiveContainerContribution yields its projected view as its one child by default") {
        val descriptor = ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(str("a")))
        val listType = ResolvedList(stringType)
        val contribution = EffectiveContainerContribution(ContainerContribution.OfList(descriptor, listType), 0, 10)
        val kids = contribution.children().toList()
        kids.size shouldBe 1
        (kids.single() as EffectiveList).elements.map { (it as EffectivePrimitive).value } shouldBe
            listOf(PrimitiveValue.Str("a"))
    }

    test("EffectiveContainerContribution yields nothing when projectContainerContribution is false") {
        val descriptor = ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(str("a")))
        val listType = ResolvedList(stringType)
        val contribution = EffectiveContainerContribution(ContainerContribution.OfList(descriptor, listType), 0, 10)
        contribution.children(projectContainerContribution = false).toList() shouldBe emptyList()
    }

    test("EffectivePrimitive/EffectivePoison are always terminal") {
        str("a").children().toList() shouldBe emptyList()
        val poison = EffectivePoison(emptyList(), "conflict", stringType, -1, -1)
        poison.children().toList() shouldBe emptyList()
    }

    test("EffectiveRecord yields no children — walkers own the property/extension descent") {
        val record = EffectiveRecord(emptyList(), emptyList(), ResolvedList(stringType), -1, -1, 0, 10)
        record.children().toList() shouldBe emptyList()
    }

    test("configOriginOnly drops a composed list's foreign-origin elements, keeps config's own") {
        val mine = str("mine")
        val theirs = str("theirs")
        val foreign = CompositionOrigin.Contribution("settings.gradle.xdl", "settings", 0)
        val composed = EffectiveComposedList(
            listOf(
                CompositionElement(theirs, ElementProvenance(foreign, CompositionOp.SEED)),
                CompositionElement(mine, ElementProvenance(CompositionOrigin.Config, CompositionOp.APPEND)),
            ),
            emptyList(), ResolvedList(stringType), 0, 10,
        )
        composed.children().toList() shouldContainExactly listOf(theirs, mine)
        composed.children(configOriginOnly = true).toList() shouldContainExactly listOf(mine)
    }

    test("configOriginOnly drops a composed map's foreign entries, keeps config's own") {
        val mineK = str("mineK")
        val mineV = str("mineV")
        val theirsK = str("theirsK")
        val theirsV = str("theirsV")
        val foreign = CompositionOrigin.Contribution("settings.gradle.xdl", "settings", 0)
        val composed = EffectiveComposedMap(
            listOf(
                CleanMapEntry(theirsK, theirsV, ElementProvenance(foreign, CompositionOp.PUT)),
                CleanMapEntry(mineK, mineV, ElementProvenance(CompositionOrigin.Config, CompositionOp.PUT)),
            ),
            emptyList(), ResolvedMap(stringType, stringType), 0, 10,
        )
        composed.children(configOriginOnly = true).toList() shouldContainExactly listOf(mineK, mineV)
    }

    test("configOriginOnly still descends a nested-fold entry — its own level re-filters") {
        val k = str("k")
        val foreign = CompositionOrigin.Contribution("settings.gradle.xdl", "settings", 0)
        val mine = str("mine")
        val nested = EffectiveComposedList(
            listOf(
                CompositionElement(str("theirs"), ElementProvenance(foreign, CompositionOp.SEED)),
                CompositionElement(mine, ElementProvenance(CompositionOrigin.Config, CompositionOp.APPEND)),
            ),
            emptyList(), ResolvedList(stringType), 0, 5,
        )
        val composed = EffectiveComposedMap(
            listOf(CleanMapEntry(k, nested, provenance = null)),
            emptyList(), ResolvedMap(stringType, ResolvedList(stringType)), 0, 10,
        )
        val kids = composed.children(descendComposedMapKeys = false, configOriginOnly = true).toList()
        kids shouldContainExactly listOf(nested)
        kids.single().children(configOriginOnly = true).toList() shouldContainExactly listOf(mine)
    }

    test("configOriginOnly is a no-op on plain containers") {
        val a = str("a")
        val list = EffectiveList(listOf(a), ResolvedList(stringType), 0, 10)
        list.children(configOriginOnly = true).toList() shouldContainExactly listOf(a)
        val k = str("k")
        val v = str("v")
        val map = EffectiveMap(listOf(EffectiveMapEntry(k, v, 0, 5)), ResolvedMap(stringType, stringType), 0, 10)
        map.children(configOriginOnly = true).toList() shouldContainExactly listOf(k, v)
    }

    test("EffectiveDefaultsEntry yields no children unconditionally — no flag controls it") {
        val entry = EffectiveDefaultsEntry(
            scope = ScopeKey.Root("javaLib"),
            ownerScope = null,
            head = emptyList(),
            properties = emptyList(),
            loc = 0,
            endLoc = 10,
        )
        entry.children().toList() shouldBe emptyList()
    }
})
