package xdl.defaults

import xdl.data.ast.AnonymousBlock
import xdl.data.ast.Identifier
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.eval.ActivationPath
import xdl.eval.AppliedPreset
import xdl.eval.DefaultsEnvironment
import xdl.eval.DiagnosticCodes
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EvalError
import xdl.eval.ExtensibleScope
import xdl.eval.PoisonContributor
import xdl.eval.RegistryWarning
import xdl.eval.SchemaRegistry
import xdl.eval.relatedLocations
import xdl.eval.scopeLabel

// region Preset table
/**
 * An entry of a [PresetTable], a [PresetLayer] that an invocation can use or a [PoisonedPreset]. A poisoned entry can
 * be shadowed too, since poison and shadowing are two facts of one name.
 */
sealed interface PresetEntry {
    val name: String
    /**
     * The label of the root, extension or record that shadows the preset, or null when no such declaration matches the
     * name ([DefaultsEntryResolver.firstConcreteMatchLabel]). The resolution of a head takes schema names first
     * (`docs/specs/presets-spec.md` §5.1 and §6.1). The composition warns that a shadowed preset can never be invoked
     * or referenced, and composes it all the same. Today a shadowed preset still has an effect at an activation
     * position; see the `TODO` in `presetActivatedExtensionTargets` (`EvaluatorImpl.kt` in `:xdl-eval`). A preset named
     * after a record, or after the declared name of a root or an extension, is still invoked at some positions (§5.1).
     */
    val shadowedBy: String?
}

/**
 * A preset that an invocation can use: the scope that its head resolves to, and the cells that its rules compose to.
 * [PresetComposer.compose] builds it, and the activation merges its cells over the environment of the invocation
 * (`docs/specs/presets-spec.md` §6.3).
 */
class PresetLayer(
    override val name: String,
    /** The root, extension or record of the head (`docs/specs/presets-spec.md` §4 and §17.3). */
    val scope: ExtensibleScope,
    /**
     * The cells of the rules of the name's merged points ([PresetComposer.compose]), which a [DefaultsEngine] folds as
     * it folds the ambient rules (`docs/specs/presets-spec.md` §5.1). Each cell keeps the provenance of its own
     * contributor, also when the rules of several contributors merge into the name.
     */
    val environment: DefaultsEnvironment,
    /**
     * The document of the definition site (`docs/specs/presets-spec.md` §7), the first maximal point in contribution
     * order.
     */
    val documentName: String,
    /** The offset at which the map key of the definition site starts, in [documentName]. */
    val loc: Int,
    /** The exclusive end of the map key of the definition site. */
    val endLoc: Int,
    /** The label of the layer of the definition site. */
    val layer: String,
    override val shadowedBy: String? = null,
    /**
     * The doc comment of the definition site's entry, or null when that entry has none, also when another contributor's
     * entry has one (`docs/specs/presets-spec.md` §13). The composition joins no docs of several contributors.
     */
    val doc: String? = null,
    /**
     * Each layer from which a merged point contributes, with the document of its first such point
     * (`docs/specs/presets-spec.md` §15.3). The interposition check reads the highest layer above the layer of a
     * reference.
     */
    internal val contributingLayers: Map<LayerId, String> = emptyMap(),
    /**
     * Each layer that has a point on a scope other than [scope], with the scope of its first such point. Such a point
     * is floored (`docs/specs/presets-spec.md` §5.1). From it, the interposition warning names a redefinition of the
     * head (§15.2 and §17.3).
     */
    internal val flooredScopes: Map<LayerId, ExtensibleScope> = emptyMap(),
) : PresetEntry

/**
 * A preset poisoned as a whole, which no invocation can use (`docs/specs/presets-spec.md` §5.1 and §14). Its heads
 * differ among incomparable points, or it is on a cycle of references, or it references a poisoned preset. It keeps its
 * name in the table, and an invocation of it is a located error that names [contributors].
 */
class PoisonedPreset(
    override val name: String,
    val contributors: List<PoisonContributor>,
    /**
     * Why the name is poisoned, as a clause with no enclosing parentheses, which the error of an invocation writes in
     * parentheses after [contributors]. For incomparable heads, it is the detail of a poisoned cell, such as
     * `incomparable — neither depends on the other`. A cycle gives `preset reference cycle: a → b → a`, and a reference
     * to a poisoned preset `references poisoned preset 'y' (via …)`.
     */
    val detail: String,
    override val shadowedBy: String? = null,
) : PresetEntry

