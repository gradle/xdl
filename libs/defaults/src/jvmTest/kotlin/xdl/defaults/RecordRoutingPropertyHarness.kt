package xdl.defaults

// The harness of `RecordRoutingPropertySpec`, the property tests of how defaults route through records, extensions
// and union branches over a fixed schema (`docs/specs/composable-defaults-spec.md` §7 and §7.2). Kotest generates and
// shrinks plans, never source text. `renderContributorDoc` and `renderConfig` render a plan as documents, which
// `DefaultsComposer` and `Evaluator.evaluate` read. `OutcomeExtractor` reduces each run to the outcome of each leaf,
// which the laws compare as data and not as a dump. `RoutingSchemaFamily.kt` holds the harness of the laws that vary
// the schema.

import io.kotest.property.Arb
import io.kotest.property.Shrinker
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.frequency
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.shuffle
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.ActivationPath
import xdl.eval.Step
import xdl.eval.CleanMapEntry
import xdl.eval.CompositionOrigin
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveExtension
import xdl.eval.EffectiveList
import xdl.eval.EffectiveMap
import xdl.eval.EffectivePoison
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.EvaluationResult
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.PoisonedCell
import xdl.eval.PrimitiveValue
import xdl.eval.Provenance
import xdl.eval.PoisonedMapEntry
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.SchemaRegistry
import xdl.eval.ContainerOrigin
import xdl.eval.ContainerPoison
import xdl.eval.DefaultsCell
import xdl.eval.ListComposedCell
import xdl.eval.MapComposedCell
import xdl.eval.RecordPresenceCell
import xdl.eval.ResolvedDefault
import xdl.eval.UnionCell
import xdl.eval.poisonPathKey
import xdl.eval.renderScopeLabel
import xdl.eval.renderTypeName

// region The fixed schema universe
/**
 * The schema of the routing tests. `umap` holds the union `U` as a map value, so that L6 writes one pattern of
 * contributions at `u` and at a key of `umap`.
 */
const val ROUTING_SCHEMA_TEXT = """
package routing

trait Jvmable { placeholder: Bool? }

record Res {
  n1: String?
  n2: String?
  tags: [String]?
}

record BranchA {
  ax: String?
  ay: String?
}

record BranchB {
  bx: String?
  by: String?
}

type U = BranchA | BranchB | String

extension ext for Jvmable {
  ext {
    flag: String?
    items: [String]?
  }
}

root Main with Jvmable {
  main {
    res: Res?
    u: U?
    umap: [String: U]?
  }
}

root Host {
  host {
    defaults: [default]?
  }
}
"""

/**
 * The declarations of [ROUTING_SCHEMA_TEXT] in another order, for the law that the order of the declarations changes
 * no outcome (L3d). The two texts hold the same declarations, each verbatim. A declaration in one text only would
 * narrow the check with no failure.
 */
const val ROUTING_SCHEMA_TEXT_DECLS_SHUFFLED = """
package routing

root Main with Jvmable {
  main {
    res: Res?
    u: U?
    umap: [String: U]?
  }
}

record BranchB {
  bx: String?
  by: String?
}

extension ext for Jvmable {
  ext {
    flag: String?
    items: [String]?
  }
}

root Host {
  host {
    defaults: [default]?
  }
}

type U = BranchA | BranchB | String

record Res {
  n1: String?
  n2: String?
  tags: [String]?
}

trait Jvmable { placeholder: Bool? }

record BranchA {
  ax: String?
  ay: String?
}
"""

/**
 * A built schema of the routing tests: its registry, and the declarations at which [OutcomeExtractor] reads cells. A
 * cell lookup takes the declarations of the registry against which the run resolved the environment, since the resolved
 * declarations compare by identity ([ResolvedRoot.equals]).
 */
class RoutingUniverse private constructor(
    val registry: SchemaRegistry,
    val mainRoot: ResolvedRoot,
    val resRecord: ResolvedRecord,
    val branchA: ResolvedRecord,
    val branchB: ResolvedRecord,
    val extResolved: ResolvedExtension,
) {
    companion object {
        val PRIMARY: RoutingUniverse = build(ROUTING_SCHEMA_TEXT)
        val DECL_SHUFFLED: RoutingUniverse = build(ROUTING_SCHEMA_TEXT_DECLS_SHUFFLED)

        private fun build(text: String): RoutingUniverse {
            val built = SchemaRegistry.build(listOf(NamedSchema("schema.xdls", text)))
            check(built is RegistryBuildResult.Built) { "routing universe schema failed to build: $built" }
            val r = built.registry
            return RoutingUniverse(
                registry = r,
                mainRoot = r.rootsWithSimpleName("Main").single(),
                resRecord = r.recordsWithSimpleName("Res").single(),
                branchA = r.recordsWithSimpleName("BranchA").single(),
                branchB = r.recordsWithSimpleName("BranchB").single(),
                extResolved = r.extensionsWithSimpleName("ext").single(),
            )
        }
    }
}
// endregion

// region Plans
// The plans that Kotest generates and shrinks, each write addressed to a leaf.

/** The leaves that a plan writes and an outcome reads. */
enum class LeafPath { RES_N1, RES_N2, RES_TAGS, EXT_FLAG, EXT_ITEMS, U, UMAP_K1, UMAP_K2 }

/** The property of `main` that holds a [LeafPath], or that is one. */
enum class Group { RES, EXT, U, UMAP }

