package xdl.defaults

// The family of schemas of `RoutingFanoutPropertySpec`, which varies which roots carry which traits. Its laws compare
// the roots that a root head, a trait head and an intersection head reach. On a fixed schema of one root and one trait,
// the three are one root. `RecordRoutingPropertyHarness.kt` holds the fixed schema, and the outcomes that the two
// suites compare.

import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.frequency
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.DefaultsCell
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectivePrimitive
import xdl.eval.EvaluationResult
import xdl.eval.Evaluator
import xdl.eval.ListComposedCell
import xdl.eval.NamedSchema
import xdl.eval.PoisonedCell
import xdl.eval.PrimitiveValue
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedDefault
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedTrait
import xdl.eval.SchemaRegistry
import xdl.eval.renderScopeLabel

// region The family plan
/** A root of the family, `T<index>`, with the indices of the traits that it carries. */
data class RootSpec(val index: Int, val traits: Set<Int>) {
    val name: String get() = "T$index"
    val blockName: String get() = "t$index"
}

/**
 * A schema of the family, which [render] writes: [roots], each with a subset of the [traitCount] traits. Each trait
 * declares a property of its own name, so that a scope that carries several traits declares each property once
 * (`docs/specs/schema-registry.md` §2). Only `ext0` has a `with` clause, for L8c ([ext0CarriedTrait]).
 */
data class SchemaFamilyPlan(val traitCount: Int, val roots: List<RootSpec>) {
    fun carriersOfTrait(i: Int): List<RootSpec> = roots.filter { i in it.traits }
    fun traitsWithCarriers(): List<Int> = (0 until traitCount).filter { carriersOfTrait(it).isNotEmpty() }
    fun rootsWithAtLeastTwoTraits(): List<RootSpec> = roots.filter { it.traits.size >= 2 }

    fun traitName(i: Int): String = "Trait$i"
    fun extName(i: Int): String = "ext$i"

    // region Head spellings
    // The spellings of a rule head that names a declaration of the family, first the spelling that the other laws
    // write (`headSpellings` in `RecordRoutingPropertyHarness.kt`). The qualified block name of a root, such as
    // `fam.t0`, is not one.

    fun rootHeads(j: Int): List<String> = listOf(roots[j].name, roots[j].blockName, "fam.${roots[j].name}")
    fun traitHeads(i: Int): List<String> = listOf(traitName(i), "fam.${traitName(i)}")
    fun extHeads(i: Int): List<String> = listOf(extName(i), "fam.${extName(i)}")
    fun recordHeads(name: String): List<String> = listOf(name, "fam.$name")

    /**
     * The spellings of the intersection of the traits [a] and [b], the product of those of its components, such as
     * `Trait0 & fam.Trait1`.
     */
    fun intersectionHeads(a: Int, b: Int): List<String> = traitHeads(a).flatMap { x -> traitHeads(b).map { y -> "$x & $y" } }
    // endregion

    /** The trait that `ext0` carries, `Trait1`, which exists since [traitCount] is 2 or 3. */
    val ext0CarriedTrait: Int get() = 1

    fun render(): String {
        val sb = StringBuilder()
        sb.appendLine("package fam")
        sb.appendLine()
        for (i in 0 until traitCount) sb.appendLine("trait ${traitName(i)} { carried$i: String? }")
        sb.appendLine()
        sb.appendLine("record Res { n1: String? n2: String? tags: [String]? }")
        sb.appendLine("record ReqRec { need: String  req2: String? }")
        sb.appendLine()
        for (t in roots) {
            val withClause = if (t.traits.isEmpty()) "" else " with " + t.traits.sorted().joinToString(" & ") { traitName(it) }
            sb.appendLine("root ${t.name}$withClause {")
            sb.appendLine("  ${t.blockName} {")
            sb.appendLine("    res: Res?")
            sb.appendLine("    req: ReqRec?")
            sb.appendLine("  }")
            sb.appendLine("}")
        }
        sb.appendLine()
        for (i in 0 until traitCount) {
            val withClause = if (i == 0) " with ${traitName(ext0CarriedTrait)}" else ""
            sb.appendLine("extension ${extName(i)}$withClause for ${traitName(i)} {")
            sb.appendLine("  ${extName(i)} {")
            sb.appendLine("    flag: String?")
            sb.appendLine("    items: [String]?")
            sb.appendLine("  }")
            sb.appendLine("}")
        }
        sb.appendLine()
        sb.appendLine("root Host {")
        sb.appendLine("  host {")
        sb.appendLine("    defaults: [default]?")
        sb.appendLine("  }")
        sb.appendLine("}")
        return sb.toString()
    }
}