/**
 * The table of the named presets that the contributions of a build declare (`docs/specs/presets-spec.md` §5 and §14).
 * [PresetComposer.compose] builds it, [DefaultsResolution.presets] holds it, and the resolver of
 * [DefaultsResolution.presetResolver] resolves invocations against it. A name whose key is not an identifier has no
 * entry. Neither has a name none of whose heads resolves, unless it is on a cycle of references or references a
 * poisoned preset.
 *
 * The table never changes after [of] builds it, so that parallel evaluations read it with no lock, as they read a
 * [DefaultsEnvironment].
 */
class PresetTable private constructor(private val byName: Map<String, PresetEntry>) {
    /**
     * Every entry by its name. In a table that [PresetComposer.compose] returns, the names are in the order in which
     * the contributions first declare them.
     */
    fun entries(): Map<String, PresetEntry> = byName

    operator fun get(name: String): PresetEntry? = byName[name]

    val isEmpty: Boolean get() = byName.isEmpty()

    companion object {
        val EMPTY = PresetTable(emptyMap())

        /**
         * A table of a copy of [byName].
         *
         * Deliberate: it copies [byName], and does not keep it. For each name, [PresetComposer.compose] builds a table
         * of the names composed so far, off one map that it goes on filling. A table that kept that map would hold the
         * later entries.
         */
        internal fun of(byName: Map<String, PresetEntry>): PresetTable =
            if (byName.isEmpty()) EMPTY else PresetTable(LinkedHashMap(byName))
    }
}
// endregion

// region Preset composition
/**
 * The result of [PresetComposer.compose], the [table] with the diagnostics of the composition, which
 * [DefaultsComposer.buildEnvironment] adds to those of the ambient fold ([DefaultsEnvironment.withExtraDiagnostics]).
 */
internal class PresetResult(
    val table: PresetTable,
    val errors: List<EvalError>,
    val warnings: List<RegistryWarning>,
    /**
     * The tree of each named rule, by the identity of the rule, from the folds of the names. No key is in the map of
     * the ambient fold, since a named rule is not an element of a `[default]` list. [DefaultsComposer.buildEnvironment]
     * joins the two maps into the cache of its rule resolver (`docs/specs/defaults-as-typed-data.md` §4.4).
     *
     * Deliberate: an evaluation embeds the tree of a named rule from that cache, and does not resolve the rule again.
     * That resolution has no preset table, and would give the same tree only for a rule with no reference and no
     * refined head.
     */
    val effectiveByRule: Map<NamedBlock, EffectiveDefaultsEntry> = emptyMap(),
)

/**
 * An occurrence in a named rule that may reference another preset, in its body or as its head
 * (`docs/specs/presets-spec.md` §14 and §17.3). [name] is the referenced name, and [loc] and [endLoc] are the range of
 * the occurrence. It is the head of a block at a value position, the name of a property, or the rule's head. A caller
 * locates a diagnostic of the reference there, and not at the rule.
 * [PresetComposer.referenceSites] finds the sites, for the graph of the composition, its interposition check (§15.3),
 * and the check of reference visibility ([presetReferenceSites], §15.1).
 */
data class PresetReferenceSite(val name: String, val loc: Int, val endLoc: Int)

/**
 * The composition of the preset table (`docs/specs/presets-spec.md` §5.1 and §14). [DefaultsComposer.buildEnvironment]
 * calls [compose] after the ambient fold, over the same contributions. A separate [DefaultsEngine] folds the rules of
 * each name, so that they compose by the cell algebra of the ambient rules.
 */
internal object PresetComposer {
    private val PRESET_KEY_PATTERN = Regex("^[a-zA-Z_][a-zA-Z0-9_-]*$")

    /**
     * The invoking layer of the resolver of references while the table composes, a label of no [Layers]. A reference at
     * the top of a body merges over the empty environment, where no cell compares the invoking layer.
     *
     * TODO: Compose a value-position reference nested in the body of another value-position reference, when one
     * container leaf is written in both. Today the body evaluator of `:xdl-eval` merges the inner reference over the
     * view of the outer one, and not over the empty environment. The re-fold of the container cell then asks
     * [Layers.precedence] of this label, which throws `IllegalStateException`. An example is
     * `c: holder { a refA { inner refB {} } }`, where `inner { tags … }` is written in `refA` and `tags` in `refB`. At
     * a scalar leaf nothing throws, and the composition poisons the leaf, which `docs/specs/presets-spec.md` §17.2
     * states as an open question.
     */
    private const val COMPOSE_INVOKING_LAYER = "compose"

