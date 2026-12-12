package xdl.defaults

import xdl.data.ast.NamedBlock
import xdl.eval.sameFullDescriptor
import xdl.eval.ActivationPath
import xdl.eval.AppliedPreset
import xdl.eval.ActivationOrigin
import xdl.eval.ContainerOrigin
import xdl.eval.ContainerPoison
import xdl.eval.MapOrderPoison
import xdl.eval.DefaultsCell
import xdl.eval.DefaultsEnvironment
import xdl.eval.DiagnosticCodes
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveValue
import xdl.eval.EvalError
import xdl.eval.ExtensibleScope
import xdl.eval.ListComposedCell
import xdl.eval.MapComposedCell
import xdl.eval.NoPresets
import xdl.eval.NoopRemove
import xdl.eval.NoopSort
import xdl.eval.PoisonContributor
import xdl.eval.PoisonPathStep
import xdl.eval.PoisonedCell
import xdl.eval.PresetResolver
import xdl.eval.relatedLocations
import xdl.eval.renderMapOrderConflict
import xdl.eval.renderPoisonPath
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderTypeName
import xdl.eval.RecordPresenceCell
import xdl.eval.RegistryWarning
import xdl.eval.ResolvedDefault
import xdl.eval.ResolvedExtension
import xdl.eval.SchemaRegistry
import xdl.eval.UnionCell
import xdl.eval.kindLabel
import xdl.eval.valueKey

/**
 * The output of [DefaultsComposer.buildEnvironment]. [DefaultsEngine.run] builds the environment and the trees of the
 * ambient rules, and [PresetComposer] composes the preset table from the same contributions.
 */
internal class EnvironmentResult(
    val environment: DefaultsEnvironment,
    /**
     * The tree of each rule that resolved, by the identity of the rule's AST node. The rule resolver of
     * [DefaultsComposer.resolve] returns a tree by reference, so that a rule resolves once.
     */
    val effectiveByRule: Map<NamedBlock, EffectiveDefaultsEntry>,
    val presets: PresetTable = PresetTable.EMPTY,
)

/**
 * The composition of the rules of a list of [Contribution]s ([Contribution.rules]) into a [DefaultsEnvironment]
 * (`docs/specs/composable-defaults-spec.md` §2). It orders the contributions to a cell by [Layers], then by
 * [AuthorityOrder] across contributors, then by the rank of a rule within a contributor (§7.2). A written contribution
 * is above an inherited one ([Plane]) where the layers and the authority leave the two unordered
 * (`docs/specs/presets-spec.md` §17.2). The caller
 * defines the layers and the authority order, and this class names none of them.
 *
 * The declared type of the property of a cell (§7.2) gives the algebra of the cell ([resolveCell]). A scalar
 * cell keeps the highest layer that contributes, and a container cell folds the contributions of every layer
 * ([ContainerCellComposer]). [run] also resolves each rule ([DefaultsEntryResolver]), and keeps its tree for the rule
 * resolver of [DefaultsComposer.resolve].
 */
