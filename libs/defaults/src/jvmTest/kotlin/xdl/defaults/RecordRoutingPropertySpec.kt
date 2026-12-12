package xdl.defaults

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.frequency
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlin.random.Random

// region The plans of L2
// One environment, with a subset of the leaves of `res` to write in the configuration.

private val ALL_RES_PATHS = setOf(LeafPath.RES_N1, LeafPath.RES_N2, LeafPath.RES_TAGS)

private val arbEnvironmentAndSplit: Arb<Triple<List<ContributorMeta>, List<RulePlan>, List<Assignment>>> =
    arbContributors.flatMap { contributors ->
        // A tie of two rules of one contributor is the same in the three configurations of L2, since they share one
        // list of rules.
        Arb.bind(arbRulesFor(contributors), arbAssignmentsFor(ALL_RES_PATHS, 0..ALL_RES_PATHS.size)) { rules, subset -> Triple(contributors, rules, subset) }
    }
// endregion

// region The added rule of L4
// A rule of a new contributor, in which a leaf of `ext` is written.

private val arbAddedExtRule: Arb<Pair<ContributorMeta, RulePlan>> = Arb.bind(
    arbRuleHead,
    arbAssignmentsFor(setOf(LeafPath.EXT_FLAG, LeafPath.EXT_ITEMS), 1..2),
    Arb.element(ROUTING_LAYER_POOL),
) { head, assigns, layer ->
    val meta = ContributorMeta("added", layer)
    meta to RulePlan(meta.id, head, assigns)
}
// endregion

// region The cases of L6
// One pattern of two or three contributions, which renders at `u` and at the key `k1` of `umap`.

private data class ParityCase(val contributors: List<ContributorMeta>, val branches: List<BranchPlan>)

private val PARITY_POOL = listOf("p1", "p2", "p3")

private val arbParityCase: Arb<ParityCase> = Arb.bind(Arb.int(2..3), Arb.boolean()) { n, useBranchA -> n to useBranchA }
    .flatMap { (n, useBranchA) ->
        val arbLeafValue = Arb.element(VALUE_ALPHABET).map { it as String? }
        val arbSameKindBranch: Arb<BranchPlan> =
            if (useBranchA) Arb.bind(arbLeafValue, arbLeafValue) { a, b -> BranchPlan.A(a, b) }
            else Arb.bind(arbLeafValue, arbLeafValue) { a, b -> BranchPlan.B(a, b) }
        // Most slots write one branch, with values drawn apart, so that their leaves agree at times and conflict at
        // others. The other slots draw any branch, for a switch of branch and its poison.
        val arbSlot: Arb<BranchPlan> = Arb.frequency(80 to arbSameKindBranch, 20 to arbBranchPlan)
        Arb.bind(
            Arb.list(Arb.element(ROUTING_LAYER_POOL), n..n),
            Arb.list(arbSlot, n..n),
            Arb.boolean(),
        ) { layers, branches, addAuthority ->
            val contributors = (0 until n).map { i -> ContributorMeta(PARITY_POOL[i], layers[i]) }.toMutableList()
            // With three contributors, this is the shape of the test of the authority-dominated third contributor
            // below, whose third contributor is incomparable to the other two.
            if (addAuthority && n >= 2) contributors[1] = contributors[1].copy(dependsOn = listOf(contributors[0].id))
            ParityCase(contributors, branches)
        }
    }

private fun scalarPlaneScenario(case: ParityCase): ScenarioPlan {
    val rules = case.contributors.zip(case.branches).map { (c, b) -> RulePlan(c.id, RuleHead.MAIN, listOf(UnionAssignment(LeafPath.U, b))) }
    return ScenarioPlan(case.contributors, rules, ConfigPlan(emptyList()))
}

private fun mapPlaneScenario(case: ParityCase): ScenarioPlan {
    val rules = case.contributors.zip(case.branches).map { (c, b) -> RulePlan(c.id, RuleHead.MAIN, listOf(UnionAssignment(LeafPath.UMAP_K1, b))) }
    return ScenarioPlan(case.contributors, rules, ConfigPlan(emptyList()))
}
// endregion

/**
 * Property tests of how defaults route through nested records, extensions and union branches over one fixed schema
 * (`docs/specs/composable-defaults-spec.md` §7 and §7.2). `CompositionPropertySpec` tests the fold of a container
 * cell. `RecordRoutingPropertyHarness.kt` holds the schema, the plans and the extraction of the outcomes.
 */