fun groupOf(path: LeafPath): Group = when (path) {
    LeafPath.RES_N1, LeafPath.RES_N2, LeafPath.RES_TAGS -> Group.RES
    LeafPath.EXT_FLAG, LeafPath.EXT_ITEMS -> Group.EXT
    LeafPath.U -> Group.U
    LeafPath.UMAP_K1, LeafPath.UMAP_K2 -> Group.UMAP
}

enum class ListOp(val keyword: String) { APPEND("append"), PREPEND("prepend") }

/** A value of the union `U`, which renders the same at `u` and as a value of `umap`, so that L6 compares one value. */
sealed interface BranchPlan {
    data class Scalar(val value: String) : BranchPlan
    data class A(val ax: String?, val ay: String?) : BranchPlan
    data class B(val bx: String?, val by: String?) : BranchPlan
}

/** A write of one leaf, whose case follows the type of its [path]. [LEGAL_PATHS_FOR_HEAD] gives the paths of a head. */
sealed interface Assignment {
    val path: LeafPath
}

data class ScalarAssignment(override val path: LeafPath, val value: String) : Assignment
data class ContainerAssignment(override val path: LeafPath, val op: ListOp, val values: List<String>) : Assignment
data class UnionAssignment(override val path: LeafPath, val branch: BranchPlan) : Assignment

/**
 * The head of a generated rule: [MAIN], the root `Main`, which reaches every leaf, or [TRAIT], `Jvmable`, which reaches
 * only those of `ext`. Both reach the cells of `ext` on `Main`, one by the root and one by the trait.
 *
 * Deliberate: two heads, and not a head of every kind, such as `Res` or `BranchA`. The two reach the cells of `ext` in
 * two ways, with fewer combinations to generate.
 */
enum class RuleHead { MAIN, TRAIT }

val LEGAL_PATHS_FOR_HEAD: Map<RuleHead, Set<LeafPath>> = mapOf(
    RuleHead.MAIN to LeafPath.entries.toSet(),
    RuleHead.TRAIT to setOf(LeafPath.EXT_FLAG, LeafPath.EXT_ITEMS),
)

/**
 * A contributor of defaults. [id] is also its document name, [layer] a label of [RecordRoutingRunner.LAYERS], and
 * [dependsOn] the contributors that it depends on ([AuthorityOrder.reachability]).
 */
data class ContributorMeta(val id: String, val layer: String, val dependsOn: List<String> = emptyList())

/** A rule, `<head> { … }`, of the contributor [contributorId], a [ContributorMeta] of the same [ScenarioPlan]. */
data class RulePlan(val contributorId: String, val head: RuleHead, val assignments: List<Assignment>)

/**
 * The configuration, `main { … }`. [forcePresence] writes an empty block, such as `res { }`, for a group with no
 * assignment, which L2 compares with a group that the configuration leaves out.
 */
data class ConfigPlan(val assignments: List<Assignment>, val forcePresence: Set<Group> = emptySet())

data class ScenarioPlan(val contributors: List<ContributorMeta>, val rules: List<RulePlan>, val config: ConfigPlan)
// endregion

// region Rendering
// The source text of a plan.

private fun quoted(s: String): String = "\"$s\""

private fun renderBranch(b: BranchPlan): String = when (b) {
    is BranchPlan.Scalar -> quoted(b.value)
    is BranchPlan.A -> "BranchA { " + listOfNotNull(b.ax?.let { "ax ${quoted(it)}" }, b.ay?.let { "ay ${quoted(it)}" }).joinToString(" ") + " }"
    is BranchPlan.B -> "BranchB { " + listOfNotNull(b.bx?.let { "bx ${quoted(it)}" }, b.by?.let { "by ${quoted(it)}" }).joinToString(" ") + " }"
}

private fun fieldName(path: LeafPath): String = when (path) {
    LeafPath.RES_N1 -> "n1"
    LeafPath.RES_N2 -> "n2"
    LeafPath.RES_TAGS -> "tags"
    LeafPath.EXT_FLAG -> "flag"
    LeafPath.EXT_ITEMS -> "items"
    else -> error("no plain field name for $path")
}

private fun renderField(a: Assignment): String = when (a) {
    is ScalarAssignment -> "${fieldName(a.path)} ${quoted(a.value)}"
    is ContainerAssignment -> "${fieldName(a.path)} { ${a.op.keyword} [${a.values.joinToString(", ") { quoted(it) }}] }"
    is UnionAssignment -> when (a.path) {
        LeafPath.U -> "u ${renderBranch(a.branch)}"
        LeafPath.UMAP_K1 -> "k1: ${renderBranch(a.branch)}"
        LeafPath.UMAP_K2 -> "k2: ${renderBranch(a.branch)}"
        else -> error("not a union path: ${a.path}")
    }
}

/**
 * The text inside the braces of a body in which [assignments] are written. A group comes in the order of its first
 * assignment, so that a shuffle of [assignments] reorders the text, as L3 requires. [forcePresence] writes an empty
 * block for a group with no assignment.
 */
fun renderBody(assignments: List<Assignment>, forcePresence: Set<Group> = emptySet()): String {
    val byPath = assignments.associateBy { it.path }
    val groupsInOrder = LinkedHashSet<Group>()
    for (a in assignments) groupsInOrder += groupOf(a.path)
    groupsInOrder += forcePresence
    val parts = groupsInOrder.mapNotNull { g ->
        val pathsInGroup = assignments.map { it.path }.filter { groupOf(it) == g }
        when (g) {
            Group.RES -> "res { " + pathsInGroup.joinToString(" ") { renderField(byPath.getValue(it)) } + " }"
            Group.EXT -> "ext { " + pathsInGroup.joinToString(" ") { renderField(byPath.getValue(it)) } + " }"
            // The keys of the `put` are in the order of their paths, which a shuffle does not change. The order of the
            // keys of a map has a meaning (`docs/specs/map-ordering-spec.md` §1). Two incomparable orders would poison
            // the map, which the laws of routing do not test.
            Group.UMAP -> "umap { put [" + pathsInGroup.distinct().sortedBy { it.ordinal }.joinToString(", ") { renderField(byPath.getValue(it)) } + "] }"
            Group.U -> if (pathsInGroup.isEmpty()) null else renderField(byPath.getValue(LeafPath.U))
        }
    }
    return parts.joinToString(" ")
}

