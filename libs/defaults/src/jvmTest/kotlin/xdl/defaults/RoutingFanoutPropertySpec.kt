package xdl.defaults

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.checkAll
import xdl.eval.ActivationPath
import xdl.eval.DefaultsCell
import xdl.eval.DefaultsEnvironment
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRoot
import xdl.eval.Step
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectivePrimitive
import xdl.eval.ListComposedCell
import xdl.eval.MapComposedCell
import xdl.eval.PoisonedCell
import xdl.eval.PrimitiveValue
import xdl.eval.RecordPresenceCell
import xdl.eval.ResolvedDefault
import xdl.eval.ScopeKey
import xdl.eval.UnionCell
import xdl.eval.renderScopeLabel

/**
 * [text] with the members of each `trait A & B` label sorted, as a renderer that sorted them would print it. L11
 * compares two prints through it, and checks that a print is not in this form already.
 */
private fun sortIntersectionMembers(text: String): String =
    Regex("""trait ([\w.]+(?: & [\w.]+)+)""").replace(text) { m ->
        "trait " + m.groupValues[1].split(" & ").sorted().joinToString(" & ")
    }

/**
 * The scope keys that the cells of [env] name, where two orders of one intersection are one key ([ScopeKey.Trait]).
 */
private fun scopeKeys(env: DefaultsEnvironment): Set<ScopeKey> =
    env.nodes().values.flatMap { node ->
        node.cells.values.flatMap { cell ->
            when (cell) {
                is ResolvedDefault -> listOf(cell.source)
                is RecordPresenceCell -> listOf(cell.source)
                is UnionCell -> listOf(cell.source)
                is ListComposedCell -> cell.origins.map { it.scope }
                is MapComposedCell -> cell.origins.map { it.scope }
                is PoisonedCell -> emptyList()
            }
        }
    }.toSet()

/**
 * The cells of the body of [ext] activated on [root] (`docs/specs/composable-defaults-spec.md` §7.2), or null when no
 * rule activates it there.
 */
private fun activationCells(env: DefaultsEnvironment, root: ResolvedRoot, ext: ResolvedExtension): Map<String, DefaultsCell>? {
    val node = env.nodeAt(ActivationPath.of(root) + Step(ext.blockName, ext)) ?: return null
    return if (node.activationOrigins.isEmpty()) null else node.cells
}

private const val MARK = "L7MARK"

/**
 * The resolution of [contributions] with each head in the spelling of [spelling]. It first asserts that the resolution
 * equals the resolution with no spelling, by [environmentPrint] and the counts of the diagnostics. It also asserts that
 * the resolution with no spelling is not empty, since two empty environments are equal whatever is written in the
 * heads. A case whose contributions set no cell passes [HeadSpellingAssignment.BARE], and says so where it calls. The
 * laws assert their predictions on the spelled resolution.
 */
private fun resolveSpelled(
    universe: FamilyUniverse,
    contributions: List<FamilyContribution>,
    spelling: HeadSpellingAssignment,
): DefaultsResolution {
    val spelled = FamilyRunner.resolve(universe, contributions, spelling)
    if (spelling != HeadSpellingAssignment.BARE) {
        val bare = FamilyRunner.resolve(universe, contributions).environment
        val env = spelled.environment
        withClue("P1: contributions=$contributions spelling=$spelling") {
            withClue("the all-default environment is empty, so this compare observes no routing") { bare.isEmpty shouldBe false }
            environmentPrint(env) shouldBe environmentPrint(bare)
            env.errors.size shouldBe bare.errors.size
            env.warnings.size shouldBe bare.warnings.size
        }
    }
    return spelled
}

/**
 * The assertion of L7. A rule headed by one of [heads] activates `ext<extIndex>`, and both its leaves are written in it
 * with the value [MARK]. It must reach the roots of [predicted], indices of [SchemaFamilyPlan.roots], and no other.
 * Each other root has the cells of the run without the rule. `res.n1` is written in a `sibling` rule, and the deletion
 * of the rule must not change its cell.
 */
