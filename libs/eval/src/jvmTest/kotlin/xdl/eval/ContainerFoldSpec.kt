package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

private fun str(s: String): EffectivePrimitive =
    EffectivePrimitive(PrimitiveValue.Str(s), ResolvedPrimitive(PrimitiveKind.String), -1, -1)

private fun strs(vararg s: String): List<EffectiveValue> = s.map { str(it) }

private fun EffectiveValue.strValue(): String = ((this as EffectivePrimitive).value as PrimitiveValue.Str).v

private fun ListFoldResult.values(): List<String> = elements.map { it.value.strValue() }

/**
 * The pure fold, [foldList] and [foldMap], on the worked examples of `docs/specs/composable-defaults-spec.md` §5.3,
 * §6.3 and §6.5. Its other tests cover the steps that the examples do not reach, and V-EQ (§5.2). Each test gives
 * the descriptors already in their order of priority, lowest first, with no comparison of contributors (§2).
 */
class ContainerFoldSpec : FunSpec({

    context("foldList — worked example (spec §5.3, verbatim)") {
        // Plugin B depends on plugin A.
        val schema = ListDescriptor(seed = SeedOp.SEED, seedElements = emptyList())
        val pluginA = ListDescriptor(prepend = strs("1", "2"), append = strs("max"))
        val pluginB = ListDescriptor(remove = strs("max", "one"))
        val settings = ListDescriptor(prepend = strs("one"), append = strs("3"))
        val project = ListDescriptor(remove = strs("1"), prepend = strs("zero"), append = strs("four"), isConfigDescriptor = true)
        val result = foldList(listOf(schema, pluginA, pluginB, settings, project))

        test("result == [\"zero\", \"one\", \"2\", \"3\", \"four\"]") {
            result.poisoned shouldBe false
            result.values() shouldBe listOf("zero", "one", "2", "3", "four")
        }

        test("removed: \"max\" (by plugin B; added by plugin A), \"1\" (by project; added by plugin A)") {
            result.removed shouldBe listOf(
                RemovedListElement(str("max"), addedByIndex = 1, removedByIndex = 2),
                RemovedListElement(str("1"), addedByIndex = 1, removedByIndex = 4),
            )
        }

        test("plugin B's remove [\"one\"] is a no-op (settings is ABOVE plugin B) — W-COMPOSE-NOOP-REMOVE") {
            result.noopRemoves shouldBe listOf(NoopRemove(removerIndex = 2, target = str("one")))
        }
    }

    context("foldMap — worked example (spec §6.3, verbatim)") {
        fun scalar(k: String, v: String) = str(k) to MapValueContribution.Scalar(str(v))

        // The plugin com.example.conventions depends on the plugin com.acme.core.
        val core = MapDescriptor(
            seed = SeedOp.SEED,
            seedEntries = listOf(scalar("groovy", "3.0"), scalar("kotlin", "1.9"), scalar("scala", "2.13")),
        )
        val conventions = MapDescriptor(put = listOf(scalar("groovy", "4.0")), removeKeys = strs("scala", "junit"))
        val settings = MapDescriptor(put = listOf(scalar("junit", "5.10")))
        val config = MapDescriptor(put = listOf(scalar("kotlin", "2.0")), isConfigDescriptor = true)
        val result = foldMap(listOf(core, conventions, settings, config))

        test("result == {groovy: \"4.0\", kotlin: \"2.0\", junit: \"5.10\"}, in that presentational order") {
            result.poisoned shouldBe false
            result.entries.map { it.key.strValue() to (it.value as MapValueFold.ScalarValue).value.strValue() } shouldBe
                listOf("groovy" to "4.0", "kotlin" to "2.0", "junit" to "5.10")
        }

        test("removed: scala (by conventions; added by core)") {
            result.removed shouldBe listOf(RemovedMapEntry(str("scala"), addedByIndex = 0, removedByIndex = 1))
        }

        test("conventions' remove [\"junit\"] is a no-op (settings is ABOVE conventions) — W-COMPOSE-NOOP-REMOVE") {
            result.noopRemoves shouldBe listOf(NoopRemove(removerIndex = 1, target = str("junit")))
        }
    }

    context("foldMap — recursive value example (spec §6.5, verbatim)") {
        fun nestedList(k: String, d: ListDescriptor) = str(k) to MapValueContribution.NestedList(d)

        val core = MapDescriptor(put = listOf(nestedList("groovy", ListDescriptor(seed = SeedOp.SEED, seedElements = strs("core")))))
        val conv = MapDescriptor(
            put = listOf(
                nestedList("groovy", ListDescriptor(append = strs("conv"))),
                nestedList("kotlin", ListDescriptor(seed = SeedOp.SEED, seedElements = strs("k"))),
            ),
        )
        val config = MapDescriptor(put = listOf(nestedList("groovy", ListDescriptor(append = strs("cfg")))), isConfigDescriptor = true)
        val result = foldMap(listOf(core, conv, config))

        test("deps == {groovy: [\"core\", \"conv\", \"cfg\"], kotlin: [\"k\"]}") {
            result.poisoned shouldBe false
            val byKey = result.entries.associate { it.key.strValue() to it.value }
            (byKey.getValue("groovy") as MapValueFold.ListValue).fold.values() shouldBe listOf("core", "conv", "cfg")
            (byKey.getValue("kotlin") as MapValueFold.ListValue).fold.values() shouldBe listOf("k")
        }

        test("a poisoned nested value stays LOCAL to its key — the map cell itself is unaffected") {
            // The value of key "a" has a window inversion.
            val lower = MapDescriptor(
                put = listOf(
                    str("a") to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.RESTRICT, seedElements = strs("locked"))),
                ),
            )
            val higher = MapDescriptor(
                put = listOf(
                    str("a") to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.RESET, seedElements = strs("floor"))),
                    str("b") to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.SEED, seedElements = strs("y"))),
                ),
            )
            val poisonResult = foldMap(listOf(lower, higher))

            poisonResult.poisoned shouldBe false
            val byKey = poisonResult.entries.associate { it.key.strValue() to it.value }
            (byKey.getValue("a") as MapValueFold.ListValue).fold.poisoned shouldBe true
            val b = byKey.getValue("b") as MapValueFold.ListValue
            b.fold.poisoned shouldBe false
            b.fold.values() shouldBe listOf("y")
        }
    }

    context("foldList — targeted units") {
        test("seed: the highest-priority seed/reset/restrict in the window wins") {
            val d = listOf(
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("a")),
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("b")),
            )
            foldList(d).values() shouldBe listOf("b")
        }

        test("prepend/append stack outward by priority (highest-priority frontmost/backmost)") {
            val d = listOf(
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("mid")),
                ListDescriptor(prepend = strs("p1"), append = strs("a1")),
                ListDescriptor(prepend = strs("p2"), append = strs("a2")),
            )
            foldList(d).values() shouldBe listOf("p2", "p1", "mid", "a1", "a2")
        }

        test("own-removes-first: a descriptor's remove + its own addition repositions the element") {
            val d = listOf(
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("x")),
                ListDescriptor(remove = strs("x"), append = strs("x")),
            )
            val result = foldList(d)
            result.values() shouldBe listOf("x")
            result.elements.single().originIndex shouldBe 1
            result.removed shouldBe listOf(RemovedListElement(str("x"), addedByIndex = 0, removedByIndex = 1))
        }

        test("a remove names a VALUE: EVERY strictly-below V-EQ match is dropped, one sidecar line each") {
            val dupInOne = foldList(listOf(
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("a", "a", "b")),
                ListDescriptor(remove = strs("a")),
            ))
            dupInOne.values() shouldBe listOf("b")
            dupInOne.removed shouldBe listOf(
                RemovedListElement(str("a"), addedByIndex = 0, removedByIndex = 1),
                RemovedListElement(str("a"), addedByIndex = 0, removedByIndex = 1),
            )
            dupInOne.noopRemoves shouldBe emptyList()

            val dupAcross = foldList(listOf(
                ListDescriptor(append = strs("a")),
                ListDescriptor(append = strs("a")),
                ListDescriptor(append = strs("b"), remove = strs("a")),
            ))
            dupAcross.values() shouldBe listOf("b")
            dupAcross.removed shouldBe listOf(
                RemovedListElement(str("a"), addedByIndex = 0, removedByIndex = 2),
                RemovedListElement(str("a"), addedByIndex = 1, removedByIndex = 2),
            )
        }

        test("a remove still spares matches at its OWN level while dropping every one below") {
            val d = listOf(
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("x", "x")),
                ListDescriptor(remove = strs("x"), append = strs("x")),
            )
            val result = foldList(d)
            result.values() shouldBe listOf("x")
            result.elements.single().originIndex shouldBe 1
            result.removed shouldBe listOf(
                RemovedListElement(str("x"), addedByIndex = 0, removedByIndex = 1),
                RemovedListElement(str("x"), addedByIndex = 0, removedByIndex = 1),
            )
        }

        test("a rule-side no-op remove is reported; a config-side no-op remove stays SILENT (spec §11)") {
            val ruleSide = listOf(
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("a")),
                ListDescriptor(remove = strs("missing")),
            )
            foldList(ruleSide).noopRemoves shouldBe listOf(NoopRemove(removerIndex = 1, target = str("missing")))

            val configSide = listOf(
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("a")),
                ListDescriptor(remove = strs("missing"), isConfigDescriptor = true),
            )
            foldList(configSide).noopRemoves shouldBe emptyList()
        }

        test("reset floors — points strictly below the highest reset are unobserved") {
            val d = listOf(
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("below")),
                ListDescriptor(prepend = strs("ignored")),
                ListDescriptor(seed = SeedOp.RESET, seedElements = strs("floor")),
                ListDescriptor(append = strs("above")),
            )
            val result = foldList(d)
            result.values() shouldBe listOf("floor", "above")
            // Under the index order, the default relation, the `reset` at index 2 reaches the two descriptors below
            // it.
            result.window shouldBe FoldWindow(floorIndex = 2, flooredCount = 2, lockIndex = -1, clippedCount = 0)
        }

        test("restrict locks — points strictly above the lowest restrict are unobserved") {
            val d = listOf(
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("below")),
                ListDescriptor(seed = SeedOp.RESTRICT, seedElements = strs("locked")),
                ListDescriptor(prepend = strs("ignored")),
            )
            val result = foldList(d)
            result.values() shouldBe listOf("locked")
            result.window shouldBe FoldWindow(floorIndex = -1, flooredCount = 0, lockIndex = 1, clippedCount = 1)
        }

        test("no seal — the window excludes nothing") {
            val d = listOf(
                ListDescriptor(prepend = strs("p1"), append = strs("a1")),
                ListDescriptor(seed = SeedOp.SEED, seedElements = strs("mid")),
                ListDescriptor(prepend = strs("p2"), append = strs("a2")),
            )
            foldList(d).window shouldBe FoldWindow.OPEN
        }

        test("restrict ABOVE a reset is a clean resolution (restrict wins on priority), not a poison") {
            val d = listOf(
                ListDescriptor(seed = SeedOp.RESET, seedElements = strs("floor")),
                ListDescriptor(seed = SeedOp.RESTRICT, seedElements = strs("locked")),
            )
            val result = foldList(d)
            result.poisoned shouldBe false
            result.values() shouldBe listOf("locked")
            result.window shouldBe FoldWindow.OPEN
        }

        test("a reset STRICTLY ABOVE a restrict poisons the cell (XC9 — window inversion)") {
            val d = listOf(
                ListDescriptor(seed = SeedOp.RESTRICT, seedElements = strs("locked")),
                ListDescriptor(seed = SeedOp.RESET, seedElements = strs("floor")),
            )
            val result = foldList(d)
            result.poisoned shouldBe true
            result.elements shouldBe emptyList()
        }
    }

    context("foldMap — targeted units (the seal window; §6.1's window step mirrors §5.1's)") {
        fun scalar(k: String, v: String) = str(k) to MapValueContribution.Scalar(str(v))

        test("reset floors — points strictly below the highest reset are unobserved") {
            val d = listOf(
                MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(scalar("a", "below"))),
                MapDescriptor(put = listOf(scalar("b", "ignored"))),
                MapDescriptor(seed = SeedOp.RESET, seedEntries = listOf(scalar("a", "floor"))),
                MapDescriptor(put = listOf(scalar("c", "above"))),
            )
            val result = foldMap(d)
            result.entries.map { it.key.strValue() } shouldBe listOf("a", "c")
            result.window shouldBe FoldWindow(floorIndex = 2, flooredCount = 2, lockIndex = -1, clippedCount = 0)
        }

        test("restrict locks — points strictly above the lowest restrict are unobserved") {
            val d = listOf(
                MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(scalar("a", "below"))),
                MapDescriptor(seed = SeedOp.RESTRICT, seedEntries = listOf(scalar("a", "locked"))),
                MapDescriptor(put = listOf(scalar("b", "ignored"))),
            )
            val result = foldMap(d)
            result.entries.map { it.key.strValue() } shouldBe listOf("a")
            result.window shouldBe FoldWindow(floorIndex = -1, flooredCount = 0, lockIndex = 1, clippedCount = 1)
        }

        test("no seal — the window excludes nothing") {
            val d = listOf(
                MapDescriptor(put = listOf(scalar("a", "1"))),
                MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(scalar("b", "2"))),
                MapDescriptor(put = listOf(scalar("c", "3"))),
            )
            foldMap(d).window shouldBe FoldWindow.OPEN
        }
    }

    context("V-EQ (spec §5.2)") {
        test("union elements compare by (resolved branch, payload) — same payload, different branch, NOT V-EQ") {
            val branchA = ResolvedRecord(QName(listOf("A")))
            val branchB = ResolvedRecord(QName(listOf("B")))
            fun recordUnder(branch: ResolvedRecord) = EffectiveRecord(
                properties = listOf(
                    EffectiveProperty("x", ResolvedPrimitive(PrimitiveKind.Int), EffectivePrimitive(PrimitiveValue.Int(5), ResolvedPrimitive(PrimitiveKind.Int), -1, -1), Provenance.Config, -1, -1),
                ),
                activeExtensions = emptyList(),
                type = branch,
                nameLoc = -1,
                nameEndLoc = -1,
                loc = -1,
                endLoc = -1,
            )

            valueEquals(recordUnder(branchA), recordUnder(branchB)) shouldBe false
        }

        test("V-EQ is location-independent — same branch + same payload agree despite different source ranges") {
            val branch = ResolvedRecord(QName(listOf("A")))
            val a = EffectiveRecord(
                properties = listOf(
                    EffectiveProperty("x", ResolvedPrimitive(PrimitiveKind.Int), EffectivePrimitive(PrimitiveValue.Int(5), ResolvedPrimitive(PrimitiveKind.Int), 3, 4), Provenance.Config, 1, 2),
                ),
                activeExtensions = emptyList(),
                type = branch,
                nameLoc = 5,
                nameEndLoc = 6,
                loc = 0,
                endLoc = 10,
            )
            val b = a.copy(nameLoc = 99, nameEndLoc = 100, loc = 200, endLoc = 210)

            valueEquals(a, b) shouldBe true
        }

        test("map values compare order-insensitively") {
            val stringMap = ResolvedMap(ResolvedPrimitive(PrimitiveKind.String), ResolvedPrimitive(PrimitiveKind.Int))
            fun intVal(i: Long) = EffectivePrimitive(PrimitiveValue.Int(i), ResolvedPrimitive(PrimitiveKind.Int), -1, -1)
            val m1 = EffectiveMap(
                entries = listOf(
                    EffectiveMapEntry(str("a"), intVal(1), -1, -1),
                    EffectiveMapEntry(str("b"), intVal(2), -1, -1),
                ),
                type = stringMap,
                loc = -1,
                endLoc = -1,
            )
            val m2 = EffectiveMap(
                entries = listOf(
                    EffectiveMapEntry(str("b"), intVal(2), -1, -1),
                    EffectiveMapEntry(str("a"), intVal(1), -1, -1),
                ),
                type = stringMap,
                loc = -1,
                endLoc = -1,
            )

            valueEquals(m1, m2) shouldBe true
        }

        test("writtenValueEquals ignores a schema-defaulted leaf that valueEquals still sees") {
            // See `docs/specs/composable-defaults-spec.md` §5.2. The test asserts both results, so that a change of
            // either reading fails it.
            val intType = ResolvedPrimitive(PrimitiveKind.Int)
            val branch = ResolvedRecord(QName(listOf("Dep")))
            fun dep(extra: List<EffectiveProperty>) = EffectiveRecord(
                properties = listOf(
                    EffectiveProperty("name", ResolvedPrimitive(PrimitiveKind.String), str("x"), Provenance.Config, -1, -1),
                ) + extra,
                activeExtensions = emptyList(),
                type = branch,
                nameLoc = -1,
                nameEndLoc = -1,
                loc = -1,
                endLoc = -1,
            )
            val port = EffectivePrimitive(PrimitiveValue.Int(8080), intType, -1, -1)
            val withDefaultedPort = dep(listOf(EffectiveProperty("port", intType, port, Provenance.SchemaDefault, -1, -1)))
            val withoutPort = dep(emptyList())

            valueEquals(withDefaultedPort, withoutPort) shouldBe false
            writtenValueEquals(withDefaultedPort, withoutPort) shouldBe true

            val withWrittenPort = dep(listOf(EffectiveProperty("port", intType, port, Provenance.Config, -1, -1)))
            writtenValueEquals(withWrittenPort, withoutPort) shouldBe false
            writtenValueEquals(withWrittenPort, withDefaultedPort) shouldBe false
        }
    }
})