/**
 * The spellings that name the declaration of [head] at a rule head (`docs/specs/defaults-as-typed-data.md` §3.1),
 * first the spelling that the other laws write. For `Main`, these are its block name, its declared name and its qname,
 * and not its qualified block name `routing.main`.
 */
fun headSpellings(head: RuleHead): List<String> = when (head) {
    RuleHead.MAIN -> listOf("main", "Main", "routing.Main")
    RuleHead.TRAIT -> listOf("Jvmable", "routing.Jvmable")
}

/**
 * The spellings of the head of a contributor's document, its block name and its qualified block name
 * (`docs/specs/root-block-names.md` §2.1). No other root of `routing` has the block name `host`.
 */
val HOST_SPELLINGS: List<String> = listOf("host", "routing.host")

fun renderRule(rule: RulePlan, headText: String = headSpellings(rule.head).first()): String =
    "$headText { ${renderBody(rule.assignments)} }"

/** The document of one contributor, `<host> { defaults [ … ] }`, around [ruleTexts]. */
fun renderContributorDoc(ruleTexts: List<String>, hostHead: String = HOST_SPELLINGS.first()): String {
    val body = ruleTexts.joinToString("\n    ")
    return "$hostHead {\n  defaults [\n    $body\n  ]\n}\n"
}

fun renderConfig(plan: ConfigPlan): String = "main { ${renderBody(plan.assignments, plan.forcePresence)} }\n"
// endregion

// region Running a plan through the real pipeline
data class RunOutcome(val environment: DefaultsEnvironment, val result: EvaluationResult)

/** The runner of a [ScenarioPlan] through [DefaultsComposer.resolve] and [Evaluator.evaluate]. */
object RecordRoutingRunner {
    /** The layer order of the golden scenarios (`HARNESS_LAYERS` in `DefaultsGoldenSpec.kt`). */
    val LAYERS = Layers.of(listOf("plugin", "settings", "project", "init").map(::LayerId))

    /**
     * The run of [plan] against [universe]. [spelling] picks the spelling of each rule head and each host head, and
     * its default writes the first spelling of each.
     */
    fun run(
        plan: ScenarioPlan,
        universe: RoutingUniverse = RoutingUniverse.PRIMARY,
        spelling: HeadSpellingAssignment = HeadSpellingAssignment.BARE,
    ): RunOutcome {
        val registry = universe.registry
        val dependsOn: Map<ContributorId, Set<ContributorId>> =
            plan.contributors.associate { c -> ContributorId(c.id) to c.dependsOn.mapTo(LinkedHashSet(), ::ContributorId) }
        val authority = AuthorityOrder.reachability(dependsOn)

        // With the index of each rule in the plan, which a choice of spelling reads.
        val rulesByContributor = plan.rules.withIndex().groupBy { it.value.contributorId }
        var spelledAny = false
        fun write(head: String, spellings: List<String>): String = head.also { if (it != spellings.first()) spelledAny = true }
        val contributions = plan.contributors.withIndex().flatMap { (ci, c) ->
            val rules = rulesByContributor[c.id].orEmpty()
            if (rules.isEmpty()) return@flatMap emptyList()
            val source = renderContributorDoc(
                rules.map { (ri, r) -> headSpellings(r.head).let { s -> renderRule(r, write(spelling.rule(ri, s), s)) } },
                write(spelling.host(ci, HOST_SPELLINGS), HOST_SPELLINGS),
            )
            val parsed = DataParser.parse(c.id, source)
            check(parsed is DataParseResult.Valid) { "contributor '${c.id}' failed to parse:\n$source\n$parsed" }
            DefaultsComposer.extract(c.id, parsed.file, registry)
                .map { input -> Contribution(LayerId(c.layer), ContributorId(c.id), input.documentName, input.rules) }
        }
        spelling.requireSpelled(spelledAny)
        val resolution = DefaultsComposer.resolve(contributions, LAYERS, authority, registry)

        val configSource = renderConfig(plan.config)
        val parsedConfig = DataParser.parse("config", configSource)
        check(parsedConfig is DataParseResult.Valid) { "config failed to parse:\n$configSource\n$parsedConfig" }

        val result = Evaluator.evaluate(
            registry, parsedConfig.file, parsedConfig.sourceMap,
            resolution.environment, resolution.ruleResolver,
        )
        return RunOutcome(resolution.environment, result)
    }
}
// endregion

// region Outcome extraction
// The outcome of each leaf, which every law compares.

/** The provenance of a value, with no location, since an unrelated assignment moves the locations of a render. */
sealed interface ProvKey {
    data object Config : ProvKey
    data object SchemaDefault : ProvKey
    data class UserDefault(val layer: String, val scopeLabel: String) : ProvKey
    data object Composed : ProvKey
}

