package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

private fun str(s: String): EffectivePrimitive =
    EffectivePrimitive(PrimitiveValue.Str(s), ResolvedPrimitive(PrimitiveKind.String), -1, -1)

private fun strs(vararg s: String): List<EffectiveValue> = s.map { str(it) }

private fun EffectiveValue.strValue(): String = ((this as EffectivePrimitive).value as PrimitiveValue.Str).v

private val stringToStringListType = ResolvedMap(ResolvedPrimitive(PrimitiveKind.String), ResolvedList(ResolvedPrimitive(PrimitiveKind.String)))

private fun contributor(documentName: String, rank: Int): CompositionOrigin.Contribution =
    CompositionOrigin.Contribution(documentName, "plugin", rank)

/** The contributor of a nested poison for an origin from [contributor], labeled by its document name, with no range. */
private fun nestedPoisonContributor(documentName: String): PoisonContributor =
    PoisonContributor(documentName, documentName, -1, -1)

/**
 * The projection of a nested container value whose fold has a structural poison
 * (`docs/specs/composable-defaults-spec.md` §5.4), a restrict collision or a window inversion. It is the
 * value of a key of [buildMapValue], or a leaf of a record value. This spec asserts the `detail` and the `kind` of a
 * poison node, which the dumper does not render.
 */
class ContainerProjectionSpec : FunSpec({

    context("buildMapValue — a nested [K: [T]] value's OWN restrict-collision (XC8's comparable case)") {
        val lower = MapDescriptor(put = listOf(str("groovy") to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.RESTRICT, seedElements = strs("a")))))
        val higher = MapDescriptor(put = listOf(str("groovy") to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.RESTRICT, seedElements = strs("b")))))
        val config = MapDescriptor(put = listOf(str("groovy") to MapValueContribution.NestedList(ListDescriptor(append = strs("c")))), isConfigDescriptor = true)
        val origins = listOf(contributor("plugin-lower", 0), contributor("plugin-higher", 1), CompositionOrigin.Config)

        val value = buildMapValue(listOf(lower, higher, config), origins, emptyList(), emptyList(), stringToStringListType, -1, -1) as EffectiveComposedMap
        val entry = value.entries.single() as PoisonedMapEntry

        test("the map cell itself composes — the poison stays LOCAL to the \"groovy\" entry") {
            value.entries.size shouldBe 1
        }

        test("the entry names BOTH restricting contributors, not config — no silent data loss") {
            // In canonical order (`compareContributorOrigin` in `ContainerProjection.kt`).
            entry.contributors shouldBe listOf(nestedPoisonContributor("plugin-higher"), nestedPoisonContributor("plugin-lower"))
        }

        test("the detail names the restrict collision, not a reset that was never written") {
            entry.detail shouldBe "a restrict sits above another restrict with a different value in this key's own value — drop one of the two restricts, or make their values agree"
        }

        test("the node carries the kind that suppresses the set-it-explicitly advice") {
            // `emitMaterializedPoisons` in `EvaluatorImpl` reads the kind for the closing advice of the error (see
            // `PoisonKind`).
            entry.kind shouldBe PoisonKind.StructuralRestrictCollision
        }
    }

    context("buildMapValue — a nested [K: [T]] value's OWN window inversion (XC9, unaffected by the fix)") {
        val lower = MapDescriptor(put = listOf(str("a") to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.RESTRICT, seedElements = strs("locked")))))
        val higher = MapDescriptor(
            put = listOf(
                str("a") to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.RESET, seedElements = strs("floor"))),
                str("b") to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.SEED, seedElements = strs("y"))),
            ),
        )
        val origins = listOf(contributor("plugin-lower", 0), contributor("plugin-higher", 1))

        val value = buildMapValue(listOf(lower, higher), origins, emptyList(), emptyList(), stringToStringListType, -1, -1) as EffectiveComposedMap
        val entries = value.entries.associateBy { it.key.strValue() }

        test("key \"a\" poisons, key \"b\" still composes alongside it") {
            (entries.getValue("a") is PoisonedMapEntry) shouldBe true
            (entries.getValue("b") is CleanMapEntry) shouldBe true
        }

        test("the detail still names the reset — this case genuinely has one") {
            val entry = entries.getValue("a") as PoisonedMapEntry
            entry.detail shouldBe "a reset sits above a restrict in this key's own value"
        }

        test("the entry names BOTH sealing contributors — no silent data loss here either") {
            // In canonical order, as in the first context.
            val entry = entries.getValue("a") as PoisonedMapEntry
            entry.contributors shouldBe listOf(nestedPoisonContributor("plugin-higher"), nestedPoisonContributor("plugin-lower"))
        }

        test("the node carries the window-inversion kind — setting it explicitly DOES resolve this one") {
            (entries.getValue("a") as PoisonedMapEntry).kind shouldBe PoisonKind.StructuralWindowInversion
        }
    }

    context("buildRecordLeafProperty — a [K: Record] container LEAF whose own fold poisons structurally") {
        // The conflict of the first context, on a list leaf of a record value (`buildRecordLeafProperty` in
        // `ContainerProjection.kt`).
        val boxType = ResolvedRecord(QName(listOf("demo", "Box"))).also {
            it.properties = listOf(ResolvedProperty("tags", ResolvedList(ResolvedPrimitive(PrimitiveKind.String)), optional = true, default = null, declaredAt = -1))
        }
        val boxesType = ResolvedMap(ResolvedPrimitive(PrimitiveKind.String), boxType)
        fun box(seed: SeedOp, element: String) = MapValueContribution.NestedRecord(
            boxType,
            listOf(RecordLeafContribution("tags", MapValueContribution.NestedList(ListDescriptor(seed = seed, seedElements = strs(element))))),
        )
        val lower = MapDescriptor(put = listOf(str("b") to box(SeedOp.RESTRICT, "a")))
        val higher = MapDescriptor(put = listOf(str("b") to box(SeedOp.RESTRICT, "b")))
        val origins = listOf(contributor("plugin-lower", 0), contributor("plugin-higher", 1))

        val value = buildMapValue(listOf(lower, higher), origins, emptyList(), emptyList(), boxesType, -1, -1) as EffectiveComposedMap
        val record = (value.entries.single() as CleanMapEntry).value as EffectiveRecord
        val tags = record.properties.single { it.name == "tags" }.value

        test("the poisoned leaf is an EffectivePoison, not a silently-empty list") {
            (tags is EffectivePoison) shouldBe true
        }

        test("it names both restricting contributors, exactly like its map-value twin") {
            // In canonical order, as in the first context.
            (tags as EffectivePoison).contributors shouldBe listOf(nestedPoisonContributor("plugin-higher"), nestedPoisonContributor("plugin-lower"))
        }

        test("it carries the same detail and kind its map-value twin would — one producer, one register") {
            val poison = tags as EffectivePoison
            poison.detail shouldBe "a restrict sits above another restrict with a different value in this key's own value — drop one of the two restricts, or make their values agree"
            poison.kind shouldBe PoisonKind.StructuralRestrictCollision
        }
    }
})
