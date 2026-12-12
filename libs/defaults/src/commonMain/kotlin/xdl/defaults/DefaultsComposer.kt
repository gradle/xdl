package xdl.defaults

import xdl.annotations.StableContract
import xdl.eval.NoPresets
import xdl.eval.PresetResolver
import xdl.data.ast.ConfigFile
import xdl.data.ast.IdentifierValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.StringValue
import xdl.eval.DefaultsRuleResolver
import xdl.eval.DefaultsInput
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.ResolvedRoot
import xdl.eval.SchemaRegistry

/**
 * The entry point of the composition of user defaults. It extracts the quoted rules of a document by their declared
 * types ([extract], [extractPresets], [contributionsFor]). It folds the contributions of several documents into a
 * [DefaultsResolution] ([resolve]). It gives the [DefaultsRuleResolver] that resolves one rule for the evaluator
 * ([ruleResolver]). The types that the evaluator reads, such as [DefaultsEnvironment], are those of `:xdl-eval`.
 *
 * The caller builds the layers ([LayerId]), the contributors ([ContributorId]) and the authority order
 * ([AuthorityOrder]) of a fold, and this module spells none of the caller's labels.
 */
@StableContract
object DefaultsComposer {
    /**
     * The environment that [contributions] fold into under [layers] and [authority] ([DefaultsEngine]), with the
     * preset table that their named rules compose into ([PresetComposer.compose], `docs/specs/presets-spec.md` §5).
     * The diagnostics of the preset table join those of the environment, which then holds every diagnostic of the
     * fold, as [resolve] states.
     */
    internal fun buildEnvironment(
        contributions: List<Contribution>,
        layers: Layers,
        authority: AuthorityOrder,
        registry: SchemaRegistry,
    ): EnvironmentResult {
        val result = DefaultsEngine(registry, layers, authority, ambientRulePresets(contributions)).run(contributions)
        val presetResult = PresetComposer.compose(contributions, layers, authority, registry)
        val environment = result.environment.withExtraDiagnostics(presetResult.errors, presetResult.warnings)
        // One cache of entries for the rules of both kinds (`resolve`). The evaluator then embeds the entry of a preset
        // by reference, as it does that of an ambient rule. The two key sets are disjoint, since a rule is an element
        // of a `[default]` list or a value of a `[String: default]` map, never both.
        //
        // Deliberate: an identity map, and not the `+` of the two maps, which would key the rules by structural
        // equality (`identityMapOf`).
        val effectiveByRule =
            if (presetResult.effectiveByRule.isEmpty()) result.effectiveByRule
            else identityMapOf<NamedBlock, EffectiveDefaultsEntry>(
                result.effectiveByRule.size + presetResult.effectiveByRule.size
            ).apply {
                putAll(result.effectiveByRule)
                putAll(presetResult.effectiveByRule)
            }
        return EnvironmentResult(environment, effectiveByRule, presetResult.table)
    }

    /**
     * The resolution of [contributions]: the environment and the preset table of [buildEnvironment], and a
     * [DefaultsRuleResolver] that reuses the entries that the fold resolved (`docs/specs/defaults-as-typed-data.md`
     * §4.4). A caller that builds the environment from a document, and then evaluates the same parse, gives the
     * evaluator this resolver. Each rule of the document then resolves once. The environment holds every diagnostic
     * of the fold, those of the preset table included.
     *
     * The resolver finds a rule by the identity of its [NamedBlock], the node that the fold read. It resolves any other
     * rule again with [ruleResolver], with no preset table, such as a rule of another parse of the same text. Parallel
     * evaluations can share the resolver, since nothing writes the cache after the fold.
     */
    fun resolve(
        contributions: List<Contribution>,
        layers: Layers,
        authority: AuthorityOrder,
        registry: SchemaRegistry,
    ): DefaultsResolution {
        if (contributions.isEmpty()) return DefaultsResolution(DefaultsEnvironment.EMPTY, ruleResolver, layers = layers, authority = authority)
        val result = buildEnvironment(contributions, layers, authority, registry)
        val cached = result.effectiveByRule
        val resolver = DefaultsRuleResolver { reg, rule ->
            cached[rule] ?: ruleResolver.resolve(reg, rule)
        }
        return DefaultsResolution(result.environment, resolver, result.presets, layers, authority)
    }