class RecordRoutingPropertySpec : FunSpec({

    context("L1 — routing homomorphism (leaf independence)") {
        // For each leaf `p` that the plan writes, a reduced plan keeps only the writes to `p`. It drops the rules in
        // which `p` is not written. The writes to `p` keep their contributors, layers, heads and values. The outcome of
        // `p` must not change (`docs/specs/composable-defaults-spec.md` §7).

        test("L1 — leaf independence: deleting sibling leaf writes never changes a leaf's own outcome") {
            checkAll(200, arbScenarioPlan) { plan ->
                val full = OutcomeExtractor.extract(RecordRoutingRunner.run(plan))
                val touchedPaths = (plan.rules.flatMap { r -> r.assignments.map { it.path } } + plan.config.assignments.map { it.path }).toSet()

                for (p in touchedPaths) {
                    val reducedRules = plan.rules.mapNotNull { r ->
                        val kept = r.assignments.filter { it.path == p }
                        if (kept.isEmpty()) null else r.copy(assignments = kept)
                    }
                    val reducedConfig = plan.config.copy(assignments = plan.config.assignments.filter { it.path == p })
                    val reduced = ScenarioPlan(plan.contributors, reducedRules, reducedConfig)

                    val reducedOutcome = OutcomeExtractor.extract(RecordRoutingRunner.run(reduced))
                    withClue("plan=$plan leaf=$p") {
                        reducedOutcome.leaves.getValue(p) shouldBe full.leaves.getValue(p)
                    }
                }
            }
        }
    }

    context("L2 — AP2 sibling frame") {
        // The test runs three configurations against one environment. A subset of the leaves of `res` is written in
        // `withS`, `res { }` is written in `empty`, and `omit` leaves `res` out. A leaf outside the subset has the same
        // outcome in `withS` and in `empty` (`docs/specs/composable-defaults-spec.md` §7). The test compares `omit`
        // only when `res` is written in a rule, which makes it present. Otherwise `omit` and `empty` differ in the
        // presence of `res`.

        test("L2 — AP2 sibling frame: siblings the config omits inherit their composed defaults") {
            checkAll(200, arbEnvironmentAndSplit) { (contributors, rules, subsetAssignments) ->
                val sPaths = subsetAssignments.map { it.path }.toSet()

                val withS = OutcomeExtractor.extract(RecordRoutingRunner.run(ScenarioPlan(contributors, rules, ConfigPlan(subsetAssignments))))
                val empty = OutcomeExtractor.extract(
                    RecordRoutingRunner.run(ScenarioPlan(contributors, rules, ConfigPlan(emptyList(), forcePresence = setOf(Group.RES)))),
                )

                for (p in ALL_RES_PATHS - sPaths) {
                    withClue("contributors=$contributors rules=$rules leaf=$p") {
                        withS.leaves.getValue(p) shouldBe empty.leaves.getValue(p)
                    }
                }

                val rulesForceResPresence = rules.any { r -> r.assignments.any { it.path in ALL_RES_PATHS } }
                if (rulesForceResPresence) {
                    val omit = OutcomeExtractor.extract(RecordRoutingRunner.run(ScenarioPlan(contributors, rules, ConfigPlan(emptyList()))))
                    for (p in ALL_RES_PATHS) {
                        withClue("contributors=$contributors rules=$rules leaf=$p") {
                            omit.leaves.getValue(p) shouldBe empty.leaves.getValue(p)
                        }
                    }
                }
            }
        }
    }

    context("L3 — source-order shuffle invariance") {
        // L3a to L3c shuffle the assignments of each rule body, those of the configuration, and the rules. L3d runs a
        // plan against the schema in two orders of its declarations (`ROUTING_SCHEMA_TEXT_DECLS_SHUFFLED`).

        test("L3a/b/c — shuffling assignment/rule order never changes the outcome") {
            // Deliberate: the shuffles draw from a `Random` seeded by a generated `Long`, and not from the global
            // `Random`, so that a failure replays from the seed of Kotest.
            checkAll(200, arbScenarioPlan, Arb.long()) { plan, seed ->
                val random = Random(seed)
                val base = OutcomeExtractor.extract(RecordRoutingRunner.run(plan))

                val shuffledWithinRules = plan.copy(rules = plan.rules.map { it.copy(assignments = it.assignments.shuffled(random)) })
                withClue("seed=$seed shuffledWithinRules=$shuffledWithinRules") {
                    OutcomeExtractor.extract(RecordRoutingRunner.run(shuffledWithinRules)).leaves shouldBe base.leaves
                }

                val shuffledConfig = plan.copy(config = plan.config.copy(assignments = plan.config.assignments.shuffled(random)))
                withClue("seed=$seed shuffledConfig=$shuffledConfig") {
                    OutcomeExtractor.extract(RecordRoutingRunner.run(shuffledConfig)).leaves shouldBe base.leaves
                }

                val shuffledRuleOrder = plan.copy(rules = plan.rules.shuffled(random))
                withClue("seed=$seed shuffledRuleOrder=$shuffledRuleOrder") {
                    OutcomeExtractor.extract(RecordRoutingRunner.run(shuffledRuleOrder)).leaves shouldBe base.leaves
                }
            }
        }

        test("L3d — top-level schema declaration order never changes the outcome") {
            checkAll(30, arbScenarioPlan) { plan ->
                val primary = OutcomeExtractor.extract(RecordRoutingRunner.run(plan, RoutingUniverse.PRIMARY), RoutingUniverse.PRIMARY)
                val shuffled = OutcomeExtractor.extract(RecordRoutingRunner.run(plan, RoutingUniverse.DECL_SHUFFLED), RoutingUniverse.DECL_SHUFFLED)
                shuffled.leaves shouldBe primary.leaves
                shuffled.extActive shouldBe primary.extActive
                shuffled.definitionPresent shouldBe primary.definitionPresent
            }
        }
    }

    context("L4 — activation monotonicity") {
        // A plan gains a rule of a new contributor, in which a leaf of `ext` is written. The new contributor makes the
        // rule an addition, and not a change to a rule of the plan. It must deactivate no extension, and change no leaf
        // that is not written in it.

        test("L4 — activation monotonicity: adding an extension-mentioning rule never regresses anything else") {
            checkAll(200, arbScenarioPlan, arbAddedExtRule) { plan, (addedContributor, addedRule) ->
                val before = OutcomeExtractor.extract(RecordRoutingRunner.run(plan))

                val after = OutcomeExtractor.extract(
                    RecordRoutingRunner.run(plan.copy(contributors = plan.contributors + addedContributor, rules = plan.rules + addedRule)),
                )

                if (before.extActive) after.extActive shouldBe true

                val touchedByAddition = addedRule.assignments.map { it.path }.toSet()
                for (path in LeafPath.entries) {
                    if (path !in touchedByAddition) {
                        withClue("plan=$plan addedRule=$addedRule leaf=$path") {
                            after.leaves.getValue(path) shouldBe before.leaves.getValue(path)
                        }
                    }
                }
            }
        }
    }

    context("L6 — plane parity (the differential)") {
        // The rule of a union value (`docs/specs/composable-defaults-spec.md` §7) is reached at two positions, the
        // property `u` and a value of `umap`. The test writes one pattern of contributions at each, with the same
        // contributors, layers, authority and heads. The two planes must agree on the poison, the branch and the
        // leaves.

        test("L6 — plane parity: scalar union property vs [K:U] map value agree on branch/poison/merge") {
            checkAll(200, arbParityCase) { case ->
                // The lookup of branch leaves is right here, since each run writes `u` or `umap.k1`, and not both
                // (`OutcomeExtractor.extract`).
                val a = OutcomeExtractor.extract(RecordRoutingRunner.run(scalarPlaneScenario(case)), enrichUnionBranchLeaves = true).leaves.getValue(LeafPath.U)
                val b = OutcomeExtractor.extract(RecordRoutingRunner.run(mapPlaneScenario(case)), enrichUnionBranchLeaves = true).leaves.getValue(LeafPath.UMAP_K1)

                // Every contributor writes the leaf, and the cell lookup reads a poisoned one (`OutcomeExtractor`).
                withClue("case=$case a=$a b=$b") {
                    a shouldNotBe LeafOutcome.Absent
                    b shouldNotBe LeafOutcome.Absent
                }

                val aPoisoned = a is LeafOutcome.Poisoned
                val bPoisoned = b is LeafOutcome.Poisoned
                withClue("case=$case a=$a b=$b") {
                    aPoisoned shouldBe bPoisoned
                }

                if (!aPoisoned && !bPoisoned) {
                    val ua = a as LeafOutcome.UnionValue
                    val ub = b as LeafOutcome.UnionValue
                    withClue("case=$case a=$a b=$b") {
                        ua.branch shouldBe ub.branch
                    }
                    if (ua.branch == "Scalar") {
                        withClue("case=$case a=$a b=$b") { ua.scalarValue shouldBe ub.scalarValue }
                    } else {
                        withClue("case=$case a=$a b=$b") { ua.leaves shouldBe ub.leaves }
                    }
                }
            }
        }
    }

    context("L6 parity — the authority-dominated third contributor") {
        // Three contributors of one layer write one leaf of one branch. `p1` writes "c", `p2` writes "b" and depends on
        // `p1`, and `p3` writes "b" with no edge. The leaf must be "b", with no poison
        // (`docs/specs/composable-defaults-spec.md` §6.4). See `compareBackers` in `ContainerCellComposer.kt` for the
        // map `umap`.
        test("L6 parity: an authority-dominated 3rd incomparable agreeing contributor dissolves the " +
            "conflict on BOTH the scalar `u` plane and the [K:U] map plane (spec §6.4's escape)") {
            val p1 = ContributorMeta("p1", "settings")
            val p2 = ContributorMeta("p2", "settings", dependsOn = listOf("p1")) // dominates p1
            val p3 = ContributorMeta("p3", "settings") // incomparable to both p1 and p2
            val branches = listOf(BranchPlan.A(ax = "c", ay = null), BranchPlan.A(ax = "b", ay = null), BranchPlan.A(ax = "b", ay = null))
            val case = ParityCase(listOf(p1, p2, p3), branches)

            val scalarOutcome = OutcomeExtractor.extract(RecordRoutingRunner.run(scalarPlaneScenario(case)), enrichUnionBranchLeaves = true)
                .leaves.getValue(LeafPath.U)
            val mapOutcome = OutcomeExtractor.extract(RecordRoutingRunner.run(mapPlaneScenario(case)), enrichUnionBranchLeaves = true)
                .leaves.getValue(LeafPath.UMAP_K1)

            val expected = LeafOutcome.UnionValue(
                provenance = ProvKey.UserDefault("settings", "root main"),
                branch = "BranchA",
                scalarValue = null,
                leaves = mapOf("ax" to LeafOutcome.Scalar(ProvKey.UserDefault("settings", "root main"), "b")),
            )
            withClue("scalarOutcome=$scalarOutcome") { scalarOutcome shouldBe expected }
            withClue("mapOutcome=$mapOutcome") { mapOutcome shouldBe expected }
        }
    }

    context("L6 parity — a losing record branch's leaf conflict survives a branch flip") {
        // `BranchA` is written in two rules of one contributor at one rank, and they disagree on `ax`. A higher or
        // incomparable contributor writes `BranchB`, and `BranchA` is written again in the configuration, which
        // materializes the conflict (`docs/specs/composable-defaults-spec.md` §6.4, §7 and §12.6). Both planes must
        // poison `ax`, in both orders of the rules.
        test("L6 parity: a losing record branch's same-rank leaf conflict poisons on BOTH planes " +
            "when config flips the branch back, both input orders (spec §6.4/§7)") {
            val c1 = ContributorMeta("c1", "settings")
            val c3 = ContributorMeta("c3", "project")
            val c2 = ContributorMeta("c2", "settings") // incomparable to c1 (same layer, no edge)

            fun check(plans: Map<String, ScenarioPlan>, path: LeafPath) {
                for ((name, plan) in plans) {
                    for (rules in listOf(plan.rules, plan.rules.reversed())) {
                        val outcome = OutcomeExtractor
                            .extract(RecordRoutingRunner.run(plan.copy(rules = rules)), enrichUnionBranchLeaves = true)
                            .leaves.getValue(path)
                        withClue("case=$name path=$path rules=$rules outcome=$outcome") {
                            val u = outcome.shouldBeInstanceOf<LeafOutcome.UnionValue>()
                            u.branch shouldBe "BranchA"
                            u.leaves.getValue("ax").shouldBeInstanceOf<LeafOutcome.Poisoned>()
                            u.leaves.getValue("ay") shouldBe LeafOutcome.Scalar(ProvKey.Config, "a")
                        }
                    }
                }
            }

            // A switch of branch by `c3`, at the higher layer `project`.
            fun higherSwitch(path: LeafPath) = ScenarioPlan(
                listOf(c1, c3),
                listOf(
                    RulePlan("c1", RuleHead.MAIN, listOf(UnionAssignment(path, BranchPlan.A(ax = "a", ay = "c")))),
                    RulePlan("c1", RuleHead.MAIN, listOf(UnionAssignment(path, BranchPlan.A(ax = "c", ay = "c")))),
                    RulePlan("c3", RuleHead.MAIN, listOf(UnionAssignment(path, BranchPlan.B(bx = "c", by = null)))),
                ),
                ConfigPlan(listOf(UnionAssignment(path, BranchPlan.A(ax = null, ay = "a")))),
            )
            // A switch of branch by `c2`, which is incomparable to `c1`. The configuration's `BranchA` dissolves the
            // poison of the branch, and leaves the conflict on `ax`, which is not written in it.
            fun incomparableSwitch(path: LeafPath) = ScenarioPlan(
                listOf(c1, c2),
                listOf(
                    RulePlan("c1", RuleHead.MAIN, listOf(UnionAssignment(path, BranchPlan.A(ax = "a", ay = null)))),
                    RulePlan("c1", RuleHead.MAIN, listOf(UnionAssignment(path, BranchPlan.A(ax = "c", ay = null)))),
                    RulePlan("c2", RuleHead.MAIN, listOf(UnionAssignment(path, BranchPlan.B(bx = "b", by = null)))),
                ),
                ConfigPlan(listOf(UnionAssignment(path, BranchPlan.A(ax = null, ay = "a")))),
            )

            check(mapOf("higher-switch-scalar-plane" to higherSwitch(LeafPath.U)), LeafPath.U)
            check(mapOf("higher-switch-map-plane" to higherSwitch(LeafPath.UMAP_K1)), LeafPath.UMAP_K1)
            check(mapOf("incomparable-switch-scalar-plane" to incomparableSwitch(LeafPath.U)), LeafPath.U)
            check(mapOf("incomparable-switch-map-plane" to incomparableSwitch(LeafPath.UMAP_K1)), LeafPath.UMAP_K1)
        }
    }

    context("L6 same-rank intra-contributor tie") {
        // One contributor writes one union leaf with two rules headed `main`, at one rank. The two are incomparable
        // (`compareSingle` in `ContainerCellComposer.kt`), and disagree. The leaf must poison on both planes, in both
        // orders of the rules (`docs/specs/composable-defaults-spec.md` §12.6).
        test("L6 same-rank intra-contributor tie: a disagreeing pair poisons on BOTH planes, both input orders") {
            val p = ContributorMeta("p", "settings")
            val ruleA = RulePlan(p.id, RuleHead.MAIN, listOf(UnionAssignment(LeafPath.U, BranchPlan.A(ax = "c", ay = null))))
            val ruleB = RulePlan(p.id, RuleHead.MAIN, listOf(UnionAssignment(LeafPath.U, BranchPlan.A(ax = "d", ay = null))))
            val mapRuleA = RulePlan(p.id, RuleHead.MAIN, listOf(UnionAssignment(LeafPath.UMAP_K1, BranchPlan.A(ax = "c", ay = null))))
            val mapRuleB = RulePlan(p.id, RuleHead.MAIN, listOf(UnionAssignment(LeafPath.UMAP_K1, BranchPlan.A(ax = "d", ay = null))))

            for ((rules, path) in listOf(
                listOf(ruleA, ruleB) to LeafPath.U,
                listOf(ruleB, ruleA) to LeafPath.U,
                listOf(mapRuleA, mapRuleB) to LeafPath.UMAP_K1,
                listOf(mapRuleB, mapRuleA) to LeafPath.UMAP_K1,
            )) {
                val plan = ScenarioPlan(listOf(p), rules, ConfigPlan(emptyList()))
                val outcome = OutcomeExtractor.extract(RecordRoutingRunner.run(plan), enrichUnionBranchLeaves = true).leaves.getValue(path)
                withClue("rules=$rules path=$path outcome=$outcome") {
                    if (outcome is LeafOutcome.UnionValue) {
                        // `BranchA` is written in both rules, and only `ax` poisons
                        // (`docs/specs/composable-defaults-spec.md` §6.4). At the property `u`, the cell lookup reads
                        // the poison (`OutcomeExtractor`).
                        outcome.leaves.getValue("ax").shouldBeInstanceOf<LeafOutcome.Poisoned>()
                    } else {
                        outcome.shouldBeInstanceOf<LeafOutcome.Poisoned>()
                    }
                }
            }
        }
    }

    context("L10 — head spelling") {
        // Each plan runs again with its heads in the spellings of a generated assignment (`headSpellings`,
        // `HOST_SPELLINGS`). The outcome and the environment (`environmentPrint`) must be those of the run with no
        // spelling (`docs/specs/defaults-as-typed-data.md` §3.1).

        test("L10 — head spelling: bare, type-name and qualified heads route identically") {
            checkAll(200, arbScenarioPlan, arbHeadSpellingAssignment) { plan, spelling ->
                val bare = RecordRoutingRunner.run(plan)
                val spelled = RecordRoutingRunner.run(plan, spelling = spelling)
                withClue("plan=$plan spelling=$spelling") {
                    // A leaf is written in every generated rule. An empty environment would pass the comparison below
                    // with no routing to compare.
                    bare.environment.isEmpty shouldBe false
                    OutcomeExtractor.extract(spelled) shouldBe OutcomeExtractor.extract(bare)
                    environmentPrint(spelled.environment) shouldBe environmentPrint(bare.environment)
                }
            }
        }
    }
})