private fun checkExtensionFanout(
    universe: FamilyUniverse,
    plan: SchemaFamilyPlan,
    heads: List<String>,
    extIndex: Int,
    predicted: Set<Int>,
    spelling: HeadSpellingAssignment,
) {
    val siblingRoot = plan.roots.first()
    val sibling = FamilyContribution(
        FamilyContributor("sibling", "settings"),
        listOf(FamilyRule(plan.rootHeads(siblingRoot.index), "res { n1 \"sib\" }")),
    )
    val marked = FamilyContribution(
        FamilyContributor("marked", "settings"),
        listOf(FamilyRule(heads, "${plan.extName(extIndex)} { flag \"$MARK\" items { append [\"$MARK\"] } }")),
    )

    val envFull = resolveSpelled(universe, listOf(sibling, marked), spelling).environment
    val envDeleted = resolveSpelled(universe, listOf(sibling), spelling).environment
    val extHandle = universe.extensions[extIndex]

    for (t in plan.roots) {
        val handle = universe.roots[t.index]
        val fullExt = activationCells(envFull, handle, extHandle)
        val deletedExt = activationCells(envDeleted, handle, extHandle)
        withClue("heads=$heads spelling=$spelling extIndex=$extIndex root=${t.name} traits=${t.traits} predicted=$predicted") {
            if (t.index in predicted) {
                fullExt shouldNotBe null
                (scalarCellOutcome(fullExt!!["flag"]) as LeafOutcome.Scalar).value shouldBe MARK
                containerCellValues(fullExt["items"]) shouldBe listOf(MARK)
                deletedExt shouldBe null
            } else {
                fullExt shouldBe deletedExt
            }
        }
    }

    // The cell of the sibling is at the step `res:Res` of its root. In the sibling rule, `res` is written in that root's
    // body (`docs/specs/composable-defaults-spec.md` §7.2).
    val resPath = ActivationPath.of(universe.roots[siblingRoot.index]) + Step("res", universe.resRecord)
    val resFull = envFull.cellsAt(resPath)["n1"]
    val resDeleted = envDeleted.cellsAt(resPath)["n1"]
    withClue("heads=$heads spelling=$spelling extIndex=$extIndex — sibling's own cell must be untouched by the marked rule's deletion") {
        scalarCellOutcome(resFull) shouldBe scalarCellOutcome(resDeleted)
    }
}

private val arbReqSubset: Arb<Set<String>> = Arb.element(listOf(emptySet(), setOf("need"), setOf("req2"), setOf("need", "req2")))

private fun renderReqBody(subset: Set<String>): String =
    buildList {
        if ("need" in subset) add("need \"42\"")
        if ("req2" in subset) add("req2 \"x\"")
    }.joinToString(" ")

private fun mentionsMissingNeedOnReqRec(errors: List<xdl.eval.EvalError>): Boolean =
    errors.any { it.message == "missing required property 'need' on 'ReqRec'" }

/**
 * Property tests of the roots that a rule head reaches, and of the order of the rules at one leaf
 * (`docs/specs/composable-defaults-spec.md` §7 and §7.2). They run over a family of schemas that varies which roots
 * carry which traits. Each iteration builds one schema of the family (`RoutingSchemaFamily.kt`), and runs its scenario
 * against it. Each generated law writes its heads in generated spellings, and [resolveSpelled] checks the environment
 * first.
 */