    private class Point(
        val layer: LayerId,
        val contributor: ContributorId,
        val documentName: String,
        val keyLoc: Int,
        val keyEndLoc: Int,
        val rule: NamedBlock,
        /** The doc comment of the entry ([NamedRule.doc]), which [PresetLayer.doc] takes from the definition site. */
        val doc: String?,
    )

    private class Candidate(val point: Point, val head: DefaultsEntryResolver.HeadResolution) {
        /** The only scope of the head, since the head of a preset is a root, an extension or a record. */
        val scope: ExtensibleScope get() = head.fanOut.first()
    }

    /**
     * The table of the named rules of [contributions], composed name by name, with the diagnostics of the composition
     * (`docs/specs/presets-spec.md` §5.1 and §14). The names compose in the order of the reference graph, whose edges
     * are the reference sites of the rules ([referenceSites]). The name of a site composes before the name of its rule,
     * unless both are on one cycle.
     */
    fun compose(
        contributions: List<Contribution>,
        layers: Layers,
        authority: AuthorityOrder,
        registry: SchemaRegistry,
    ): PresetResult {
        val byName = LinkedHashMap<String, MutableList<Point>>()
        for (c in contributions) {
            for (nr in c.presetRules) {
                byName.getOrPut(nr.name) { ArrayList() } += Point(c.layer, c.contributor, c.documentName, nr.keyLoc, nr.keyEndLoc, nr.rule, nr.doc)
            }
        }
        if (byName.isEmpty()) return PresetResult(PresetTable.EMPTY, emptyList(), emptyList())

        val errors = ArrayList<EvalError>()
        val warnings = ArrayList<RegistryWarning>()
        val entries = LinkedHashMap<String, PresetEntry>()
        val effectiveByRule = identityMapOf<NamedBlock, EffectiveDefaultsEntry>()
        val headResolver = DefaultsEntryResolver(registry)

        // The reference graph is a function only of the ASTs, the registry and the names. This function computes it
        // before any evaluation, so that the composition stays a function of these inputs (`docs/specs/presets-spec.md`
        // §14).
        val tableNames = byName.keys
        // The walk keeps the sites of each point, since the interposition check below reads them with their ranges.
        val sitesByPoint = HashMap<Point, List<PresetReferenceSite>>()
        val edges: Map<String, Set<String>> = byName.mapValues { (_, points) ->
            val out = LinkedHashSet<String>()
            for (p in points) {
                val sites = referenceSites(p.rule, tableNames, headResolver)
                sitesByPoint[p] = sites
                for (s in sites) out += s.name
            }
            out
        }
        val graph = ReferenceGraph.analyze(tableNames, edges)
        val cycleWarned = HashSet<String>()

        for (name in graph.order) {
            val points = byName.getValue(name)

            if (!PRESET_KEY_PATTERN.matches(name)) {
                for (p in points) {
                    errors += EvalError(
                        loc = p.keyLoc, endLoc = p.keyEndLoc, documentName = p.documentName,
                        message = "preset name '$name' is not an invocable identifier",
                    )
                }
                continue
            }

            val shadow = headResolver.firstConcreteMatchLabel(name)
            if (shadow != null) {
                val first = points.first()
                warnings += RegistryWarning(
                    loc = first.keyLoc, endLoc = first.keyEndLoc, documentName = first.documentName,
                    message = "preset '$name' is shadowed by $shadow and can never be invoked or referenced",
                )
            }

            if (name in graph.cyclic) {
                val members = graph.sccOf.getValue(name)
                val chain = witnessCycle(members, edges)
                val detail = "preset reference cycle: " + chain.joinToString(" → ")
                val contributors = members.sorted().map { m ->
                    val first = byName.getValue(m).first()
                    PoisonContributor(label = m, documentName = first.documentName, loc = first.keyLoc, endLoc = first.keyEndLoc)
                }
                entries[name] = PoisonedPreset(name, contributors, detail, shadow)
                val sccKey = members.min()
                if (cycleWarned.add(sccKey)) {
                    val anchor = byName.getValue(sccKey).first()
                    warnings += RegistryWarning(
                        loc = anchor.keyLoc, endLoc = anchor.keyEndLoc, documentName = anchor.documentName,
                        message = detail,
                        code = DiagnosticCodes.W_DEFAULT_CONFLICT,
                        related = relatedLocations(contributors),
                    )
                }
                continue
            }

            // The resolver of the references of this name's rules, over the entries composed so far. In the order of
            // the graph, the name of each reference site of these rules (`referenceSites`) comes before this name.
            // Both the resolution of the heads below and the fold read this resolver, so that they resolve a head
            // against the same entries. The fold reads it for a reference at a value position and at an activation
            // position (`DefaultsEntryResolver`).
            //
            // Its environment is empty, since the body of a rule has no ambient environment. A reference at the top of
            // a body then gives only the referenced layer. Each of its cells that has no preset takes the referenced
            // name (`stampPreset` in `PresetActivation.kt`). A value-position reference nested in the body of another
            // merges over the view of that reference; see the `TODO` at `COMPOSE_INVOKING_LAYER`.
            val referenceResolver =
                presetResolverFor(PresetTable.of(entries), DefaultsEnvironment.EMPTY, layers, authority, COMPOSE_INVOKING_LAYER, invokingContributor = null)
            val nameHeadResolver = DefaultsEntryResolver(registry, presetResolver = referenceResolver)

            val candidates = ArrayList<Candidate>(points.size)
            for (p in points) {
                val head = nameHeadResolver.resolvePresetHead(p.documentName, p.rule.head, errors) ?: continue
                candidates += Candidate(p, head)
            }
            // With no head resolved, as for a head that names a poisoned preset, nothing folds. A reference to a
            // poisoned name still poisons this name (`docs/specs/presets-spec.md` §14 and §17.3). The name then stays
            // in the table, and is not an unknown name at each invocation.
            if (candidates.isEmpty()) {
                propagatePoison(entries, edges, byName, name, shadow)
                continue
            }

            // The heads of the maximal points must agree (`docs/specs/presets-spec.md` §5.1). The merged points are
            // those on that head that no point on another head floors.
            val antichain = antichain(candidates, layers, authority)
            val distinctHeads = antichain.map { it.scope }.distinct()
            if (distinctHeads.size > 1) {
                entries[name] = wholePoison(name, antichain, warnings, shadow)
                continue
            }

            val winningScope = distinctHeads.first()
            val mergeable = candidates.filter { p ->
                p.scope == winningScope && candidates.none { q -> q.scope != winningScope && dominates(q, p, layers, authority) }
            }

            val batched = mergeable.groupBy { Triple(it.point.layer, it.point.contributor, it.point.documentName) }
            val syntheticContributions = batched.map { (key, cs) ->
                Contribution(key.first, key.second, key.third, rules = cs.map { it.point.rule })
            }

            val nested = DefaultsEngine(registry, layers, authority, referenceResolver, warnNoopRemoves = false).run(syntheticContributions)
            errors += nested.environment.errors
            warnings += nested.environment.warnings
            // See `PresetResult.effectiveByRule`.
            effectiveByRule.putAll(nested.effectiveByRule)

            if (propagatePoison(entries, edges, byName, name, shadow)) continue

            val definition = antichain.first()
            val contributingLayers = LinkedHashMap<LayerId, String>()
            for (m in mergeable) contributingLayers.getOrPut(m.point.layer) { m.point.documentName }
            val flooredScopes = LinkedHashMap<LayerId, ExtensibleScope>()
            // Each point on another scope is floored, since it is below one of the maximal points, which are all on
            // `winningScope`.
            for (c in candidates) {
                if (c.scope == winningScope) continue
                flooredScopes.getOrPut(c.point.layer) { c.scope }
            }
            entries[name] = PresetLayer(
                name = name,
                scope = winningScope,
                environment = markApplied(nested.environment, name, winningScope),
                documentName = definition.point.documentName,
                loc = definition.point.keyLoc,
                endLoc = definition.point.keyEndLoc,
                layer = definition.point.layer.label,
                shadowedBy = shadow,
                doc = definition.point.doc,
                contributingLayers = contributingLayers,
                flooredScopes = flooredScopes,
            )

            // The interposition warning (`docs/specs/presets-spec.md` §15.3) checks only the merged points, since the
            // rules of a floored point take no part in the entry.
            if (edges.getValue(name).isNotEmpty()) {
                checkInterposition(name, mergeable, sitesByPoint, entries, layers, warnings)
            }
        }

        // Deliberate: the entries take the order in which the contributions first declare the names, and not the order
        // of the graph. The order of `PresetTable.entries` then does not depend on the references.
        val ordered = LinkedHashMap<String, PresetEntry>(entries.size)
        for (name in byName.keys) entries[name]?.let { ordered[name] = it }

        return PresetResult(PresetTable.of(ordered), errors, warnings, effectiveByRule)
    }