sealed interface LeafOutcome {
    data object Absent : LeafOutcome
    data class Scalar(val provenance: ProvKey, val value: String) : LeafOutcome
    data class Container(val provenance: ProvKey, val elements: List<Pair<String, ProvKey>>) : LeafOutcome
    data class UnionValue(
        val provenance: ProvKey,
        val branch: String,
        val scalarValue: String?,
        val leaves: Map<String, LeafOutcome>,
    ) : LeafOutcome
    /**
     * A leaf, a cell or a map entry whose contributions conflict. It is equal to every [Poisoned], and carries
     * [contributors], [detail] and [tag] only for the message of a failure. The laws compare whether a leaf is
     * poisoned, and not the text of the poison, which differs for two reasons that are not about routing:
     *
     * - When three or more rules of one contributor at one rank conflict, `pairPoison` in `ContainerCellComposer.kt`
     *   names one pair. The pair depends on the order of the rules, and a shuffle of the rules (L3) changes the names
     *   of the contributors.
     * - The two planes word one conflict differently. A scalar cell has the detail of [PoisonedCell.detail], and a leaf
     *   of a map value that of [EffectivePoison.detail], which names its escapes
     *   (`docs/specs/composable-defaults-spec.md` §6.4). L6 compares the two planes.
     */
    class Poisoned(val contributors: List<String>, val detail: String, val tag: String) : LeafOutcome {
        override fun equals(other: Any?): Boolean = other is Poisoned
        override fun hashCode(): Int = Poisoned::class.hashCode()
        override fun toString(): String = "Poisoned(contributors=$contributors, tag=$tag, detail=$detail)"
    }
}

data class ScenarioOutcome(
    val definitionPresent: Boolean,
    val extActive: Boolean,
    val leaves: Map<LeafPath, LeafOutcome>,
    val evalErrorCount: Int,
    val evalWarningCount: Int,
    val envErrorCount: Int,
    val envWarningCount: Int,
)

/**
 * The reduction of a run to a [ScenarioOutcome], the outcome of each [LeafPath] and the counts of the diagnostics.
 *
 * For a leaf that the tree lacks, the extractor reads the cell at the leaf's rule path, and reports
 * [LeafOutcome.Poisoned] for a [PoisonedCell]. The tree leaves out a property whose cell is poisoned
 * (`docs/specs/effective-view.md` §3.6), where it keeps a poisoned leaf of a map value as an [EffectivePoison]. L6
 * compares the union property `u` and the map `umap`, and requires a poisoned outcome at each of them.
 */
object OutcomeExtractor {
    /**
     * The outcome of [outcome], read against [universe]. [enrichUnionBranchLeaves] turns on the cell lookup for the
     * leaves of a union branch, `ax` to `by`. It reads the cells at the branch step of `u` for any union value, since a
     * value of `umap` has no rule path. The lookup is then right only when no other [LeafPath] of the run writes that
     * branch. L6 writes one of `u` and `umap` in each run, and turns it on. In L1, a deleted write to another path of
     * the same branch would change what the lookup reports.
     */
    fun extract(
        outcome: RunOutcome,
        universe: RoutingUniverse = RoutingUniverse.PRIMARY,
        enrichUnionBranchLeaves: Boolean = false,
    ): ScenarioOutcome {
        val def = outcome.result.definition
        val mainRecord = def?.record
        val env = outcome.environment
        val leaves = LeafPath.entries.associateWith { path -> outcomeFor(path, mainRecord, env, universe, enrichUnionBranchLeaves) }
        return ScenarioOutcome(
            definitionPresent = def != null,
            extActive = mainRecord?.activeExtensions?.any { it.blockName == "ext" } == true,
            leaves = leaves,
            evalErrorCount = outcome.result.errors.size,
            evalWarningCount = outcome.result.warnings.size,
            envErrorCount = env.errors.size,
            envWarningCount = env.warnings.size,
        )
    }

    private fun outcomeFor(
        path: LeafPath, mainRecord: EffectiveRecord?, env: DefaultsEnvironment, universe: RoutingUniverse, enrichBranchLeaves: Boolean,
    ): LeafOutcome =
        when (path) {
            LeafPath.RES_N1 -> resLeafOutcome(mainRecord, env, universe, "n1", container = false)
            LeafPath.RES_N2 -> resLeafOutcome(mainRecord, env, universe, "n2", container = false)
            LeafPath.RES_TAGS -> resLeafOutcome(mainRecord, env, universe, "tags", container = true)
            LeafPath.EXT_FLAG -> extLeafOutcome(mainRecord, env, universe, "flag", container = false)
            LeafPath.EXT_ITEMS -> extLeafOutcome(mainRecord, env, universe, "items", container = true)
            LeafPath.U -> uPropertyOutcome(mainRecord, env, universe, enrichBranchLeaves)
            LeafPath.UMAP_K1 -> umapEntryOutcome(mainRecord, env, universe, "k1", enrichBranchLeaves)
            LeafPath.UMAP_K2 -> umapEntryOutcome(mainRecord, env, universe, "k2", enrichBranchLeaves)
        }

    private fun strOf(v: EffectiveValue): String = ((v as EffectivePrimitive).value as PrimitiveValue.Str).v

    private fun provKeyOf(p: Provenance): ProvKey = when (p) {
        Provenance.SchemaDefault -> ProvKey.SchemaDefault
        Provenance.Config -> ProvKey.Config
        Provenance.Composed -> ProvKey.Composed
        is Provenance.UserDefault -> ProvKey.UserDefault(p.layer, renderScopeLabel(p.source))
        // Not reached, since no run invokes a preset. The arm keys a preset as an ambient default.
        is Provenance.Preset -> ProvKey.UserDefault(p.layer, renderScopeLabel(p.source))
    }