internal class DefaultsEngine(
    private val registry: SchemaRegistry,
    private val layers: Layers,
    private val authority: AuthorityOrder,
    /**
     * The resolver of the preset references in the bodies of the rules, which [run] passes to each
     * [DefaultsEntryResolver] (`docs/specs/presets-spec.md` §14). It is [NoPresets] for the ambient rules, in whose
     * bodies a reference is an unknown name (§14). [PresetComposer] passes a resolver of the presets that it has
     * composed already, for the fold of one preset.
     */
    private val presetResolver: PresetResolver = NoPresets,
    /**
     * Whether the fold reports `W-COMPOSE-NOOP-REMOVE` for a `remove` that strikes nothing. [PresetComposer] folds each
     * name with false, since a `remove` of a named rule strikes the elements that it meets where the preset is invoked
     * (`docs/specs/presets-spec.md` §6.4), and means remove-if-present there.
     */
    private val warnNoopRemoves: Boolean = true,
) {
    /**
     * A contribution to one cell, with the keys of its rule that order it (`docs/specs/composable-defaults-spec.md`
     * §2).
     */
    private class Cand(
        val layer: LayerId,
        val contributor: ContributorId,
        val rank: Int,
        val value: DefaultsEntryResolver.EntryValue,
        val keyLabel: String,
        /**
         * Whether the contribution is written, referenced or refined ([Plane]).
         *
         * Deliberate: it has no default value, so that every construction passes it. [demoted] copies a candidate,
         * and a copy that left it out would make an inherited candidate a written one.
         */
        val plane: Plane,
    ) {
        /**
         * The default of a scalar or refinement candidate. A cell that [resolveCell] gives to the algebra of a scalar
         * has no candidate of another shape, since its property has one declared type.
         */
        val default: ResolvedDefault get() = (value as DefaultsEntryResolver.EntryValue.Whole).default

        /** The branch of a union candidate, on a cell of a union property; see [default]. */
        val unionBranch: DefaultsEntryResolver.EntryValue.UnionBranch
            get() = value as DefaultsEntryResolver.EntryValue.UnionBranch

        /**
         * This candidate in the cell of a path [distance] steps longer than its rule's, with [PATH_DEMOTION] added to
         * its rank for each step.
         */
        fun demoted(distance: Int): Cand =
            Cand(layer, contributor, rank + PATH_DEMOTION * distance, value, keyLabel, plane)
    }

    // region Path-keyed fold
    /**
     * The candidates at [suffix], a path that reaches the body of a longer path from a nearer head, [distance] steps
     * shorter ([ActivationPath.properSuffixes]).
     */
    private class SuffixCands(val distance: Int, val suffix: ActivationPath, val props: Map<String, List<Cand>>)

    /**
     * The environment of the rules of [contributions] ([Contribution.rules]), with the tree of each rule that resolved,
     * and with no presets.
     */
    fun run(contributions: List<Contribution>): EnvironmentResult {
        val errors = ArrayList<EvalError>()
        val effectiveByRule = identityMapOf<NamedBlock, EffectiveDefaultsEntry>(contributions.size)
        // The candidates of each cell, by rule path and then by property (`docs/specs/composable-defaults-spec.md`
        // §7.2).
        val candidates = HashMap<ActivationPath, HashMap<String, MutableList<Cand>>>()
        // The rules that activated an extension, by the path of the activation's body, in contribution order
        // (`docs/specs/effective-view.md` §3.2). Every rule keeps its entry, since activation is a union of mentions
        // with no winner (`docs/specs/composable-defaults-spec.md` §7). The evaluator activates an extension by these
        // entries, also when no leaf is written in its body.
        //
        // Deliberate: it keys each origin by its exact path, and does not close the paths over their suffixes as the
        // cells are. The evaluator takes the union of the origins over the heads that reach a body
        // (`activationOriginsAt` in `EvaluatorImpl`). A closed index would give it the rule of a shorter path twice.
        val activationOrigins = HashMap<ActivationPath, MutableList<ActivationOrigin>>()
        // The poisoned cells of the referenced layers (`DefaultsEntryResolver.InheritedPoison`), by path and
        // property. They take part in no fold; see `adoptInheritedPoisons`.
        val inheritedPoisons = HashMap<ActivationPath, HashMap<String, DefaultsCell>>()
        // The presets that the references of the rules apply, at their own paths (`docs/specs/presets-spec.md` §6.4).
        // As `activationOrigins`, they are not closed over the suffixes of a path, and a reader takes their union over
        // the heads that reach a path.
        val appliedPresets = HashMap<ActivationPath, LinkedHashMap<String, AppliedPreset>>()
        // The marks of each path, by contributor. A depth ranks the presets of one contributor's preset, such as the
        // references of a refinement above its base (`docs/specs/presets-spec.md` §17.2). The loop after the fold of
        // the contributions takes the least depth of each contributor from its marks, so that the presets of two
        // contributors at one position stay level.
        val marksByContributor = LinkedHashMap<ActivationPath, LinkedHashMap<ContributorId, ArrayList<DefaultsEntryResolver.AppliedMark>>>()

        for (c in contributions) {
            // A resolver for each contribution, since the resolver gives each default the layer of its contribution.
            val ruleList = DefaultsEntryResolver(registry, c.layer.label, presetResolver).resolveRuleList(c.documentName, c.rules)
            errors += ruleList.errors
            for (resolved in ruleList.entries) {
                effectiveByRule[resolved.sourceRule] = resolved.effective
                for (contribution in resolved.contributions) {
                    for (target in contribution.targets) {
                        val cand = Cand(c.layer, c.contributor, resolved.rank, contribution.value, resolved.keyLabel, contribution.plane)
                        candidates.getOrPut(target.path) { HashMap() }
                            .getOrPut(contribution.name) { ArrayList() }.add(cand)
                    }
                }
                for (mark in resolved.appliedMarks) {
                    marksByContributor.getOrPut(mark.path) { LinkedHashMap() }
                        .getOrPut(c.contributor) { ArrayList() }.add(mark)
                }
                for (act in resolved.extActivations) {
                    activationOrigins.getOrPut(act.path) { ArrayList() }
                        .add(ActivationOrigin(act.documentName, act.loc, act.endLoc, act.layer))
                }
                for (poison in resolved.inheritedPoisons) {
                    for (target in poison.targets) {
                        inheritedPoisons.getOrPut(target.path) { HashMap() }[poison.name] = poison.cell
                    }
                }
            }
        }

        val warnings = ArrayList<RegistryWarning>()

        // The paths of the environment are each path that a candidate, an activation or a poison names, and each of
        // its prefixes. A reader takes the cells of the farthest node that it reaches (`PathNode.cells`). The
        // environment adds a prefix that is missing here with no cells. A reader there would read none of the cells
        // of a nearer head.
        val paths = LinkedHashSet<ActivationPath>()
        for (path in candidates.keys) closeOverPrefixes(path, paths)
        for (path in activationOrigins.keys) closeOverPrefixes(path, paths)
        for ((path, byContributor) in marksByContributor) {
            val at = appliedPresets.getOrPut(path) { LinkedHashMap() }
            for (marks in byContributor.values) {
                val base = marks.minOf { it.depth }
                for (mark in marks) {
                    val mine = AppliedPreset(mark.by, mark.depth - base)
                    val prior = at[mark.name]
                    if (prior == null || mine.preferredOver(prior)) at[mark.name] = mine
                }
            }
        }
        for (path in appliedPresets.keys) closeOverPrefixes(path, paths)
        for (path in inheritedPoisons.keys) closeOverPrefixes(path, paths)

        // This loop folds the candidates of each path with those of each proper suffix, demoted by the suffix's
        // distance (`PATH_DEMOTION`). It closes each node over its suffixes, as `PathNode.cells` in `:xdl-eval`
        // requires.
        val cellsByPath = HashMap<ActivationPath, Map<String, DefaultsCell>>(paths.size)
        // A memo of the cell of a property that only one proper suffix of the path writes. Such a cell has the same
        // value or poison at every distance, since a uniform demotion keeps the order of the candidates. With the memo,
        // a build in which many paths reach one cell of a suffix resolves it once.
        //
        // TODO: Give a container cell that the memo reuses the demotion of each path that reads it. Today every such
        // path gets the cell of the distance at which a path first resolved it, by `HashMap` order. The
        // `ContainerOrigin.rank` of its points carries that demotion, which the projection copies into
        // `CompositionOrigin.Contribution.rank`, and `pointFrom` in `PresetActivation.kt` reads.
        val suffixOnlyCells = HashMap<Pair<ActivationPath, String>, DefaultsCell>()
        for (path in paths) {
            val ownProps = candidates[path]
            val suffixProps = ArrayList<SuffixCands>(path.size)
            for ((distance, suffix) in path.properSuffixes()) {
                candidates[suffix]?.let { suffixProps += SuffixCands(distance, suffix, it) }
            }
            val leafNames = LinkedHashSet<String>()
            ownProps?.keys?.let { leafNames.addAll(it) }
            for (reaching in suffixProps) leafNames.addAll(reaching.props.keys)
            if (leafNames.isEmpty()) {
                cellsByPath[path] = emptyMap()
                continue
            }
            val scope = path.innermost
            val cells = HashMap<String, DefaultsCell>(leafNames.size)
            for (name in leafNames) {
                val ownCands = ownProps?.get(name)
                if (ownCands == null) {
                    val contributing = suffixProps.filter { it.props.containsKey(name) }
                    if (contributing.size == 1) {
                        val reaching = contributing[0]
                        cells[name] = suffixOnlyCells.getOrPut(reaching.suffix to name) {
                            val cands = reaching.props.getValue(name).map { it.demoted(reaching.distance) }
                            resolveCell(scope, name, cands, warnings)
                        }
                        continue
                    }
                }
                val cands = if (ownCands == null) ArrayList() else ArrayList<Cand>(ownCands)
                for (reaching in suffixProps) {
                    val leaf = reaching.props[name] ?: continue
                    for (c in leaf) cands += c.demoted(reaching.distance)
                }
                cells[name] = resolveCell(scope, name, cands, warnings)
            }
            cellsByPath[path] = cells
        }

        adoptInheritedPoisons(inheritedPoisons, cellsByPath)

        // The folds of several paths can find one conflict and give equal warnings, of which `distinct` keeps one
        // (`RegistryWarning` is a data class).
        //
        // TODO: Give each of two poisoned cells whose scopes share a kind and a simple name, such as `a.App` and
        // `b.App`, its warning (`docs/specs/composable-defaults-spec.md` §2). Today, when the same rules poison both,
        // their warnings are equal, and `distinct` keeps one. A message names the scope by its kind and simple name.
        val dedupedWarnings = warnings.distinct()
        return EnvironmentResult(
            DefaultsEnvironment.ofPaths(cellsByPath, errors, dedupedWarnings, activationOrigins, appliedPresets),
            effectiveByRule,
        )
    }

    /**
     * Adds [path] and its prefixes to [into]. It stops at a path that [into] holds, since this function added the
     * prefixes of that path with it.
     */
    private fun closeOverPrefixes(path: ActivationPath, into: MutableSet<ActivationPath>) {
        var p: ActivationPath? = path
        while (p != null && into.add(p)) p = p.parent()
    }

    /**
     * Adds to [cellsByPath] each poisoned cell of a referenced layer, at a path and a property where no cell resolved
     * (`docs/specs/presets-spec.md` §17.2). It adds no warning, since the composition of the referenced preset warned
     * of the poison.
     *
     * Deliberate: it is a pass after the fold, and not a branch of the loops of [run], which would test each cell.
     * [poisonsByPath] is empty in a build with no preset reference, and this function then walks nothing.
     */
    private fun adoptInheritedPoisons(
        poisonsByPath: Map<ActivationPath, Map<String, DefaultsCell>>,
        cellsByPath: HashMap<ActivationPath, Map<String, DefaultsCell>>,
    ) {
        for ((path, poisons) in poisonsByPath) {
            val resolved = cellsByPath[path].orEmpty()
            val adopted = poisons.filterKeys { it !in resolved }
            if (adopted.isNotEmpty()) cellsByPath[path] = resolved + adopted
        }
    }

    /**
     * The cell of [prop] on [scope], in the algebra of the property's declared type
     * (`docs/specs/composable-defaults-spec.md` §2). Adds the warnings of the cell to [warnings]. It reads the type
     * from the [DefaultsEntryResolver.EntryValue] of one candidate, since [scope] declares the property once.
     */
    private fun resolveCell(
        scope: ExtensibleScope,
        prop: String,
        cands: List<Cand>,
        warnings: ArrayList<RegistryWarning>,
    ): DefaultsCell {
        // Deliberate: this function reports the repeated contributions once for every algebra, and the function of
        // each algebra does not. See `docs/specs/composable-defaults-spec.md` §12.6.
        reportRedundant(scope, prop, cands, warnings)
        // The type comes from a written candidate where the cell has one (`Plane`). When a written candidate
        // survives the layers and the authority, `antichainSurvivors` keeps only written candidates, which the algebra
        // then reads.
        return when (writtenOrFirst(cands).value) {
            is DefaultsEntryResolver.EntryValue.Whole -> resolveScalarCell(scope, prop, cands, warnings)
            is DefaultsEntryResolver.EntryValue.ListContribution -> resolveListCell(scope, prop, cands, warnings)
            is DefaultsEntryResolver.EntryValue.MapContribution -> resolveMapCell(scope, prop, cands, warnings)
            is DefaultsEntryResolver.EntryValue.RecordPresence -> resolveRecordPresenceCell(cands)
            is DefaultsEntryResolver.EntryValue.UnionBranch -> resolveUnionCell(scope, prop, cands, warnings)
        }
    }
    // endregion

    // region Redundant contributions
    /**
     * Adds a `W-DEFAULT-REDUNDANT` warning to [warnings] for each candidate of [rawCands] that repeats an earlier one
     * of the same contributor, layer and rank (`docs/specs/composable-defaults-spec.md` §12.6). It keeps the first in
     * contribution order, and warns at the assignment of each later one. Two contributors that write one value give no
     * warning (§12.6).
     *
     * It reads the candidates of every layer, those that a higher layer shadows included, since a repeated
     * contribution is dead text either way (§12.6).
     */
    private fun reportRedundant(
        scope: ExtensibleScope,
        prop: String,
        rawCands: List<Cand>,
        warnings: ArrayList<RegistryWarning>,
    ) {
        // Only written candidates count (`docs/specs/presets-spec.md` §17.2).
        val cands = writtenOnly(rawCands)
        if (cands.size < 2) return
        for ((_, group) in cands.groupBy { Triple(it.contributor, it.layer, it.rank) }) {
            if (group.size < 2) continue
            val kept = ArrayList<Cand>(group.size)
            for (c in group) {
                if (kept.any { redundantWith(it.value, c.value) }) warnings += redundantWarning(scope, prop, c)
                else kept += c
            }
        }
    }

    /**
     * Whether [a] and [b] are one contribution, by the test of agreement of their algebra. A
     * [DefaultsEntryResolver.EntryValue.RecordPresence] repeats no other, since a presence carries no value.
     */
    private fun redundantWith(
        a: DefaultsEntryResolver.EntryValue,
        b: DefaultsEntryResolver.EntryValue,
    ): Boolean = when {
        a is DefaultsEntryResolver.EntryValue.Whole && b is DefaultsEntryResolver.EntryValue.Whole ->
            valueKey(a.default.value) == valueKey(b.default.value)
        a is DefaultsEntryResolver.EntryValue.UnionBranch && b is DefaultsEntryResolver.EntryValue.UnionBranch ->
            a.branch == b.branch && sameOptionalValue(a.scalarValue, b.scalarValue)
        a is DefaultsEntryResolver.EntryValue.ListContribution && b is DefaultsEntryResolver.EntryValue.ListContribution ->
            sameFullDescriptor(a.descriptor, b.descriptor)
        a is DefaultsEntryResolver.EntryValue.MapContribution && b is DefaultsEntryResolver.EntryValue.MapContribution ->
            sameFullDescriptor(a.descriptor, b.descriptor)
        else -> false
    }

    /**
     * Whether two values of a union branch are one. A record branch has no value, since its leaves are other cells, at
     * the branch's step, each tested apart.
     */
    private fun sameOptionalValue(a: EffectiveValue?, b: EffectiveValue?): Boolean =
        if (a == null || b == null) a == null && b == null else valueKey(a) == valueKey(b)

    private fun redundantWarning(scope: ExtensibleScope, prop: String, cand: Cand): RegistryWarning {
        val anchor = anchorOf(cand)
        return RegistryWarning(
            loc = anchor.loc,
            endLoc = anchor.endLoc,
            documentName = anchor.documentName,
            message = "redundant default for property '$prop' on ${scope.kindLabel} '${scope.qname.last}': " +
                "${redundantLabel(cand)} repeats an identical contribution at the same specificity " +
                "(${DiagnosticCodes.W_DEFAULT_REDUNDANT})",
            code = DiagnosticCodes.W_DEFAULT_REDUNDANT,
        )
    }

    /**
     * The label of the repeated candidate [cand] in its warning. It is the key label of its rule, with the value of a
     * scalar candidate, as in a poison within one contributor ([label]). The warning names only this later candidate,
     * and not the earlier candidate. The earlier candidate has another label when its rule has another head at the same
     * rank, such as `A & B` before `A & C`.
     */
    private fun redundantLabel(cand: Cand): String = when (cand.value) {
        is DefaultsEntryResolver.EntryValue.Whole -> label(cand, crossContributor = false)
        else -> cand.keyLabel
    }
    // endregion

    // region Warning anchors
    private class Anchor(val documentName: String, val loc: Int, val endLoc: Int)

    private fun anchorOf(cand: Cand): Anchor = when (val v = cand.value) {
        is DefaultsEntryResolver.EntryValue.Whole -> Anchor(v.default.documentName, v.default.loc, v.default.endLoc)
        is DefaultsEntryResolver.EntryValue.ListContribution -> Anchor(v.documentName, v.loc, v.endLoc)
        is DefaultsEntryResolver.EntryValue.MapContribution -> Anchor(v.documentName, v.loc, v.endLoc)
        is DefaultsEntryResolver.EntryValue.RecordPresence -> Anchor(v.documentName, v.loc, v.endLoc)
        is DefaultsEntryResolver.EntryValue.UnionBranch -> Anchor(v.documentName, v.loc, v.endLoc)
    }
    // endregion

    // region Record presence cells
    /**
     * The presence cell of a record property with a body written in a rule (`docs/specs/composable-defaults-spec.md`
     * §7). Presence never poisons, and the cell holds the provenance of [monotonicWinner]. The leaves of the record are
     * other cells, at the path one step deeper.
     */
    private fun resolveRecordPresenceCell(cands: List<Cand>): RecordPresenceCell {
        val winner = monotonicWinner(cands)
        val p = winner.value as DefaultsEntryResolver.EntryValue.RecordPresence
        return RecordPresenceCell(p.scope, p.documentName, p.loc, p.endLoc, p.displayLayer ?: winner.layer.label, p.preset)
    }
    // endregion

    // region Union cells
    /**
     * The cell of a union property (`docs/specs/composable-defaults-spec.md` §7). Adds the warning of a poison to
     * [warnings]. Survivors of [antichainSurvivors] on one branch give a [UnionCell]. Survivors on more than one branch
     * poison the cell, and so do survivors that disagree on the value of a branch other than a record. Survivors on
     * several branches come from incomparable contributors, or from rules of one contributor at one rank. The reduction
     * drops the lower of two ordered candidates. The leaves of a record branch are other cells, at the branch's step.
     */
    private fun resolveUnionCell(
        scope: ExtensibleScope,
        prop: String,
        cands: List<Cand>,
        warnings: ArrayList<RegistryWarning>,
    ): DefaultsCell {
        val survivors = antichainSurvivors(cands)
        val branches = survivors.map { it.unionBranch.branch }.distinct()
        if (branches.size > 1) {
            // The branch is the value that the survivors disagree on, and the message names it in place of a value.
            return unionPoison(scope, prop, survivors, "incomparable branch switch", warnings, namesBranch = true)
        }
        val branch = branches.first()
        val onBranch = survivors.filter { it.unionBranch.branch == branch }
        val header = monotonicWinner(onBranch)
        val hv = header.unionBranch
        if (hv.scalarValue != null) {
            val values = onBranch.map { it.unionBranch.scalarValue!! }
            if (!agreeOnValue(values)) return unionPoison(scope, prop, onBranch, INCOMPARABLE_DETAIL, warnings)
        }
        return UnionCell(
            branch, hv.scalarValue, hv.scope, hv.documentName, hv.loc, hv.endLoc,
            hv.displayLayer ?: header.layer.label, hv.preset,
        )
    }

    /**
     * The label of a conflicting union candidate. It is the name that [whoOf] gives, and when [namesBranch] is true,
     * the `<who> = <what>` form of [label], where `<what>` is the branch, such as `branch R`. It writes the branch as
     * it resolved ([renderTypeName]), so that an anonymous body and a typed one read the same.
     */
    private fun unionBranchLabel(cand: Cand, crossContributor: Boolean, namesBranch: Boolean): String {
        val who = whoOf(cand, crossContributor)
        if (!namesBranch) return who
        return "$who = branch ${renderTypeName(cand.unionBranch.branch)}"
    }

    /**
     * The poisoned cell of the conflicting union candidates [list], whose label names the branch when [namesBranch]
     * is true. Adds its warning to [warnings], at the second candidate. [detail] is the detail of a conflict between
     * contributors, and a conflict between rules of one contributor takes the detail of a scalar cell
     * ([conflictDetail]).
     */
    private fun unionPoison(
        scope: ExtensibleScope,
        prop: String,
        list: List<Cand>,
        detail: String,
        warnings: ArrayList<RegistryWarning>,
        namesBranch: Boolean = false,
    ): PoisonedCell {
        // Deliberate: the test counts contributors, and not candidates. A test of the count of candidates would always
        // hold, since every caller passes two candidates or more. It would label a conflict of one contributor
        // `plugin-a and plugin-a`.
        val crossContributor = isCrossContributor(list)
        val actualDetail = conflictDetail(crossContributor, detail)
        val contributors = list.map { cand ->
            val cv = cand.unionBranch
            PoisonContributor(
                unionBranchLabel(cand, crossContributor, namesBranch),
                cv.documentName, cv.loc, cv.endLoc,
                valueLiteral = cv.scalarValue?.let { renderValue(it) },
            )
        }
        warnings += conflictWarning(scope, prop, contributors, actualDetail, anchorOf(list[1]))
        // TODO: Give the poisoned cell the layer of its contributors. Today its `layer` is null, so an activated
        // preset that sets the property replaces the poison at any layer (`PoisonedCell.layer`). A clean cell of a
        // layer above the invoking document's stays (`docs/specs/presets-spec.md` §6.3).
        return PoisonedCell(prop, contributors, "($actualDetail)")
    }
    // endregion

    // region Antichain reduction
    /**
     * The first survivor of [cands] ([antichainSurvivors]), whose provenance a presence cell or a union cell holds.
     * The input order makes the choice stable.
     */
    private fun monotonicWinner(cands: List<Cand>): Cand = antichainSurvivors(cands).first()

    /**
     * The survivors of [cands], in input order (`docs/specs/composable-defaults-spec.md` §2 and §7.2). Each reduction
     * keeps a part of what the reduction before it keeps:
     *
     * 1. the candidates of the highest layer;
     * 2. of each contributor, its candidates of its highest plane ([preferWritten]), and of those the ones of its
     *    lowest rank;
     * 3. the candidates of the contributors that no other contributor dominates in [authority];
     * 4. the written candidates, when any is left ([preferWrittenAcross]).
     *
     * Where the layers and the authority do not order two candidates, the plane orders them ([Plane],
     * `docs/specs/presets-spec.md` §17.2). Within a contributor, a written candidate is above a referenced one, and a
     * referenced one above a refined one. This order comes before the rank, since a rule's written body and the layers
     * that it inherits have the rank of the rule. Between contributors, only a written candidate is above an inherited
     * one.
     *
     * It drops the inherited survivors after [maximalAntichain], which does not read [Plane]. A written candidate that
     * the authority drops then outranks no inherited candidate. For example, take `X` above `W` in [authority], and `I`
     * incomparable to both, with written candidates of `W` and inherited ones of `X` and `I`. Those of `X` and `I`
     * survive, and poison the cell when they disagree.
     */
    private fun antichainSurvivors(cands: List<Cand>): List<Cand> {
        val survivors = maximalAntichain(cands, { it.layer }, { it.contributor }, layers, authority) { cs ->
            val group = preferWritten(cs)
            val minRank = group.minOf { it.rank }
            group.filter { it.rank == minRank }
        }
        return preferWrittenAcross(survivors)
    }
    // endregion

    // region Scalar cells
    /**
     * The cell of a scalar or refinement property (`docs/specs/composable-defaults-spec.md` §2). Adds the warning of a
     * poison to [warnings]. The survivors of [antichainSurvivors] that agree on the value give the [ResolvedDefault] of
     * the first. Survivors that disagree poison the cell.
     */
    private fun resolveScalarCell(
        scope: ExtensibleScope,
        prop: String,
        cands: List<Cand>,
        warnings: ArrayList<RegistryWarning>,
    ): DefaultsCell {
        // Two survivors of one contributor with one value are a repeat and not a conflict, since both have its lowest
        // rank (`docs/specs/composable-defaults-spec.md` §12.6). This line keeps one survivor for each contributor and
        // value, so that the label of a poison names the value of a contributor once. A contributor left with two
        // survivors has two values at one rank, which disagree.
        val winning = antichainSurvivors(cands).distinctBy { it.contributor to valueKey(it.default.value) }
        val agree = agreeOnValue(winning.map { it.default.value })
        if (agree) return winning.first().default

        // A poison has its warning whatever configuration reaches the cell (`docs/specs/composable-defaults-spec.md`
        // §2), at the second conflicting contribution.
        val crossContributor = isCrossContributor(winning)
        val detail = conflictDetail(crossContributor, INCOMPARABLE_DETAIL)
        val contributors = winning.map {
            PoisonContributor(
                label(it, crossContributor), it.default.documentName, it.default.loc, it.default.endLoc,
                valueLiteral = renderValue(it.default.value),
            )
        }
        warnings += conflictWarning(scope, prop, contributors, detail, anchorOf(winning[1]))
        // TODO: Give the poisoned cell the layer of its contributors. Today its `layer` is null, so an activated
        // preset that sets the property replaces the poison at any layer (`PoisonedCell.layer`). A clean cell of a
        // layer above the invoking document's stays (`docs/specs/presets-spec.md` §6.3).
        return PoisonedCell(property = prop, contributors = contributors, detail = "($detail)")
    }
    // endregion

    // region Agreement and conflicts
    /**
     * The label of the conflicting scalar candidate [cand] ([PoisonContributor.label]), with its value where
     * [renderValue] writes one. The label of a value that a preset supplied, by a reference or a refined base
     * (`docs/specs/presets-spec.md` §17.2), also names that preset. The contributor or the rule, such as
     * `root climateControl`, does not say which of two inherited values is which.
     */
    private fun label(cand: Cand, crossContributor: Boolean): String {
        val preset = cand.default.preset?.takeIf { cand.plane != Plane.Written }
        val who = when {
            crossContributor -> cand.contributor.id + (preset?.let { " (preset '$it')" } ?: "")
            preset != null -> "preset '$preset'"
            else -> whoOf(cand, crossContributor = false)
        }
        return renderValue(cand.default.value)?.let { "$who = $it" } ?: who
    }

    /**
     * The name of [cand] in a poison. In a conflict between rules of one contributor, it is the key label of the rule,
     * since the contributor is the same.
     */
    private fun whoOf(cand: Cand, crossContributor: Boolean): String =
        if (crossContributor) cand.contributor.id else cand.keyLabel

    /** Whether [cands] come from more than one contributor, the test [whoOf] and [conflictDetail] take. */
    private fun isCrossContributor(cands: List<Cand>): Boolean = cands.distinctBy { it.contributor }.size > 1

    private fun conflictDetail(crossContributor: Boolean, crossDetail: String): String =
        if (crossContributor) crossDetail else SAME_SPECIFICITY_DETAIL

    /**
     * Whether [values] are one value.
     *
     * Deliberate: it compares by [valueKey], and not by `==`, which reads the range of a value in its source. Two
     * contributors that write one value at two places agree (`docs/specs/defaults-as-typed-data.md` §0).
     */
    private fun agreeOnValue(values: List<EffectiveValue>): Boolean = values.map { valueKey(it) }.distinct().size == 1

    /**
     * The `W-DEFAULT-CONFLICT` warning of a poison of [prop] on [scope], at [anchor]. Every poison but a conflict of
     * entry order ([orderConflictWarning]) takes this message, in which [path] names a poisoned leaf of a container
     * ([renderPoisonPath], `docs/specs/composable-defaults-spec.md` §6.4).
     */
    private fun conflictWarning(
        scope: ExtensibleScope,
        prop: String,
        contributors: List<PoisonContributor>,
        detail: String,
        anchor: Anchor,
        path: List<PoisonPathStep> = emptyList(),
    ): RegistryWarning = RegistryWarning(
        loc = anchor.loc,
        endLoc = anchor.endLoc,
        documentName = anchor.documentName,
        message = "conflicting defaults for property '$prop'${renderPoisonPath(path)} on ${scope.kindLabel} " +
            "'${scope.qname.last}': ${contributors.joinToString(" and ") { it.label }} ($detail)",
        code = DiagnosticCodes.W_DEFAULT_CONFLICT,
        related = relatedLocations(contributors),
    )
    // endregion

    // region Container cells
    // The cells of the list algebra (`docs/specs/composable-defaults-spec.md` §5) and of the map algebra (§6).

    private fun resolveListCell(
        scope: ExtensibleScope,
        prop: String,
        cands: List<Cand>,
        warnings: ArrayList<RegistryWarning>,
    ): ListComposedCell {
        val points = cands.map { c ->
            val v = c.value as DefaultsEntryResolver.EntryValue.ListContribution
            ContainerCellComposer.ContainerPoint(
                c.layer, c.contributor, c.rank, v.descriptor, v.documentName, v.loc, v.endLoc,
                v.displayOrigin?.label ?: c.keyLabel, v.scope, c.plane, v.displayOrigin, v.inheritedFrom, v.inheritedLevel,
            )
        }
        val cell = ContainerCellComposer.resolveList(points, layers, authority)
        cell.cellPoison?.let { warnings += containerWarning(scope, prop, it) }
        if (warnNoopRemoves) for (noop in cell.fold.noopRemoves) warnings += noopRemoveWarning(scope, prop, cell.origins, noop)
        return cell
    }

    private fun resolveMapCell(
        scope: ExtensibleScope,
        prop: String,
        cands: List<Cand>,
        warnings: ArrayList<RegistryWarning>,
    ): MapComposedCell {
        val points = cands.map { c ->
            val v = c.value as DefaultsEntryResolver.EntryValue.MapContribution
            ContainerCellComposer.ContainerPoint(
                c.layer, c.contributor, c.rank, v.descriptor, v.documentName, v.loc, v.endLoc,
                v.displayOrigin?.label ?: c.keyLabel, v.scope, c.plane, v.displayOrigin, v.inheritedFrom, v.inheritedLevel,
            )
        }
        val cell = ContainerCellComposer.resolveMap(points, layers, authority)
        cell.cellPoison?.let { warnings += containerWarning(scope, prop, it) }
        for (lp in cell.leafPoisons) warnings += containerWarning(scope, prop, lp.poison, lp.path)
        for (op in cell.orderPoisons) warnings += orderConflictWarning(prop, op)
        // TODO: Warn of a no-op `remove` or `sort` in a nested fold (`docs/specs/composable-defaults-spec.md` §5.1,
        // `docs/specs/map-ordering-spec.md` §1). Such a fold is that of a list or map value of a key, or of a list or
        // map leaf of a record value. Today these two loops read only the cell's own fold, so such an op warns only at
        // the top of a cell.
        if (warnNoopRemoves) for (noop in cell.fold.noopRemoves) warnings += noopRemoveWarning(scope, prop, cell.origins, noop)
        for (noop in cell.fold.noopSorts) warnings += noopSortWarning(scope, prop, cell.origins, noop)
        return cell
    }

    /**
     * The `W-COMPOSE-NOOP-SORT` warning of [noop] (`docs/specs/map-ordering-spec.md` §1), at the contribution in which
     * the `sort` is written.
     */
    private fun noopSortWarning(
        scope: ExtensibleScope,
        prop: String,
        origins: List<ContainerOrigin>,
        noop: NoopSort,
    ): RegistryWarning {
        val sorter = origins[noop.sorterIndex]
        val keyPart = renderValue(noop.key)?.let { " $it" } ?: ""
        return RegistryWarning(
            loc = sorter.loc,
            endLoc = sorter.endLoc,
            documentName = sorter.documentName,
            message = "'sort'$keyPart in property '$prop' on ${scope.kindLabel} '${scope.qname.last}' " +
                "(${sorter.documentName}, ${sorter.layer}) matches no contributed key (${DiagnosticCodes.W_COMPOSE_NOOP_SORT})",
            code = DiagnosticCodes.W_COMPOSE_NOOP_SORT,
        )
    }

    /**
     * The `W-COMPOSE-ORDER-CONFLICT` warning of [poison], a conflict of entry order
     * (`docs/specs/map-ordering-spec.md` §1).
     */
    private fun orderConflictWarning(prop: String, poison: MapOrderPoison): RegistryWarning =
        RegistryWarning(
            loc = poison.anchorLoc,
            endLoc = poison.anchorEndLoc,
            documentName = poison.anchorDocumentName,
            message = renderMapOrderConflict(prop, poison),
            code = DiagnosticCodes.W_COMPOSE_ORDER_CONFLICT,
            related = relatedLocations(poison.cycle.map { it.contributor }.distinct()),
        )

    /**
     * The `W-COMPOSE-NOOP-REMOVE` warning of [noop] (`docs/specs/composable-defaults-spec.md` §5.1 and §6.1), at the
     * contribution in which the `remove` is written.
     */
    private fun noopRemoveWarning(
        scope: ExtensibleScope,
        prop: String,
        origins: List<ContainerOrigin>,
        noop: NoopRemove,
    ): RegistryWarning {
        val remover = origins[noop.removerIndex]
        val valuePart = renderValue(noop.target)?.let { " $it" } ?: ""
        return RegistryWarning(
            loc = remover.loc,
            endLoc = remover.endLoc,
            documentName = remover.documentName,
            message = "'remove'$valuePart in property '$prop' on ${scope.kindLabel} '${scope.qname.last}' " +
                "(${remover.documentName}, ${remover.layer}) matches nothing below it (${DiagnosticCodes.W_COMPOSE_NOOP_REMOVE})",
            code = DiagnosticCodes.W_COMPOSE_NOOP_REMOVE,
        )
    }

    private fun containerWarning(
        scope: ExtensibleScope,
        prop: String,
        poison: ContainerPoison,
        path: List<PoisonPathStep> = emptyList(),
    ): RegistryWarning = conflictWarning(
        scope, prop, poison.contributors, poison.detail,
        Anchor(poison.anchorDocumentName, poison.anchorLoc, poison.anchorEndLoc), path,
    )
    // endregion

    private companion object {
        /**
         * The [Plane.Written] candidates of [cands].
         *
         * Deliberate: it returns [cands] itself when none is inherited, and does not filter it into a new list. Every
         * candidate of a build with no preset reference is written, and the function then only scans [cands].
         */
        fun writtenOnly(cands: List<Cand>): List<Cand> =
            if (cands.all { it.plane == Plane.Written }) cands else cands.filter { it.plane == Plane.Written }

        /**
         * The candidates of [cands] on the highest plane present, written above referenced above refined, within one
         * contributor (`docs/specs/presets-spec.md` §17.2). A group with no written candidate still resolves. It
         * returns [cands] itself when every candidate is on one plane, as in a build with no preset reference.
         */
        fun preferWritten(cands: List<Cand>): List<Cand> {
            val first = cands.firstOrNull()?.plane ?: return cands
            if (cands.all { it.plane == first }) return cands
            val best = cands.minOf { it.plane.ordinal }
            return cands.filter { it.plane.ordinal == best }
        }

        /**
         * The candidates of [cands] on the highest plane among contributors: the written ones when any is written, or
         * else all of them, since a referenced and a refined candidate of different contributors are unordered
         * (`docs/specs/presets-spec.md` §17.2). It returns [cands] itself when no filter applies.
         */
        fun preferWrittenAcross(cands: List<Cand>): List<Cand> {
            if (cands.all { it.plane == Plane.Written } || cands.none { it.plane == Plane.Written }) return cands
            return cands.filter { it.plane == Plane.Written }
        }

        /** The first candidate of [cands] on the highest plane present, the key [resolveCell] dispatches on. */
        fun writtenOrFirst(cands: List<Cand>): Cand {
            val best = cands.minOf { it.plane.ordinal }
            return cands.first { it.plane.ordinal == best }
        }


        /**
         * The demotion of the rank of a candidate for each step by which its rule's path is shorter than its cell's
         * ([ActivationPath.properSuffixes]). With it, the composition applies the order of path length of
         * [ActivationPath] (`docs/specs/composable-defaults-spec.md` §7.2).
         *
         * It is above the highest rank of a rule, [DefaultsEntryResolver.RANK_TRAIT], so that no rank makes up for a
         * step. The candidates at one distance take the same demotion, and keep the order of their ranks.
         */
        const val PATH_DEMOTION = 100

        /**
         * The literal that the label of a poison spells for the value [v], or null for a value that is not a primitive.
         * The [PoisonContributor.valueLiteral] of a contributor is this literal too, so that the label and the literal
         * spell one value the same way.
         *
         * Deliberate: it gives no text for a compound value, rather than a text of its tree, since the message of a
         * poison is one line. The label is then only the name ([whoOf]).
         */
        fun renderValue(v: EffectiveValue): String? = (v as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) }
    }
}