    /**
     * Whether a name that [name] references is poisoned. Records [name] then as a [PoisonedPreset] whose detail names
     * the first such name, by name order, and its poison (`docs/specs/presets-spec.md` §14).
     *
     * [compose] calls it after the fold, and before it when no head of [name] resolves, as for a head that names a
     * poisoned preset (§17.3). The resolution of the reference, in the fold or of the head, reports the located error.
     * An edge from a spurious site of [referenceSites] has no such error; see the `TODO` there.
     *
     * TODO: Give a reference in the body of a rule whose head does not resolve the located error of §14. Today the
     * composition never walks that body. The reference then poisons [name] with no error at it, and only the head has
     * a located error.
     */
    private fun propagatePoison(
        entries: MutableMap<String, PresetEntry>,
        edges: Map<String, Set<String>>,
        byName: Map<String, List<Point>>,
        name: String,
        shadow: String?,
    ): Boolean {
        val (refName, refPoison) = edges.getValue(name).sorted()
            .firstNotNullOfOrNull { r -> (entries[r] as? PoisonedPreset)?.let { r to it } } ?: return false
        val first = byName.getValue(name).first()
        val contributors = listOf(PoisonContributor(label = name, documentName = first.documentName, loc = first.keyLoc, endLoc = first.keyEndLoc))
        entries[name] = PoisonedPreset(name, contributors, "references poisoned preset '$refName' (via ${refPoison.detail})", shadow)
        return true
    }