    private fun originProvKey(origin: CompositionOrigin): ProvKey = when (origin) {
        CompositionOrigin.Config -> ProvKey.Config
        is CompositionOrigin.Contribution -> ProvKey.UserDefault(origin.layer, origin.scope?.let(::renderScopeLabel) ?: "<no-scope>")
    }

    /**
     * The [LeafOutcome.Poisoned] of a poison, with its contributors sorted and no location, since an unrelated
     * assignment moves the locations of a render.
     */
    private fun poisonKeyOf(contributors: List<String>, detail: String, tag: String): LeafOutcome.Poisoned =
        LeafOutcome.Poisoned(contributors.sorted(), detail, tag)

    private fun poisonOutcome(p: EffectivePoison): LeafOutcome.Poisoned =
        poisonKeyOf(p.contributors.map { it.label }, p.detail, "leaf:${p.kind}")

    /** The outcome of a leaf [property] that the tree lacks, by its cell in [cells] ([OutcomeExtractor]). */
    private fun enrichAbsent(cells: Map<String, xdl.eval.DefaultsCell>?, property: String): LeafOutcome {
        val cell = cells?.get(property)
        return if (cell is PoisonedCell) poisonKeyOf(cell.contributors.map { it.label }, cell.detail, "cell") else LeafOutcome.Absent
    }

    private fun scalarLeafFrom(rec: EffectiveRecord?, leaf: String): LeafOutcome {
        val prop = rec?.properties?.find { it.name == leaf } ?: return LeafOutcome.Absent
        val v = prop.value
        return if (v is EffectivePoison) poisonOutcome(v) else LeafOutcome.Scalar(provKeyOf(prop.provenance), strOf(v))
    }

    private fun containerLeafFrom(rec: EffectiveRecord?, leaf: String): LeafOutcome {
        val prop = rec?.properties?.find { it.name == leaf } ?: return LeafOutcome.Absent
        return when (val v = prop.value) {
            is EffectiveList -> LeafOutcome.Container(provKeyOf(prop.provenance), v.elements.map { strOf(it) to provKeyOf(prop.provenance) })
            is EffectiveComposedList -> LeafOutcome.Container(
                ProvKey.Composed,
                v.elements.map { strOf(it.value) to originProvKey(it.provenance.origin) },
            )
            is EffectivePoison -> poisonOutcome(v)
            else -> error("unexpected container value for '$leaf': $v")
        }
    }

    private fun resLeafOutcome(
        mainRecord: EffectiveRecord?, env: DefaultsEnvironment, universe: RoutingUniverse, leaf: String, container: Boolean,
    ): LeafOutcome {
        val resRecord = (mainRecord?.properties?.find { it.name == "res" }?.value as? EffectiveRecord)
        val direct = if (container) containerLeafFrom(resRecord, leaf) else scalarLeafFrom(resRecord, leaf)
        if (direct != LeafOutcome.Absent) return direct
        // The cells of `res` are at the step `res:Res` of `Main`, since `res` is written in a body of `main` in every
        // rule (`docs/specs/composable-defaults-spec.md` §7.2). The cells of a node include those of the type scope
        // (`PathNode.cells`).
        return enrichAbsent(env.cellsAt(ActivationPath.of(universe.mainRoot) + Step("res", universe.resRecord)), leaf)
    }

    private fun extLeafOutcome(
        mainRecord: EffectiveRecord?, env: DefaultsEnvironment, universe: RoutingUniverse, leaf: String, container: Boolean,
    ): LeafOutcome {
        val extRecord = mainRecord?.activeExtensions?.find { it.blockName == "ext" }?.record
        val direct = if (container) containerLeafFrom(extRecord, leaf) else scalarLeafFrom(extRecord, leaf)
        if (direct != LeafOutcome.Absent) return direct
        // `ext` is written as an activation in the body of every rule, and no rule has the head `ext`. The cells are
        // then at the step `ext:ext` of `Main` (`docs/specs/composable-defaults-spec.md` §7.2).
        return enrichAbsent(
            env.cellsAt(ActivationPath.of(universe.mainRoot) + Step("ext", universe.extResolved)),
            leaf,
        )
    }

    private fun branchLeafNames(branch: String): List<String> = when (branch) {
        "BranchA" -> listOf("ax", "ay")
        "BranchB" -> listOf("bx", "by")
        else -> emptyList()
    }

    private fun branchScope(universe: RoutingUniverse, branch: String): ResolvedRecord? = when (branch) {
        "BranchA" -> universe.branchA
        "BranchB" -> universe.branchB
        else -> null
    }

    /**
     * The outcome of a union [value], at `u` or as a value of `umap`. With [enrichBranchLeaves], a leaf of the branch
     * that the value lacks reads its cell ([extract]).
     */
    private fun unionValueFrom(
        value: EffectiveValue, provenance: ProvKey, env: DefaultsEnvironment, universe: RoutingUniverse, enrichBranchLeaves: Boolean,
    ): LeafOutcome = when (value) {
        is EffectivePrimitive -> LeafOutcome.UnionValue(provenance, "Scalar", strOf(value), emptyMap())
        is EffectiveRecord -> {
            val branch = (value.type as ResolvedRecord).qname.last
            val leaves = LinkedHashMap<String, LeafOutcome>()
            for (p in value.properties) {
                leaves[p.name] = if (p.value is EffectivePoison) poisonOutcome(p.value as EffectivePoison)
                else LeafOutcome.Scalar(provKeyOf(p.provenance), strOf(p.value))
            }
            if (enrichBranchLeaves) {
                val scope = branchScope(universe, branch)
                if (scope != null) {
                    for (leafName in branchLeafNames(branch)) {
                        if (leafName !in leaves) {
                            // The step of a union property names its branch
                            // (`docs/specs/composable-defaults-spec.md` §7.2).
                            val enriched = enrichAbsent(env.cellsAt(ActivationPath.of(universe.mainRoot) + Step("u", scope)), leafName)
                            if (enriched != LeafOutcome.Absent) leaves[leafName] = enriched
                        }
                    }
                }
            }
            LeafOutcome.UnionValue(provenance, branch, null, leaves)
        }
        is EffectivePoison -> poisonOutcome(value)
        else -> error("unexpected union value: $value")
    }