    /**
     * The resolution of the rules of one source, [inputs] and [presetInputs], in one layer and under one contributor,
     * both named [layer], with no authority order. [layer] is the label that the defaults carry, such as
     * `"settings"`. The environment holds every diagnostic of the fold, those of the preset table included.
     */
    fun resolve(
        registry: SchemaRegistry,
        inputs: List<DefaultsInput>,
        layer: String,
        presetInputs: List<PresetInput> = emptyList(),
    ): DefaultsResolution =
        resolve(
            contributionsOf(inputs, LayerId(layer), ContributorId(layer), presetInputs),
            Layers.single(LayerId(layer)), AuthorityOrder.NONE, registry,
        )

    /**
     * The contributions of [file], the rules of [extract] and of [extractPresets], with [layer] and [contributor].
     * Both extractions read [host] as [extract] says.
     */
    fun contributionsFor(
        documentName: String,
        file: ConfigFile,
        registry: SchemaRegistry,
        layer: LayerId,
        contributor: ContributorId,
        host: ResolvedRoot? = null,
    ): List<Contribution> = contributionsOf(
        extract(documentName, file, registry, host), layer, contributor,
        extractPresets(documentName, file, registry, host),
    )

    private fun contributionsOf(
        inputs: List<DefaultsInput>,
        layer: LayerId,
        contributor: ContributorId,
        presetInputs: List<PresetInput> = emptyList(),
    ): List<Contribution> {
        val out = ArrayList<Contribution>(inputs.size + presetInputs.size)
        inputs.mapTo(out) { Contribution(layer, contributor, it.documentName, it.rules) }
        presetInputs.mapTo(out) { Contribution(layer, contributor, it.documentName, emptyList(), it.entries) }
        return out
    }

    /**
     * The rules of [file], one [DefaultsInput] for each rule list, by the extraction of
     * `docs/specs/defaults-as-typed-data.md` §4.2, which evaluates no body. A rule list is the value of the first
     * property that a top-level body assigns and its root declares `[default]`-typed
     * ([SchemaRegistry.defaultRuleProperty]). It does not read the rules of a second such property (§4.2, where this
     * case is open).
     *
     * The extraction reports no error, and gives nothing for:
     *
     * - a body whose head names no single root;
     * - a value that is not a list, an op record included;
     * - an element that is not a [NamedBlock].
     *
     * The evaluation of the document reports each of them.
     *
     * [host], when given, is the root against which it reads every body of [file], whatever is written in its head. A
     * caller passes it when the role of the document gives its host, also when another root shares the block name of
     * that host. With no [host], it reads a head as the top level reads a block name (`docs/specs/root-block-names.md`
     * §6.1).
     */
    fun extract(
        documentName: String,
        file: ConfigFile,
        registry: SchemaRegistry,
        host: ResolvedRoot? = null,
    ): List<DefaultsInput> {
        val out = ArrayList<DefaultsInput>()
        for (body in file.bodies) {
            val prop = registry.defaultRuleProperty(body, host) ?: continue
            val listValue = prop.value as? ListValue ?: continue
            val rules = listValue.elements.filterIsInstance<NamedBlock>()
            if (rules.isNotEmpty()) out += DefaultsInput(documentName, rules)
        }
        return out
    }