    private fun checkInterposition(
        name: String,
        mergeable: List<Candidate>,
        sitesByPoint: Map<Point, List<PresetReferenceSite>>,
        entries: Map<String, PresetEntry>,
        layers: Layers,
        warnings: MutableList<RegistryWarning>,
    ) {
        for (m in mergeable) {
            val sites = sitesByPoint[m.point] ?: continue
            if (sites.isEmpty()) continue
            val ownPrecedence = layers.precedence(m.point.layer)
            val warnedForPoint = HashSet<String>()
            for (site in sites) {
                if (!warnedForPoint.add(site.name)) continue
                // A reference to a poisoned name gets no interposition warning beside the diagnostics of the poison.
                val refLayer = entries[site.name] as? PresetLayer ?: continue
                val interposing = refLayer.contributingLayers.entries
                    .filter { layers.precedence(it.key) > ownPrecedence }
                    .maxByOrNull { layers.precedence(it.key) }
                    ?: continue
                warnings += RegistryWarning(
                    loc = site.loc, endLoc = site.endLoc, documentName = m.point.documentName,
                    message = "preset '$name' references '${site.name}', which a higher " +
                        "'${interposing.key.label}' layer contribution (${interposing.value}) redefines" +
                        headFlipClause(refLayer, ownPrecedence, layers),
                    code = DiagnosticCodes.W_PRESET_INTERPOSITION,
                )
            }
        }
    }

    /**
     * The clause of the interposition warning that names a redefinition of the referenced name's head, or an empty text
     * when there is none (`docs/specs/presets-spec.md` §17.3). The referencing body then validates against another
     * scope (§15.2). It names the scope of the highest floored point at or below [ownPrecedence], the precedence of the
     * layer of the reference. That scope is a head that the referencing rule could have been written against.
     */
    private fun headFlipClause(refLayer: PresetLayer, ownPrecedence: Int, layers: Layers): String {
        val floored = refLayer.flooredScopes.entries
            .filter { layers.precedence(it.key) <= ownPrecedence }
            .maxByOrNull { layers.precedence(it.key) }
            ?: return ""
        return ", redefining its head from ${floored.value.scopeLabel} to ${refLayer.scope.scopeLabel}"
    }