    private fun uPropertyOutcome(mainRecord: EffectiveRecord?, env: DefaultsEnvironment, universe: RoutingUniverse, enrichBranchLeaves: Boolean): LeafOutcome {
        val prop = mainRecord?.properties?.find { it.name == "u" }
            ?: return enrichAbsent(env.entries()[universe.mainRoot], "u")
        return unionValueFrom(prop.value, provKeyOf(prop.provenance), env, universe, enrichBranchLeaves)
    }

    private fun keyEq(k: EffectiveValue, s: String): Boolean =
        (k as? EffectivePrimitive)?.value?.let { it is PrimitiveValue.Str && it.v == s } == true

    private fun umapEntryOutcome(
        mainRecord: EffectiveRecord?, env: DefaultsEnvironment, universe: RoutingUniverse, key: String, enrichBranchLeaves: Boolean,
    ): LeafOutcome {
        val prop = mainRecord?.properties?.find { it.name == "umap" } ?: return LeafOutcome.Absent
        return when (val v = prop.value) {
            is EffectiveMap -> v.entries.find { keyEq(it.key, key) }
                ?.let { unionValueFrom(it.value, ProvKey.Composed, env, universe, enrichBranchLeaves) } ?: LeafOutcome.Absent
            is EffectiveComposedMap -> {
                val entry = v.entries.find { keyEq(it.key, key) } ?: return LeafOutcome.Absent
                when (entry) {
                    is CleanMapEntry -> unionValueFrom(
                        entry.value,
                        entry.provenance?.let { originProvKey(it.origin) } ?: ProvKey.Composed,
                        env, universe, enrichBranchLeaves,
                    )
                    is PoisonedMapEntry -> poisonKeyOf(entry.contributors.map { it.label }, entry.detail, "mapEntry:${entry.kind}")
                }
            }
            else -> error("unexpected umap value: $v")
        }
    }
}
// endregion

// region Arb generators
// The alphabets are small, so that two writes often agree or conflict, as in `CompositionArbs.kt` in `:eval-fixtures`.

val VALUE_ALPHABET: List<String> = listOf("a", "b", "c")

private val arbOptionalValue: Arb<String?> =
    Arb.frequency(30 to Arb.constant<String?>(null), 70 to Arb.element(VALUE_ALPHABET).map { it as String? })

val arbBranchPlan: Arb<BranchPlan> = Arb.frequency(
    20 to Arb.element(VALUE_ALPHABET).map { BranchPlan.Scalar(it) },
    40 to Arb.bind(arbOptionalValue, arbOptionalValue) { a, b -> BranchPlan.A(a, b) },
    40 to Arb.bind(arbOptionalValue, arbOptionalValue) { a, b -> BranchPlan.B(a, b) },
)

private fun arbAssignmentForPath(path: LeafPath): Arb<Assignment> = when (path) {
    LeafPath.RES_N1, LeafPath.RES_N2, LeafPath.EXT_FLAG ->
        Arb.element(VALUE_ALPHABET).map { ScalarAssignment(path, it) }
    LeafPath.RES_TAGS, LeafPath.EXT_ITEMS ->
        Arb.bind(Arb.element(ListOp.entries.toList()), Arb.list(Arb.element(VALUE_ALPHABET), 1..2)) { op, vals -> ContainerAssignment(path, op, vals) }
    LeafPath.U, LeafPath.UMAP_K1, LeafPath.UMAP_K2 ->
        arbBranchPlan.map { UnionAssignment(path, it) }
}

/**
 * A random subset of [pool], of a size in [countRange]. An empty [pool] gives the empty list, since `Arb.shuffle` takes
 * none.
 */
private fun <T> arbSubsetOf(pool: List<T>, countRange: IntRange): Arb<List<T>> =
    if (pool.isEmpty()) Arb.constant(emptyList())
    else Arb.bind(Arb.shuffle(pool), Arb.int(countRange)) { shuffled, n -> shuffled.take(n.coerceIn(0, shuffled.size)) }

/** Assignments to [legalPaths], at most one for each path, so that no leaf is written twice in a body. */
fun arbAssignmentsFor(legalPaths: Set<LeafPath>, countRange: IntRange): Arb<List<Assignment>> =
    arbSubsetOf(legalPaths.toList(), IntRange(countRange.first.coerceAtMost(legalPaths.size), countRange.last.coerceAtMost(legalPaths.size)))
        .flatMap { paths -> Arb.bind(paths.map { arbAssignmentForPath(it) }) { it } }

// The names keep these pools apart from those of `CompositionPropertyHarness`, in the same package.
private val ROUTING_CONTRIBUTOR_POOL = listOf("c1", "c2", "c3")
val ROUTING_LAYER_POOL = listOf("plugin", "settings", "project", "init")

/**
 * Two or three contributors at random layers, with at times an edge of authority, `c2` on `c1` and `c3` on `c2`. The
 * shapes are few, so that `checkAll` draws each of them many times.
 */