    /**
     * The presets of [file], one [PresetInput] for each map of presets (`docs/specs/presets-spec.md` §9). A map of
     * presets is the value of the first property that a top-level body assigns and its root declares
     * `[String: default]`-typed ([SchemaRegistry.presetRuleProperty]). It reads [host] as [extract] says, and evaluates
     * no body either.
     *
     * Each entry gives a [NamedRule], with the range of its key and its `///` doc (§13). As in [extract], a value that
     * is not a map contributes nothing. Neither does an entry whose key is not an identifier or a string, or whose
     * value is not a [NamedBlock]. [PresetComposer] reports a key that is not an invocable name, at the key (§4).
     */
    fun extractPresets(
        documentName: String,
        file: ConfigFile,
        registry: SchemaRegistry,
        host: ResolvedRoot? = null,
    ): List<PresetInput> {
        val out = ArrayList<PresetInput>()
        for (body in file.bodies) {
            val prop = registry.presetRuleProperty(body, host) ?: continue
            val mapValue = prop.value as? MapValue ?: continue
            val entries = ArrayList<NamedRule>()
            for (entry in mapValue.entries) {
                val rule = entry.value as? NamedBlock ?: continue
                val doc = entry.docComment?.text
                val named = when (val key = entry.key) {
                    is IdentifierValue -> NamedRule(key.name, key.loc, key.endLoc, rule, doc)
                    is StringValue -> NamedRule(key.value, key.loc, key.endLoc, rule, doc)
                    else -> null
                }
                if (named != null) entries += named
            }
            if (entries.isNotEmpty()) out += PresetInput(documentName, entries)
        }
        return out
    }

    /**
     * The [DefaultsRuleResolver] that resolves each rule in full, with no preset table, and drops its diagnostics, as
     * that interface says. Each call takes a new [xdl.eval.BodyEvaluator], through a new [DefaultsEntryResolver], as
     * the interface requires of a resolver that parallel evaluations share.
     */
    val ruleResolver: DefaultsRuleResolver = DefaultsRuleResolver { registry, rule ->
        DefaultsEntryResolver(registry).resolveRuleList("config", listOf(rule)).entries.firstOrNull()?.effective
    }
}

/**
 * The presets of one map of presets of [documentName], the value of a `[String: default]`-typed property, as
 * [DefaultsComposer.extractPresets] gives them. [DefaultsInput] is the same for the rules of a `[default]` list.
 */
@StableContract
data class PresetInput(val documentName: String, val entries: List<NamedRule>)

/**
 * The result of [DefaultsComposer.resolve]: the [environment] that the evaluator projects, the [ruleResolver] that
 * gives the evaluator the entry of a rule, and the [presets] (`docs/specs/presets-spec.md` §5).
 */
@StableContract
class DefaultsResolution(
    val environment: DefaultsEnvironment,
    val ruleResolver: DefaultsRuleResolver,
    val presets: PresetTable = PresetTable.EMPTY,
    /**
     * The layer order that [presets] composed under. The activation of a preset compares in it the layer of the
     * invoking document with that of an ambient cell ([presetResolver], `docs/specs/presets-spec.md` §6.3). Its
     * default, one layer, is for a caller that invokes no preset. Such a caller never reads it.
     */
    internal val layers: Layers = Layers.single(LayerId("single")),
    /** The authority order that [presets] composed under, which the activation of a preset reads with [layers]. */
    internal val authority: AuthorityOrder = AuthorityOrder.NONE,
)

/**
 * The resolver of the fold of the ambient `defaults` rules of [contributions], or [NoPresets] when [contributions]
 * define no preset. It resolves no preset, since an ambient rule body invokes none (`docs/specs/presets-spec.md` §14).
 * It gives a reason for each preset name that [contributions] define ([PresetResolver.unavailableReason]), so that a
 * body that names one gets an error that says why.
 */
internal fun ambientRulePresets(contributions: List<Contribution>): PresetResolver {
    val names = contributions.flatMapTo(HashSet()) { c -> c.presetRules.map { it.name } }
    if (names.isEmpty()) return NoPresets
    return object : PresetResolver by NoPresets {
        override fun unavailableReason(name: String): String? =
            if (name in names) "preset '$name' cannot be invoked in a defaults rule; presets can only be referenced from other presets" else null
    }
}