    /**
     * The poison of [name], whose maximal points [antichain] resolve to more than one scope
     * (`docs/specs/presets-spec.md` §5.1). Adds its warning to [warnings], at the second point.
     */
    private fun wholePoison(
        name: String,
        antichain: List<Candidate>,
        warnings: MutableList<RegistryWarning>,
        shadow: String?,
    ): PoisonedPreset {
        val crossContributor = antichain.distinctBy { it.point.contributor }.size > 1
        val detail = if (crossContributor) INCOMPARABLE_DETAIL else SAME_SPECIFICITY_DETAIL
        val contributors = antichain.map { c ->
            val who = if (crossContributor) c.point.contributor.id else c.point.documentName
            PoisonContributor(
                label = "$who = ${c.scope.scopeLabel}",
                documentName = c.point.documentName, loc = c.point.keyLoc, endLoc = c.point.keyEndLoc,
            )
        }
        val anchor = antichain[1]
        warnings += RegistryWarning(
            loc = anchor.point.keyLoc, endLoc = anchor.point.keyEndLoc, documentName = anchor.point.documentName,
            message = "conflicting preset '$name': ${contributors.joinToString(" and ") { it.label }} ($detail)",
            code = DiagnosticCodes.W_DEFAULT_CONFLICT,
            related = relatedLocations(contributors),
        )
        return PoisonedPreset(name, contributors, detail, shadow)
    }

    /**
     * The maximal points of [cands] by layer and authority ([maximalAntichain]). A preset name has no specificity rank,
     * so no group of one contributor is narrowed.
     */
    private fun antichain(cands: List<Candidate>, layers: Layers, authority: AuthorityOrder): List<Candidate> =
        maximalAntichain(cands, { it.point.layer }, { it.point.contributor }, layers, authority)

    /**
     * Whether [q] is strictly above [p]. A point on another head floors every point that it is above
     * (`docs/specs/presets-spec.md` §5.1).
     */
    private fun dominates(q: Candidate, p: Candidate, layers: Layers, authority: AuthorityOrder): Boolean {
        val sq = layers.precedence(q.point.layer)
        val sp = layers.precedence(p.point.layer)
        if (sq != sp) return sq > sp
        return authority.compare(q.point.contributor, p.point.contributor) == Authority.ABOVE
    }

    /**
     * The occurrences in [rule] that may reference another preset, each with its range (`docs/specs/presets-spec.md`
     * §14 and §17.3). The walk takes the rule's head and, at each level of the body, the name of each property and the
     * head of each block value. These are the shapes of a reference at an activation position and at a value position.
     * Which of them is a site is the contract of [presetReferenceSites].
     *
     * The graph of [compose] and the check of reference visibility ([presetReferenceSites]) take their sites from it,
     * so that both take the same names as references.
     *
     * TODO: Take as a site only an occurrence that resolves as a reference (`docs/specs/presets-spec.md` §14 and
     * §17.3). Today the walk does not read the position of an occurrence, as the resolution of the body does. A
     * declared property named like a preset is then a site too. Such a spurious site can close a cycle, which poisons
     * each name on it. For example, `debug: javaLib { debug false }` refers to itself through its property `debug`. A
     * spurious site that names a poisoned preset poisons the rule's name with no located error.
     */
    internal fun referenceSites(rule: NamedBlock, tableNames: Set<String>, headResolver: DefaultsEntryResolver): List<PresetReferenceSite> {
        val found = ArrayList<PresetReferenceSite>()
        fun isReference(candidate: String) = candidate in tableNames && headResolver.firstConcreteMatchLabel(candidate) == null
        fun addIfReference(id: Identifier) {
            if (isReference(id.name)) found += PresetReferenceSite(id.name, id.loc, id.endLoc)
        }
        fun walk(props: List<PropertyAssignment>) {
            for (p in props) {
                addIfReference(p.name)
                when (val v = p.value) {
                    is NamedBlock -> {
                        v.simpleName?.let { addIfReference(it) }
                        walk(v.properties)
                    }
                    is AnonymousBlock -> walk(v.properties)
                    // The walk enters no list or map value, and a literal holds no site.
                    else -> {}
                }
            }
        }
        // A compound or a qualified head has no `simpleName`, and never names a preset (`docs/specs/presets-spec.md` §4
        // and §17.3).
        rule.simpleName?.let { addIfReference(it) }
        walk(rule.properties)
        return found
    }