val arbContributors: Arb<List<ContributorMeta>> = Arb.bind(
    Arb.int(2..3),
    Arb.list(Arb.element(ROUTING_LAYER_POOL), 3..3),
    Arb.boolean(),
    Arb.boolean(),
) { n, layers, dep1, dep2 ->
    val base = (0 until n).map { i -> ContributorMeta(ROUTING_CONTRIBUTOR_POOL[i], layers[i]) }.toMutableList()
    if (dep1 && n >= 2) base[1] = base[1].copy(dependsOn = listOf(ROUTING_CONTRIBUTOR_POOL[0]))
    if (dep2 && n >= 3) base[2] = base[2].copy(dependsOn = base[2].dependsOn + ROUTING_CONTRIBUTOR_POOL[1])
    base
}

val arbRuleHead: Arb<RuleHead> = Arb.frequency(70 to Arb.constant(RuleHead.MAIN), 30 to Arb.constant(RuleHead.TRAIT))

/**
 * The heads under which one contributor writes its rules, in order, never empty. A repeated head gives two rules of one
 * contributor at one rank, a tie (`docs/specs/composable-defaults-spec.md` §12.6).
 */
private val arbHeadsUsedByOneContributor: Arb<List<RuleHead>> = Arb.frequency(
    40 to Arb.constant(listOf(RuleHead.MAIN)),
    15 to Arb.constant(listOf(RuleHead.TRAIT)),
    25 to Arb.constant(listOf(RuleHead.MAIN, RuleHead.TRAIT)),
    10 to Arb.constant(listOf(RuleHead.MAIN, RuleHead.MAIN)),
    10 to Arb.constant(listOf(RuleHead.TRAIT, RuleHead.TRAIT)),
)

/**
 * The rules of [contributors], one for each head that [arbHeadsUsedByOneContributor] draws. Each rule draws its
 * assignments apart, so that two rules of one contributor under one head agree on a leaf at times.
 */
fun arbRulesFor(contributors: List<ContributorMeta>): Arb<List<RulePlan>> =
    Arb.bind(contributors.map { arbHeadsUsedByOneContributor }) { headsPerContributor -> headsPerContributor }
        .flatMap { headsPerContributor ->
            val ruleArbs = contributors.zip(headsPerContributor).flatMap { (c, heads) ->
                heads.map { head ->
                    arbAssignmentsFor(LEGAL_PATHS_FOR_HEAD.getValue(head), 1..LEGAL_PATHS_FOR_HEAD.getValue(head).size).map { RulePlan(c.id, head, it) }
                }
            }
            if (ruleArbs.isEmpty()) Arb.constant(emptyList()) else Arb.bind(ruleArbs) { it }
        }

val arbConfigPlan: Arb<ConfigPlan> = arbAssignmentsFor(LeafPath.entries.toSet(), 0..LeafPath.entries.size).map { ConfigPlan(it) }

/**
 * The plans of L1, L3, L4 and L10: [arbContributors], their rules ([arbRulesFor]), and a configuration in which a
 * random subset of the leaves is written.
 */
val arbScenarioPlan: Arb<ScenarioPlan> = arbContributors.flatMap { contributors ->
    Arb.bind(arbRulesFor(contributors), arbConfigPlan) { rules, config -> ScenarioPlan(contributors, rules, config) }
}
// endregion

// region Head spelling
// A rule head names the same declaration in each of its spellings (`docs/specs/defaults-as-typed-data.md` §3.1).

/**
 * The spelling of each head of a run.
 *
 * [rules] holds a choice for each position of a rule in the run, and [hosts] for each position of a contributor. A
 * choice of 0 writes the first spelling of a head's list, the spelling that the other laws write. A choice `c` above 0
 * writes the spelling at `1 + (c - 1) % (n - 1)` of a list of `n`. A generated assignment covers every position that
 * either suite writes ([RULE_POSITIONS], [HOST_POSITIONS]), and reading past them is an error. It spells rule 0 or host
 * 0, which every run of either suite writes. Each compared run then spells a head, and each runner checks it
 * ([requireSpelled]). [BARE], with both lists empty, is the run with no spelling. One choice spells each component of a
 * compound head apart, since its spellings are the product of those of its components.
 *
 * Deliberate: the assignment is drawn beside a plan, and not inside it. The plan generators and the other laws then
 * stay as they are, and a failure shrinks toward the run with no spelling.
 */
data class HeadSpellingAssignment(val rules: List<Int> = emptyList(), val hosts: List<Int> = emptyList()) {
    fun rule(index: Int, spellings: List<String>): String = pick(rules, index, spellings, "rule")
    fun host(index: Int, spellings: List<String>): String = pick(hosts, index, spellings, "host")

    /** Whether rule 0 or host 0 has a spelling other than the first. */
    val spellsLeadHead: Boolean get() = (rules.firstOrNull() ?: 0) != 0 || (hosts.firstOrNull() ?: 0) != 0

    /**
     * Checks that a spelled run wrote a head in a spelling other than the first. A spelled run that wrote none is a bug
     * of the harness, since two runs with no spelling compare equal whatever the law.
     */
    fun requireSpelled(spelledAny: Boolean) {
        check(this == BARE || spelledAny) { "spelled run wrote every head in its default spelling: $this" }
    }

    private fun pick(choices: List<Int>, index: Int, spellings: List<String>, position: String): String {
        if (choices.isEmpty()) return spellings.first()
        require(index < choices.size) { "$position head #$index is past the ${choices.size} $position positions this assignment covers" }
        require(spellings.size >= 2) { "a head needs at least one non-default spelling: $spellings" }
        val choice = choices[index]
        return if (choice == 0) spellings.first() else spellings[1 + (choice - 1) % (spellings.size - 1)]
    }