/**
 * [roots] with `Trait0` and `Trait1` added to the traits of the first root, after the random draw. Each of the two
 * traits then has a carrier, without which a rule headed by it that activates an extension is an error. One root then
 * carries two traits, for the intersection head of L7. The other roots stay as drawn, a root with no trait included.
 */
private fun ensureFanoutTestability(traitCount: Int, roots: List<RootSpec>): List<RootSpec> {
    if (roots.isEmpty()) return roots
    val required = if (traitCount >= 2) setOf(0, 1) else setOf(0)
    return roots.mapIndexed { i, t -> if (i == 0) t.copy(traits = t.traits + required) else t }
}

private val arbTraitFlag: Arb<Boolean> = Arb.frequency(60 to Arb.constant(false), 40 to Arb.constant(true))

private fun arbTraitSubset(traitCount: Int): Arb<Set<Int>> =
    Arb.list(arbTraitFlag, traitCount..traitCount).map { flags -> flags.withIndex().filter { it.value }.map { it.index }.toSet() }

val arbSchemaFamilyPlan: Arb<SchemaFamilyPlan> =
    Arb.bind(Arb.int(2..4), Arb.int(2..3)) { rootCount, traitCount -> rootCount to traitCount }
        .flatMap { (rootCount, traitCount) ->
            Arb.list(arbTraitSubset(traitCount), rootCount..rootCount).map { subsets ->
                val roots = subsets.mapIndexed { i, s -> RootSpec(i, s) }
                SchemaFamilyPlan(traitCount, ensureFanoutTestability(traitCount, roots))
            }
        }
// endregion

// region One built universe per plan
/** A built schema of the family: its registry, and its declarations by index. */
class FamilyUniverse private constructor(
    val plan: SchemaFamilyPlan,
    val registry: SchemaRegistry,
    /** By [RootSpec.index]. */
    val roots: List<ResolvedRoot>,
    /** By the index of the trait. */
    val traits: List<ResolvedTrait>,
    /** By the index of the extension, which is that of its target trait. */
    val extensions: List<ResolvedExtension>,
    val resRecord: ResolvedRecord,
    val reqRecord: ResolvedRecord,
) {
    companion object {
        fun build(plan: SchemaFamilyPlan): FamilyUniverse {
            val text = plan.render()
            val built = SchemaRegistry.build(listOf(NamedSchema("fam.xdls", text)))
            check(built is RegistryBuildResult.Built) { "family schema failed to build:\n$text\n$built" }
            val r = built.registry
            return FamilyUniverse(
                plan = plan,
                registry = r,
                roots = plan.roots.map { r.resolveRoot(it.blockName)!! },
                traits = (0 until plan.traitCount).map { r.traitsWithSimpleName(plan.traitName(it)).single() },
                extensions = (0 until plan.traitCount).map { r.extensionsWithSimpleName(plan.extName(it)).single() },
                resRecord = r.recordsWithSimpleName("Res").single(),
                reqRecord = r.recordsWithSimpleName("ReqRec").single(),
            )
        }
    }
}
// endregion

// region Running rendered rule/config text through the real pipeline
data class FamilyContributor(val id: String, val layer: String, val dependsOn: List<String> = emptyList())

/**
 * A rule with the text [body] inside its braces, headed by one of [heads]. [heads] is a list of spellings of
 * [SchemaFamilyPlan], whose first is the spelling that a run writes with no [HeadSpellingAssignment].
 */
data class FamilyRule(val heads: List<String>, val body: String)

/**
 * The rules of one contributor.
 *
 * Deliberate: each law writes the text of its rules, and not [Assignment] plans as the laws of the fixed schema do. The
 * laws of the family are few.
 */
data class FamilyContribution(val contributor: FamilyContributor, val rules: List<FamilyRule>)