class RoutingFanoutPropertySpec : FunSpec({

    context("L7 — fan-out exactness") {
        test("L7 — trait/root/intersection heads reach EXACTLY their predicted carriers") {
            checkAll(100, arbSchemaFamilyPlan, arbHeadSpellingAssignment) { plan, spelling ->
                val universe = FamilyUniverse.build(plan)

                // (a) A trait head reaches every carrier of the trait.
                run {
                    val i = plan.traitsWithCarriers().first()
                    checkExtensionFanout(universe, plan, plan.traitHeads(i), i, plan.carriersOfTrait(i).map { it.index }.toSet(), spelling)
                }

                // (b) A root head reaches that root only, though the extension applies to the other carriers of the
                // trait (`docs/specs/composable-defaults-spec.md` §7).
                run {
                    val i = plan.traitsWithCarriers().first()
                    val j = plan.carriersOfTrait(i).first().index
                    checkExtensionFanout(universe, plan, plan.rootHeads(j), i, setOf(j), spelling)
                }

                // (c) An intersection head reaches every root that carries both traits. `ensureFanoutTestability`
                // makes such a root.
                run {
                    val root = plan.rootsWithAtLeastTwoTraits().first()
                    val (a, b) = root.traits.sorted().take(2)
                    val predicted = plan.roots.filter { a in it.traits && b in it.traits }.map { it.index }.toSet()
                    checkExtensionFanout(universe, plan, plan.intersectionHeads(a, b), a, predicted, spelling)
                }
            }
        }
    }

    context("L11 — intersection order") {
        // The components of an intersection are written the other way round in a rule. Only the order of the members in
        // its labels may change (`docs/specs/root-block-names.md` §7), and the keys compare as sets (`ScopeKey.Trait`).
        // The shape is that of L7 (c), with the reversed rule in a generated spelling.

        test("L11 — writing an intersection's components the other way round changes only its labels' member order") {
            checkAll(100, arbSchemaFamilyPlan, arbHeadSpellingAssignment) { plan, spelling ->
                val universe = FamilyUniverse.build(plan)
                val (a, b) = plan.rootsWithAtLeastTwoTraits().first().traits.sorted().take(2)
                fun contributions(first: Int, second: Int) = listOf(
                    FamilyContribution(
                        FamilyContributor("sibling", "settings"),
                        listOf(FamilyRule(plan.rootHeads(plan.roots.first().index), "res { n1 \"sib\" }")),
                    ),
                    FamilyContribution(
                        FamilyContributor("marked", "settings"),
                        listOf(FamilyRule(plan.intersectionHeads(first, second), "${plan.extName(a)} { flag \"$MARK\" items { append [\"$MARK\"] } }")),
                    ),
                )
                val forward = FamilyRunner.resolve(universe, contributions(a, b)).environment
                val reversed = resolveSpelled(universe, contributions(b, a), spelling).environment
                val forwardPrint = environmentPrint(forward)
                val reversedPrint = environmentPrint(reversed)
                // A renderer that sorted the members would never print the reversed label, since `a` is below `b`.
                val reversedLabel = "trait ${plan.traitName(b)} & ${plan.traitName(a)}"
                val forwardLabel = "trait ${plan.traitName(a)} & ${plan.traitName(b)}"

                withClue("L11: traits=($a, $b) spelling=$spelling") {
                    // The same cells, values, provenance and activations, except for the order of the members.
                    sortIntersectionMembers(reversedPrint) shouldBe sortIntersectionMembers(forwardPrint)
                    // The same keys, compared as sets.
                    scopeKeys(reversed) shouldBe scopeKeys(forward)
                    // Each label lists the members in the order in which they are written in its rule, which fails if
                    // labels sort them.
                    reversedPrint shouldNotBe sortIntersectionMembers(reversedPrint)
                    reversedPrint shouldContain reversedLabel
                    reversedPrint shouldNotContain forwardLabel
                    forwardPrint shouldContain forwardLabel
                    forwardPrint shouldNotContain reversedLabel

                    val carriers = plan.roots.filter { a in it.traits && b in it.traits }
                    carriers.isEmpty() shouldBe false
                    for (t in carriers) {
                        val cells = activationCells(reversed, universe.roots[t.index], universe.extensions[a])
                        withClue("root=${t.name}") {
                            cells shouldNotBe null
                            val flag = cells!!["flag"] as ResolvedDefault
                            (flag.source as ScopeKey.Trait).members.qnames shouldBe listOf(universe.traits[b].qname, universe.traits[a].qname)
                            renderScopeLabel(flag.source) shouldBe reversedLabel
                            (cells["items"] as ListComposedCell).origins.map { renderScopeLabel(it.scope) } shouldBe listOf(reversedLabel)
                        }
                    }
                }
            }
        }
    }

    context("L8 — per-target › type-scope, and head rank within type-scope") {
        test("L8a — an extension-head rule alone never activates; once active, it supplies the leaf") {
            checkAll(100, arbSchemaFamilyPlan, arbHeadSpellingAssignment) { plan, spelling ->
                val universe = FamilyUniverse.build(plan)
                val i = plan.traitsWithCarriers().first()
                val extHandle = universe.extensions[i]
                val typeOnly = FamilyContribution(FamilyContributor("typeOnly", "settings"), listOf(FamilyRule(plan.extHeads(i), "flag \"typeVal\"")))

                val envAlone = resolveSpelled(universe, listOf(typeOnly), spelling).environment
                for (t in plan.carriersOfTrait(i)) {
                    withClue("root=${t.name} (alone)") {
                        activationCells(envAlone, universe.roots[t.index], extHandle) shouldBe null
                    }
                }

                // A rule headed by the same trait, with an empty body of activation, activates the extension. The rule
                // headed by the extension then supplies the leaf on every carrier.
                val activator = FamilyContribution(FamilyContributor("activator", "settings"), listOf(FamilyRule(plan.traitHeads(i), "${plan.extName(i)} { }")))
                val envActive = resolveSpelled(universe, listOf(typeOnly, activator), spelling).environment
                for (t in plan.carriersOfTrait(i)) {
                    val cells = activationCells(envActive, universe.roots[t.index], extHandle)
                    withClue("root=${t.name} (active)") {
                        cells shouldNotBe null
                        (scalarCellOutcome(cells!!["flag"]) as LeafOutcome.Scalar).value shouldBe "typeVal"
                    }
                }
            }
        }

        test("L8b — a per-target contribution beats a type-scope one REGARDLESS of head rank (same contributor)") {
            checkAll(100, arbSchemaFamilyPlan, arbHeadSpellingAssignment) { plan, spelling ->
                val universe = FamilyUniverse.build(plan)
                val i = plan.traitsWithCarriers().first()
                val single = FamilyContribution(
                    FamilyContributor("single", "settings"),
                    listOf(
                        // At the type scope of the extension, with the more specific rank, `RANK_EXTENSION`.
                        FamilyRule(plan.extHeads(i), "flag \"typeScopeVal\""),
                        // At the step of the activation, with the least specific rank, `RANK_TRAIT`.
                        FamilyRule(plan.traitHeads(i), "${plan.extName(i)} { flag \"perTargetVal\" }"),
                    ),
                )
                val env = resolveSpelled(universe, listOf(single), spelling).environment
                val t = plan.carriersOfTrait(i).first()
                val cells = activationCells(env, universe.roots[t.index], universe.extensions[i])
                withClue("root=${t.name}") {
                    cells shouldNotBe null
                    (scalarCellOutcome(cells!!["flag"]) as LeafOutcome.Scalar).value shouldBe "perTargetVal"
                }
            }
        }

        test("L8c — within type-scope, an ext-headed rule outranks a default on a trait the extension carries") {
            checkAll(100, arbSchemaFamilyPlan, arbHeadSpellingAssignment) { plan, spelling ->
                val universe = FamilyUniverse.build(plan)
                val carriedIdx = plan.ext0CarriedTrait
                val single = FamilyContribution(
                    FamilyContributor("single", "settings"),
                    listOf(
                        // Headed by the trait that `ext0` carries, whose fan-out includes `ext0`, with the rank
                        // `RANK_TRAIT`.
                        FamilyRule(plan.traitHeads(carriedIdx), "carried$carriedIdx \"traitVal\""),
                        // Headed by `ext0`, with the more specific rank `RANK_EXTENSION`
                        // (`docs/specs/composable-defaults-spec.md` §7).
                        FamilyRule(plan.extHeads(0), "carried$carriedIdx \"extVal\""),
                    ),
                )
                val env = resolveSpelled(universe, listOf(single), spelling).environment
                val cell = env.entries()[universe.extensions[0]]?.get("carried$carriedIdx")
                (scalarCellOutcome(cell) as LeafOutcome.Scalar).value shouldBe "extVal"
            }
        }

        test("L8d — container leaf: type-scope append, per-target append, config append all survive least-specific-first") {
            checkAll(100, arbSchemaFamilyPlan, arbHeadSpellingAssignment) { plan, spelling ->
                val universe = FamilyUniverse.build(plan)
                val i = plan.traitsWithCarriers().first()
                val t = plan.carriersOfTrait(i).first()
                val single = FamilyContribution(
                    FamilyContributor("single", "settings"),
                    listOf(
                        FamilyRule(plan.extHeads(i), "items { append [\"ts\"] }"),
                        FamilyRule(plan.traitHeads(i), "${plan.extName(i)} { items { append [\"pt\"] } }"),
                    ),
                )
                val resolution = resolveSpelled(universe, listOf(single), spelling)
                val configSource = "${t.blockName} { ${plan.extName(i)} { items { append [\"cfg\"] } } }\n"
                val result = FamilyRunner.evaluate(universe, resolution, configSource)

                withClue("errors=${result.errors}") { result.errors shouldBe emptyList() }
                val extRecord = result.definition!!.record.activeExtensions.first { it.blockName == plan.extName(i) }.record
                val itemsValue = extRecord.properties.first { it.name == "items" }.value as EffectiveComposedList
                val values = itemsValue.elements.map { ((it.value as EffectivePrimitive).value as PrimitiveValue.Str).v }
                withClue("t=${t.name}") { values shouldBe listOf("ts", "pt", "cfg") }
            }
        }
    }

    context("L9 — placement-completeness metamorphic (spec §7 Records)") {

        test("L9 hand case — a rule writing a SUBSET of ReqRec defers missing-required to the projected instance") {
            val plan = SchemaFamilyPlan(2, listOf(RootSpec(0, setOf(0, 1)), RootSpec(1, emptySet())))
            val universe = FamilyUniverse.build(plan)
            val rule = FamilyContribution(FamilyContributor("settings", "settings"), listOf(FamilyRule(plan.recordHeads("ReqRec"), "req2 \"partial\"")))
            val resolution = FamilyRunner.resolve(universe, listOf(rule))
            withClue("rule validation") { resolution.environment.errors shouldBe emptyList() }

            // No `req` is written in `t0 { }`, and nothing materializes it.
            val omit = FamilyRunner.evaluate(universe, resolution, "t0 { }\n")
            withClue("omit: ${omit.errors}") { mentionsMissingNeedOnReqRec(omit.errors) shouldBe false }

            // `req { }` materializes the record, and gives `need` no value.
            val emptyOpen = FamilyRunner.evaluate(universe, resolution, "t0 { req { } }\n")
            withClue("emptyOpen: ${emptyOpen.errors}") { mentionsMissingNeedOnReqRec(emptyOpen.errors) shouldBe true }

            val completed = FamilyRunner.evaluate(universe, resolution, "t0 { req { need \"filled\" } }\n")
            withClue("completed: ${completed.errors}") { mentionsMissingNeedOnReqRec(completed.errors) shouldBe false }
        }

        test("L9a — record-headed rule: the missing-required error appears/disappears exactly with completion") {
            checkAll(100, arbSchemaFamilyPlan, arbReqSubset, arbHeadSpellingAssignment) { plan, subset, spelling ->
                val universe = FamilyUniverse.build(plan)
                val t = plan.roots.first()
                val rule = FamilyContribution(FamilyContributor("settings", "settings"), listOf(FamilyRule(plan.recordHeads("ReqRec"), renderReqBody(subset))))
                // An empty subset renders `ReqRec { }`, which sets no cell. The law keeps the case, with its head in
                // no spelling, since a spelling would have nothing to compare (`resolveSpelled`).
                val resolution = resolveSpelled(universe, listOf(rule), if (subset.isEmpty()) HeadSpellingAssignment.BARE else spelling)
                withClue("subset=$subset rule validation") { resolution.environment.errors shouldBe emptyList() }

                val omit = FamilyRunner.evaluate(universe, resolution, "${t.blockName} { }\n")
                withClue("subset=$subset omit=${omit.errors}") { mentionsMissingNeedOnReqRec(omit.errors) shouldBe false }

                val emptyOpen = FamilyRunner.evaluate(universe, resolution, "${t.blockName} { req { } }\n")
                withClue("subset=$subset emptyOpen=${emptyOpen.errors}") {
                    mentionsMissingNeedOnReqRec(emptyOpen.errors) shouldBe ("need" !in subset)
                }

                val completed = FamilyRunner.evaluate(universe, resolution, "${t.blockName} { req { need \"filled\" } }\n")
                withClue("subset=$subset completed=${completed.errors}") { mentionsMissingNeedOnReqRec(completed.errors) shouldBe false }
            }
        }

        test("L9b — target-scoped nested rule forces presence: materialized even when config never opens 'req'") {
            checkAll(100, arbSchemaFamilyPlan, arbReqSubset, arbHeadSpellingAssignment) { plan, subset, spelling ->
                val universe = FamilyUniverse.build(plan)
                val t = plan.roots.first()
                val rule = FamilyContribution(FamilyContributor("settings", "settings"), listOf(FamilyRule(plan.rootHeads(t.index), "req { ${renderReqBody(subset)} }")))
                val resolution = resolveSpelled(universe, listOf(rule), spelling)
                withClue("subset=$subset rule validation") { resolution.environment.errors shouldBe emptyList() }

                // `req` is not written in the configuration, and the rule's presence materializes it.
                val result = FamilyRunner.evaluate(universe, resolution, "${t.blockName} { }\n")
                withClue("subset=$subset result=${result.errors}") {
                    mentionsMissingNeedOnReqRec(result.errors) shouldBe ("need" !in subset)
                }

                val completed = FamilyRunner.evaluate(universe, resolution, "${t.blockName} { req { need \"filled\" } }\n")
                withClue("subset=$subset completed=${completed.errors}") { mentionsMissingNeedOnReqRec(completed.errors) shouldBe false }
            }
        }
    }
})