    companion object {
        val BARE = HeadSpellingAssignment()

        /**
         * More than the rules of a run, at most six in `RecordRoutingPropertySpec` and two in
         * `RoutingFanoutPropertySpec`.
         */
        const val RULE_POSITIONS = 8

        /**
         * More than the contributors of a run, at most three in `RecordRoutingPropertySpec` and two in the other suite.
         */
        const val HOST_POSITIONS = 4
    }
}

/**
 * The shrinker of a [HeadSpellingAssignment]. It lowers one choice at a time, to 0 and then to 1, and keeps rule 0 or
 * host 0 spelled. A failure then shrinks to a run with one spelled head, since a run with none compares nothing.
 */
private object HeadSpellingShrinker : Shrinker<HeadSpellingAssignment> {
    override fun shrink(value: HeadSpellingAssignment): List<HeadSpellingAssignment> {
        fun List<Int>.with(i: Int, v: Int) = toMutableList().also { it[i] = v }
        val out = ArrayList<HeadSpellingAssignment>()
        for (target in listOf(0, 1)) {
            for (i in value.rules.indices) if (value.rules[i] > target) out += value.copy(rules = value.rules.with(i, target))
            for (i in value.hosts.indices) if (value.hosts[i] > target) out += value.copy(hosts = value.hosts.with(i, target))
        }
        return out.filter { it.spellsLeadHead }
    }
}

/**
 * A choice for every position, 0 for about a quarter of them and a value from 1 to 12 for the others. 12 is a multiple
 * of 1, 2 and 3, the counts of spellings other than the first, so that each is drawn equally often. When rule 0 and
 * host 0 both draw 0, one of them gets a spelling, with no `filter`.
 */
val arbHeadSpellingAssignment: Arb<HeadSpellingAssignment> = arbitrary(HeadSpellingShrinker) { rs ->
    val random = rs.random
    fun spelled() = 1 + random.nextInt(12)
    fun choice() = if (random.nextInt(4) == 0) 0 else spelled()
    val rules = MutableList(HeadSpellingAssignment.RULE_POSITIONS) { choice() }
    val hosts = MutableList(HeadSpellingAssignment.HOST_POSITIONS) { choice() }
    if (rules[0] == 0 && hosts[0] == 0) {
        if (random.nextBoolean()) rules[0] = spelled() else hosts[0] = spelled()
    }
    HeadSpellingAssignment(rules, hosts)
}

/**
 * The text of [env] that the law of head spelling compares, beside the leaves. It has three sections:
 *
 * - the dump of the resolution of the golden scenarios, with each cell and its layer, under the labels of the resolved
 *   scopes;
 * - a line per cell, with its rule path, each scope by its qname, its property, and the provenance labels that the
 *   dump leaves out;
 * - each path at which a rule activated an extension, with the rules that did.
 *
 * It holds no source location, since a longer head moves every offset after it, and no head as written.
 *
 * Deliberate: the law compares this text, and not the dump of the effective definition, which writes each head as
 * written.
 */
fun environmentPrint(env: DefaultsEnvironment): String {
    val provenance = env.nodes().entries
        .flatMap { (path, node) -> node.cells.entries.map { (property, cell) -> "${pathKey(path)} $property: ${cellProvenance(cell)}" } }
        .sorted()
    val activations = env.nodes().entries
        .filter { it.value.activationOrigins.isNotEmpty() }
        .map { (path, node) -> "activated ${pathKey(path)} by " + node.activationOrigins.map { "${it.documentName}/${it.layer}" } }
        .sorted()
    return GoldenResolutionDumper.render(env, PresetTable.EMPTY) +
        "provenance:\n" + provenance.joinToString("\n") + "\n" + activations.joinToString("\n")
}

/**
 * [path] with each scope by its qname, where `ActivationPath.toString` writes simple names, which two packages can
 * share.
 */
private fun pathKey(path: ActivationPath): String =
    path.head.qname.toString() + path.steps.joinToString("") { "/${it.name}:${it.scope.qname}" }

private fun cellProvenance(cell: DefaultsCell): String {
    fun preset(name: String?) = if (name == null) "" else ", preset $name"
    fun origin(o: ContainerOrigin) = "${renderScopeLabel(o.scope)} by ${o.label} (${o.documentName}, ${o.layer}, rank ${o.rank}${preset(o.preset)})"
    fun poison(p: ContainerPoison?) = if (p == null) "" else " poisoned by ${p.contributors.map { it.label }}"
    return when (cell) {
        is ResolvedDefault -> "default ${renderScopeLabel(cell.source)} (${cell.documentName}, ${cell.layer}${preset(cell.preset)})"
        is RecordPresenceCell -> "presence ${renderScopeLabel(cell.source)} (${cell.documentName}, ${cell.layer}${preset(cell.preset)})"
        is UnionCell ->
            "union ${renderTypeName(cell.branch)} ${renderScopeLabel(cell.source)} (${cell.documentName}, ${cell.layer}${preset(cell.preset)})"
        is PoisonedCell -> "poisoned by ${cell.contributors.map { it.label }}"
        is ListComposedCell -> "list ${cell.origins.map(::origin)}${poison(cell.cellPoison)}"
        is MapComposedCell -> "map ${cell.origins.map(::origin)}${poison(cell.cellPoison)}" +
            cell.leafPoisons.joinToString("") { " leaf ${it.path.poisonPathKey()}${poison(it.poison)}" }
    }
}
// endregion