    /**
     * A cycle through the component [members], from its smallest name back to that name, for the detail of the poison
     * (`docs/specs/presets-spec.md` §14). The walk takes the smallest successor first, so that a component gives one
     * cycle, whatever the order of the contributions. A cycle exists, since each member of a component reaches every
     * member. For a component of one name, which references itself, it is the name twice.
     */
    private fun witnessCycle(members: Set<String>, edges: Map<String, Set<String>>): List<String> {
        val start = members.min()
        fun dfs(current: String, path: MutableList<String>, visited: MutableSet<String>): List<String>? {
            for (next in edges[current].orEmpty().filter { it in members }.sorted()) {
                if (next == start) return path + start
                if (next !in visited) {
                    visited += next
                    path += next
                    dfs(next, path, visited)?.let { return it }
                    path.removeAt(path.size - 1)
                    visited -= next
                }
            }
            return null
        }
        return dfs(start, mutableListOf(start), mutableSetOf(start)) ?: listOf(start, start)
    }
}

/**
 * The analysis of the graph of preset references (`docs/specs/presets-spec.md` §14), from its reachability
 * ([transitiveClosure]). [PresetComposer.compose] composes the names in the order it gives, and poisons the names on a
 * cycle.
 */
private object ReferenceGraph {
    /** The result of [analyze]. */
    class Analysis(
        /**
         * The members of each node's strongly connected component. The component of a node that is on no cycle through
         * another node holds only that node.
         */
        val sccOf: Map<String, Set<String>>,
        /** The nodes that reach themselves, on a component of several nodes or by a reference to themselves. */
        val cyclic: Set<String>,
        /**
         * Every node, after the nodes it references, with the members of a component next to each other. Ties go by
         * name, so that the order does not depend on the order of the input.
         */
        val order: List<String>,
    )

    fun analyze(nodes: Set<String>, edges: Map<String, Set<String>>): Analysis {
        if (nodes.isEmpty()) return Analysis(emptyMap(), emptySet(), emptyList())
        val reach = transitiveClosure(nodes, edges)
        val cyclic = nodes.filterTo(LinkedHashSet()) { it in reach.getValue(it) }
        val sccOf = nodes.associateWith { n -> setOf(n) + reach.getValue(n).filter { m -> n in reach.getValue(m) } }

        // The analysis names each component by its smallest member, so that the names do not depend on the order of the
        // input. It then orders the components by Kahn's algorithm.
        //
        // Deliberate: each step scans every remaining component, with its references, for the smallest ready one, and
        // keeps no priority queue, for simpler code.
        val sccId: (String) -> String = { n -> sccOf.getValue(n).min() }
        val members: Map<String, List<String>> = nodes.groupBy(sccId).mapValues { (_, ns) -> ns.sorted() }
        val outIds: Map<String, Set<String>> = members.mapValues { (id, ns) ->
            ns.flatMap { n -> edges[n].orEmpty().filter { it in nodes } }.mapTo(LinkedHashSet(), sccId).apply { remove(id) }
        }
        val placed = LinkedHashSet<String>()
        val remaining = members.keys.toMutableList()
        while (remaining.isNotEmpty()) {
            val ready = remaining.filter { id -> outIds.getValue(id).all { it in placed } }
            // `ready` is empty only when the condensation is broken, since the components form no cycle. The scan of
            // `remaining` then keeps the loop finite.
            val next = (ready.ifEmpty { remaining }).min()
            placed += next
            remaining.remove(next)
        }
        val order = placed.flatMap { members.getValue(it) }
        return Analysis(sccOf, cyclic, order)
    }
}
/**
 * [environment], the composed layer of the preset [name], with the marks of what it applies
 * (`docs/specs/presets-spec.md` §6.4; see [xdl.eval.PathNode.appliedPresets]). It marks [name] at its root, with no
 * applier, since it is the preset applied there. It marks each preset that its references brought, with [name] as the
 * applier where the referenced layer left none. A mark that names its applier keeps it.
 */
private fun markApplied(environment: DefaultsEnvironment, name: String, scope: ExtensibleScope): DefaultsEnvironment {
    val marks = LinkedHashMap<ActivationPath, Map<String, AppliedPreset>>()
    for ((path, applied) in environment.appliedPresetsByPath()) {
        marks[path] = applied.mapValuesTo(LinkedHashMap(applied.size)) { (_, a) -> if (a.by == null) a.copy(by = name) else a }
    }
    val root = ActivationPath.of(scope)
    marks[root] = LinkedHashMap(marks[root] ?: emptyMap()).apply { put(name, AppliedPreset(null)) }
    return environment.withAppliedPresets(marks)
}


// endregion