/** The runner of [FamilyContribution]s and of a configuration through [DefaultsComposer] and [Evaluator.evaluate]. */
object FamilyRunner {
    val LAYERS = RecordRoutingRunner.LAYERS

    /** The spellings of the head of a contributor's document, as [HOST_SPELLINGS] for the fixed schema. */
    private val HOST_HEADS = listOf("host", "fam.host")

    /**
     * The resolution of [contributions] against [universe]. [spelling] picks the spelling of each rule head by its
     * position among the rules of all [contributions]. It picks that of each host head by the position of its
     * contribution.
     */
    fun resolve(
        universe: FamilyUniverse,
        contributions: List<FamilyContribution>,
        spelling: HeadSpellingAssignment = HeadSpellingAssignment.BARE,
    ): DefaultsResolution {
        if (contributions.isEmpty()) return DefaultsResolution(DefaultsEnvironment.EMPTY, DefaultsComposer.ruleResolver)
        val dependsOn: Map<ContributorId, Set<ContributorId>> =
            contributions.associate { c -> ContributorId(c.contributor.id) to c.contributor.dependsOn.mapTo(LinkedHashSet(), ::ContributorId) }
        val authority = AuthorityOrder.reachability(dependsOn)
        var ruleIndex = 0
        var spelledAny = false
        fun write(head: String, spellings: List<String>): String = head.also { if (it != spellings.first()) spelledAny = true }
        val real = contributions.withIndex().flatMap { (ci, c) ->
            val ruleTexts = c.rules.map { r -> "${write(spelling.rule(ruleIndex++, r.heads), r.heads)} { ${r.body} }" }
            val source = "${write(spelling.host(ci, HOST_HEADS), HOST_HEADS)} {\n  defaults [\n    ${ruleTexts.joinToString("\n    ")}\n  ]\n}\n"
            val parsed = DataParser.parse(c.contributor.id, source)
            check(parsed is DataParseResult.Valid) { "contributor '${c.contributor.id}' failed to parse:\n$source\n$parsed" }
            DefaultsComposer.extract(c.contributor.id, parsed.file, universe.registry)
                .map { input -> Contribution(LayerId(c.contributor.layer), ContributorId(c.contributor.id), input.documentName, input.rules) }
        }
        spelling.requireSpelled(spelledAny)
        return DefaultsComposer.resolve(real, LAYERS, authority, universe.registry)
    }

    fun evaluate(universe: FamilyUniverse, resolution: DefaultsResolution, configSource: String): EvaluationResult {
        val parsed = DataParser.parse("config", configSource)
        check(parsed is DataParseResult.Valid) { "config failed to parse:\n$configSource\n$parsed" }
        return Evaluator.evaluate(universe.registry, parsed.file, parsed.sourceMap, resolution.environment, resolution.ruleResolver)
    }
}
// endregion

// region Cell-level outcome helpers
// Most laws of the family read cells, since the environment shows the roots that a head reaches with no configuration.
// A cell gives a `LeafOutcome`, which compares as an outcome of the fixed schema does.

private fun strOf(v: xdl.eval.EffectiveValue): String = ((v as EffectivePrimitive).value as PrimitiveValue.Str).v

/**
 * The outcome of a scalar cell, such as `flag`: [LeafOutcome.Absent], [LeafOutcome.Scalar] or [LeafOutcome.Poisoned].
 */
fun scalarCellOutcome(cell: DefaultsCell?): LeafOutcome = when (cell) {
    null -> LeafOutcome.Absent
    is ResolvedDefault -> LeafOutcome.Scalar(ProvKey.UserDefault(cell.layer, renderScopeLabel(cell.source)), strOf(cell.value))
    is PoisonedCell -> LeafOutcome.Poisoned(cell.contributors.map { it.label }, cell.detail, "cell")
    else -> error("unexpected scalar cell shape: $cell")
}

/**
 * The values of a list cell, such as `items`, in fold order, or null for no cell or a poisoned one.
 */
fun containerCellValues(cell: DefaultsCell?): List<String>? = when (cell) {
    null -> null
    is ListComposedCell -> if (cell.fold.poisoned) null else cell.fold.elements.map { strOf(it.value) }
    else -> error("unexpected container cell shape: $cell")
}
// endregion
