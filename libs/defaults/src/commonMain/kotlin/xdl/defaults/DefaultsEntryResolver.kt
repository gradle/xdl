package xdl.defaults

import xdl.data.ast.NamedBlock
import xdl.data.ast.QualifiedName as ConfigQualifiedName
import xdl.data.ast.headText
import xdl.eval.ActivationPath
import xdl.eval.Step
import xdl.eval.BodyEvaluator
import xdl.eval.ContainerContribution
import xdl.eval.ContainerOrigin
import xdl.eval.DefaultsCell
import xdl.eval.DiagnosticCodes
import xdl.eval.DiagnosticData
import xdl.eval.DefaultsEnvironment
import xdl.eval.DidYouMean
import xdl.eval.EffectiveContainerContribution
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.EvalError
import xdl.eval.Evaluator
import xdl.eval.ExtensibleScope
import xdl.eval.ListComposedCell
import xdl.eval.ListDescriptor
import xdl.eval.MapComposedCell
import xdl.eval.MapDescriptor
import xdl.eval.NoPresets
import xdl.eval.PoisonedCell
import xdl.eval.PresetResolution
import xdl.eval.PresetResolver
import xdl.eval.Provenance
import xdl.eval.QName
import xdl.eval.RecordPresenceCell
import xdl.eval.ResolvedDefault
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedTrait
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.ScopeKey
import xdl.eval.TraitMembers
import xdl.eval.UnionCell
import xdl.eval.containsDefaultRule
import xdl.eval.declaredProperties
import xdl.eval.isQuotationOnly
import xdl.eval.recordBranchNamed
import xdl.eval.renderScopeLabel
import xdl.eval.renderTypeName

/**
 * The resolution of a quoted rule, a [NamedBlock] in a `[default]` list or as a value of a `[String: default]` map. It
 * resolves the rule's head to the scopes the rule reaches, then walks the body against them. One evaluation of the body
 * gives two results (`docs/specs/defaults-as-typed-data.md` §5). The first is the [EffectiveDefaultsEntry] that the
 * evaluator embeds in the tree. The second is the contributions that [DefaultsEngine] folds, each with its cells
 * ([ResolvedRule]). The body of a value-position reference is the exception, walked twice ([silentTwin]).
 *
 * A bare head resolves in the widened namespace of `docs/specs/defaults-as-typed-data.md` §3.1, and a qualified head
 * by its qname, with no preset table ([resolveAbsoluteHead]). A compound head is a trait intersection
 * ([resolveCompoundHead]). A [BodyEvaluator] evaluates the values of the body eagerly, with no defaults, and reports a
 * mistake in a nested record at the rule.
 */
internal class DefaultsEntryResolver(
    private val registry: SchemaRegistry,
    /**
     * The label of the layer that the contributions and the activations carry, such as `"settings"`
     * ([ResolvedDefault.layer]). It is empty for a caller that reads no contribution, such as
     * [DefaultsComposer.ruleResolver].
     */
    private val layer: String = "",
    /**
     * The resolver of the presets that the rule references (`docs/specs/presets-spec.md` §14). It is [NoPresets] for
     * an ambient rule, whose body references none. During the composition of the presets, it holds the presets composed
     * before this one.
     *
     * The [BodyEvaluator] takes it and builds the record that a value-position reference shows (§17.5). The walk reads
     * it itself at three places:
     *
     * - [valueReference], for the contributions of the same reference;
     * - [handleUnknown], for an activation-position reference;
     * - [headFromTable], for a head that names another preset (§17.3).
     */
    private val presetResolver: PresetResolver = NoPresets,
) {

    // region Resolved rule
    /**
     * What one assignment of a rule body contributes to its cell. [DefaultsEngine] picks the algebra of the cell by its
     * case.
     */
    sealed interface EntryValue {
        /**
         * The value of a scalar or a refinement, which the projection places whole. A cell never holds it beside a
         * [RecordPresence], since a record or a union value always decomposes, a value-position reference included
         * (`docs/specs/presets-spec.md` §17.5).
         */
        data class Whole(val default: ResolvedDefault) : EntryValue

        /**
         * The descriptor of a list written in a rule body (`docs/specs/composable-defaults-spec.md` §4). [loc] and
         * [endLoc] are the range of the assignment, in [documentName].
         */
        data class ListContribution(
            val descriptor: ListDescriptor,
            val documentName: String,
            val loc: Int,
            val endLoc: Int,
            /** The key of the head of the rule in which the list is written; see [ContainerOrigin.scope]. */
            val scope: ScopeKey,
            /**
             * The origin of an inherited descriptor at its definition site, which the composed cell keeps
             * ([inheritCell]), or null for a written one.
             */
            val displayOrigin: ContainerOrigin? = null,
            /** The cell of an inherited descriptor; see [ContainerCellComposer.ContainerPoint.inheritedFrom]. */
            val inheritedFrom: Any? = null,
            /** The level of an inherited descriptor; see [ContainerCellComposer.ContainerPoint.inheritedLevel]. */
            val inheritedLevel: Int = 0,
        ) : EntryValue

        /** The same as [ListContribution], for a map. */
        data class MapContribution(
            val descriptor: MapDescriptor,
            val documentName: String,
            val loc: Int,
            val endLoc: Int,
            val scope: ScopeKey,
            val displayOrigin: ContainerOrigin? = null,
            val inheritedFrom: Any? = null,
            val inheritedLevel: Int = 0,
        ) : EntryValue

        /**
         * The presence of a nested record written in a rule body. With it, the evaluation materializes the record when
         * it is not written in the configuration (`docs/specs/composable-defaults-spec.md` §7.2). The leaves of the
         * body are contributions of their own, a step deeper ([stepTargets]). [loc] and [endLoc] are the range of the
         * assignment, in [documentName].
         */
        data class RecordPresence(
            val documentName: String,
            val loc: Int,
            val endLoc: Int,
            /** The key of the rule's head, which the provenance of the record names. */
            val scope: ScopeKey,
            override val displayLayer: String? = null,
            override val preset: String? = null,
        ) : EntryValue, Restamped

        /**
         * The branch that a rule body selects at a union-typed property (`docs/specs/composable-defaults-spec.md` §7).
         * The leaves of the body of a record branch are contributions a step deeper, through the branch
         * ([stepTargets]). [loc] and [endLoc] are the range of the assignment, in [documentName].
         */
        data class UnionBranch(
            val branch: ResolvedType,
            /** The value of a scalar branch, such as `u 5`, or null for a record branch. */
            val scalarValue: EffectiveValue?,
            val documentName: String,
            val loc: Int,
            val endLoc: Int,
            /** The key of the rule's head; see [RecordPresence.scope]. */
            val scope: ScopeKey,
            override val displayLayer: String? = null,
            override val preset: String? = null,
        ) : EntryValue, Restamped

        /**
         * The display fields of a presence or a union branch, whose cell the composition builds again from the winning
         * candidate (`resolveRecordPresenceCell` and `resolveUnionCell` in `DefaultsEngine.kt`). An inherited
         * contribution carries in them the layer and the preset of its definition site, whose display an inherited cell
         * keeps (`docs/specs/presets-spec.md` §17.2). Without them, the rebuilt cell would show the layer of the
         * referencing point and no preset. Both are null for a written contribution, whose display fields are those of
         * the winning candidate.
         *
         * [Whole] carries its cell, a [ResolvedDefault], which the composition does not build again. A container case
         * carries a [ContainerOrigin] instead, since a container cell has an origin for each point.
         */
        sealed interface Restamped {
            val displayLayer: String?
            val preset: String?
        }
    }

    /**
     * The rule path of a body of the walk, which keys the cells of the contributions of that body
     * (`docs/specs/composable-defaults-spec.md` §7.2). The walk starts a path at each scope of the rule's fan-out, and
     * each nested record, union branch and extension activation adds a step ([stepTargets]).
     */
    data class CellTarget(val path: ActivationPath) {
        /** The scope of the body, whose message of an unknown property and whose extensions the walk reads. */
        val scope: ExtensibleScope get() = path.innermost
    }

    /**
     * An extension activation, `<ext> { … }`, written in a rule body. [path] is the path of the activation's body,
     * whose last step is the extension's. [DefaultsEngine] marks the path present, so that the extension activates also
     * when its body contributes no leaf (`docs/specs/composable-defaults-spec.md` §7). A rule headed by an extension
     * gives no activation at its head, since it supplies defaults to the extension and does not activate it.
     *
     * [documentName], [loc], [endLoc] and [layer] are the origin of the activation, which [xdl.eval.ActivationOrigin]
     * carries (`docs/specs/effective-view.md` §3.2). They are the document and the range of the extension's name where
     * it is written in a rule, and the label of the rule's layer. An example of the name is `dependencies` in
     * `Component { dependencies { … } }`.
     */
    class ExtActivation(
        val path: ActivationPath,
        val documentName: String,
        val loc: Int,
        val endLoc: Int,
        val layer: String,
    )

    /**
     * One contribution of a rule to the cell [name] at each of [targets] (`docs/specs/composable-defaults-spec.md`
     * §7.2). A top-level assignment has a cell at each scope of the fan-out, with no step. A nested one has its cells a
     * step deeper for each body around it. Each contribution takes the rank of its rule ([ResolvedRule.rank]). Its
     * [value] carries the key of the rule's head, or that of the definition site for an inherited contribution.
     */
    class LeafContribution(
        val targets: List<CellTarget>,
        val name: String,
        val value: EntryValue,
        /**
         * [Plane.Written] for what is written in the rule's body. [Plane.Referenced] for a cell of a layer referenced in
         * the body ([inheritLayer]), and for the branch that a value-position reference selects
         * ([handleUnionProperty]). [Plane.Refined] for a cell of the base that a refining head inherits ([buildEntry]).
         */
        val plane: Plane = Plane.Written,
    )

    /**
     * A cell of a referenced layer that holds a poison, a [PoisonedCell] or a container cell with a `cellPoison`. It is
     * not a contribution. [DefaultsEngine] adopts [cell] at [name] on [targets] only when no cell resolves there
     * (`docs/specs/presets-spec.md` §17.2). It does not repeat the warning of the composition of the referenced preset.
     */
    class InheritedPoison(val targets: List<CellTarget>, val name: String, val cell: DefaultsCell)

    /**
     * A preset that a reference or a refined base applies at [path] (`docs/specs/presets-spec.md` §6.4): a mark of the
     * referenced layer, re-rooted with its cells. [by] is the preset that applied it there, or null at the root of the
     * referenced layer, where [PresetComposer] fills in the referencing preset. [depth] counts the refined heads that
     * it came through ([xdl.eval.AppliedPreset.depth]).
     */
    class AppliedMark(val path: ActivationPath, val name: String, val by: String?, val depth: Int = 0)

    /** A resolved rule: the entry that the evaluator embeds, and what [DefaultsEngine] folds. */
    class ResolvedRule(
        /** The rule as parsed, by whose identity the fold caches [effective] ([DefaultsComposer.resolve]). */
        val sourceRule: NamedBlock,
        val effective: EffectiveDefaultsEntry,
        val fanOut: List<ExtensibleScope>,
        /** The rank of the rule's head; see [HeadResolution.rank]. */
        val rank: Int,
        /**
         * The label of the key of the head, which names the rule in a conflict between two rules of one contributor.
         */
        val keyLabel: String,
        val contributions: List<LeafContribution>,
        val extActivations: List<ExtActivation>,
        val inheritedPoisons: List<InheritedPoison>,
        /** The presets that the references of the rule apply, and where (`docs/specs/presets-spec.md` §6.4). */
        val appliedMarks: List<AppliedMark> = emptyList(),
    )

    /** The result of [resolveRuleList]: the rules that resolved, and the errors of every head and every body. */
    class ResolvedRuleList(
        val entries: List<ResolvedRule>,
        val errors: List<EvalError>,
    )
    // endregion

    /**
     * The resolution of [rules], one rule list of the document [doc] ([xdl.eval.DefaultsInput]). The rules share one
     * [BodyEvaluator], whose errors it drains once at the end. A rule whose head does not resolve gives no
     * [ResolvedRule], and its error is in the result.
     */
    fun resolveRuleList(doc: String, rules: List<NamedBlock>): ResolvedRuleList {
        val errors = ArrayList<EvalError>()
        val resolved = ArrayList<ResolvedRule>(rules.size)
        // The handle applies no defaults (`BodyEvaluator`), since the environment that this resolution feeds is not
        // built yet (`docs/specs/defaults-as-typed-data.md` §4.1). A new handle for each rule list keeps the handles
        // unshared between parallel evaluations.
        val bodyEval = Evaluator.bodyEvaluator(registry, presetResolver)
        for (rule in rules) {
            resolveOne(doc, rule, bodyEval, errors)?.let { resolved += it }
        }
        // Each error of the handle names a configuration as its document (`BodyEvaluator.takeErrors`).
        for (e in bodyEval.takeErrors()) errors += e.copy(documentName = doc)
        return ResolvedRuleList(resolved, errors)
    }

    private fun resolveOne(
        doc: String,
        rule: NamedBlock,
        bodyEval: BodyEvaluator,
        errors: MutableList<EvalError>,
    ): ResolvedRule? {
        val resolved = resolveHead(doc, rule.head, errors) ?: return null
        return buildEntry(doc, rule, resolved, bodyEval, errors)
    }

    // region Head resolution
    // See `docs/specs/defaults-as-typed-data.md` §3.1.

    /**
     * A declaration that a head names, with its kind. A set of matches holds each declaration once, whatever spelling
     * named it, since two matches of one declaration are equal ([ResolvedRoot.equals]).
     */
    private sealed interface Match {
        data class Root(val t: ResolvedRoot) : Match
        data class Ext(val e: ResolvedExtension) : Match
        data class Trt(val t: ResolvedTrait) : Match
        data class Rec(val r: ResolvedRecord) : Match
    }

    /** A resolved rule head, which the walk of the body reads, and which [resolvePresetHead] gives for a named rule. */
    class HeadResolution(
        /** The scopes that the rule reaches, each the head of the rule paths of its contributions ([CellTarget]). */
        val fanOut: List<ExtensibleScope>,
        /** The properties that the top level of the body may assign. */
        val validProps: List<ResolvedProperty>,
        val key: ScopeKey,
        /** The specificity rank of the head, from [RANK_ROOT] to [RANK_TRAIT]. */
        val rank: Int,
        /** The head in the error of a property that it does not declare, such as `root 'javaLib'`. */
        val declaringLabel: String,
        /**
         * The composed layer of the base preset, when the head names another preset (`docs/specs/presets-spec.md`
         * §17.3), or null when it names a schema declaration. [buildEntry] folds its cells as inherited points on
         * [Plane.Refined] ([inheritLayer]). A refining rule is otherwise a rule that names the base's scope, since
         * nothing else reads it.
         */
        val inheritedLayer: DefaultsEnvironment? = null,
    )

    private fun resolveHead(doc: String, head: List<ConfigQualifiedName>, errors: MutableList<EvalError>): HeadResolution? =
        if (head.size == 1) resolveSimpleHead(doc, head[0], errors) else resolveCompoundHead(doc, head, errors)

    /**
     * Every declaration that the bare head [name] matches in the widened namespace
     * (`docs/specs/defaults-as-typed-data.md` §3.1). A block name that several roots share matches each of them, and
     * the head is then ambiguous (`docs/specs/root-block-names.md` §6.1). The preset table never takes it, since it is
     * still a schema name.
     *
     * The traits come from [SchemaRegistry.ruleHeadTraitsWithSimpleName], which leaves out the quotation-only traits.
     * A head that names only such a trait matches nothing here, and [resolveSimpleHead] reports the reason.
     * [resolvePresetHead] reads the same matches.
     */
    private fun matchesFor(name: String): Set<Match> {
        val out = LinkedHashSet<Match>()
        registry.rootsWithBlockName(name).forEach { out += Match.Root(it) }
        registry.rootsWithSimpleName(name).forEach { out += Match.Root(it) }
        registry.findExtensionsByBlockName(name).forEach { out += Match.Ext(it) }
        registry.extensionsWithSimpleName(name).forEach { out += Match.Ext(it) }
        registry.ruleHeadTraitsWithSimpleName(name).forEach { out += Match.Trt(it) }
        registry.recordsWithSimpleName(name).forEach { out += Match.Rec(it) }
        return out
    }

    /**
     * Whether [name] is the declared name of a quotation-only trait ([isQuotationOnly]), which [matchesFor] leaves out.
     * A head that matches nothing may name one.
     */
    private fun namesQuotationOnlyTrait(name: String): Boolean =
        registry.traitsWithSimpleName(name).any { it.isQuotationOnly() }

    private fun resolveSimpleHead(doc: String, head: ConfigQualifiedName, errors: MutableList<EvalError>): HeadResolution? {
        if (head.isQualified) return resolveAbsoluteHead(doc, head, errors)
        val matches = matchesFor(head.text)
        return when (matches.size) {
            0 -> if (namesQuotationOnlyTrait(head.text)) {
                errors += quotationOnlyHead(doc, head)
                null
            } else {
                headFromTable(doc, head, registry.knownRuleHeadNames(), errors)
            }
            1 -> headResolutionFor(matches.first())
            else -> {
                errors += ambiguous(doc, head, matches.map { matchQName(it) })
                null
            }
        }
    }

    /**
     * The error of a solo head that names a quotation-only trait ([isQuotationOnly]), a bare head with no other match
     * or a qualified head (`docs/specs/defaults-as-typed-data.md` §4.4). [resolveSimpleHead] reports it before it reads
     * the preset table, so that the table never takes a schema name (`docs/specs/presets-spec.md` §6.1).
     *
     * Deliberate: it gives the reason, and not the unknown-target error, which would call the name unknown though the
     * trait exists.
     */
    private fun quotationOnlyHead(doc: String, head: ConfigQualifiedName): EvalError = EvalError(
        loc = head.loc, endLoc = head.endLoc, documentName = doc,
        message = "trait '${head.text}' cannot head a defaults rule on its own: every property " +
            "it declares is '[default]'- or '[String: default]'-typed, which a rule body may not " +
            "assign (no defaults-about-defaults); use a compound head ('${head.text} & <trait>') " +
            "to target the scopes carrying it",
    )

    /**
     * The resolution of a bare head that matches no schema name, by the preset table (`docs/specs/presets-spec.md`
     * §17.3). The schema names come first and the table second, as at every head position (§6.1). The table never takes
     * a schema name, since an ambiguity of [resolveSimpleHead] or [resolvePresetHead] never reaches here.
     *
     * A preset gives the [HeadResolution] of its scope, as a head that names the scope would, and its layer as
     * [HeadResolution.inheritedLayer]. Agreement on the resolved scope (§17.3), and the validation of the refining
     * body, then follow with no rule of their own. A poisoned base preset is an error at the head, which names its
     * chain (§14). With no preset, the head is an unknown target, and the did-you-mean adds the presets of the resolver
     * ([widenWithTableNames]).
     */
    private fun headFromTable(
        doc: String,
        head: ConfigQualifiedName,
        known: List<String>,
        errors: MutableList<EvalError>,
    ): HeadResolution? {
        when (val resolution = presetResolver.resolveRuleHead(head.text)) {
            is PresetResolution.Found -> return scopeHeadResolution(resolution.target, resolution.environment)
            is PresetResolution.Poisoned -> {
                errors += EvalError(
                    loc = head.loc, endLoc = head.endLoc, documentName = doc,
                    message = "references poisoned preset '${head.text}' (via ${resolution.detail})",
                )
                return null
            }
            // `resolveRuleHead` gives no `WrongKind`, since it takes a preset of any kind.
            is PresetResolution.WrongKind, null -> Unit
        }
        // The head of an ambient rule names a preset, which only a preset can refine (`docs/specs/presets-spec.md`
        // §17.3). The error says so, in place of a suggestion of a close name.
        if (!head.isQualified && presetResolver.unavailableReason(head.text) != null) {
            errors += EvalError(
                loc = head.loc, endLoc = head.endLoc, documentName = doc,
                message = "preset '${head.text}' cannot head a defaults rule; a defaults rule names a root, " +
                    "extension, record or trait, and only another preset can refine a preset",
            )
            return null
        }
        errors += unknown(doc, head, widenWithTableNames(known))
        return null
    }

    /**
     * [known] and the names of every preset of the resolver, the candidates of the did-you-mean of an unknown head
     * (`docs/specs/presets-spec.md` §6.1). It is [known] under [NoPresets].
     *
     * TODO: Leave out a preset that a shared block name shadows (`docs/specs/root-block-names.md` §6.1). Today such a
     * preset is a candidate, so the message can suggest the shared block name, which gives the error of an ambiguous
     * head.
     */
    private fun widenWithTableNames(known: List<String>): List<String> {
        val top = presetResolver.topLevelNames()
        val value = presetResolver.valueNames()
        val activation = presetResolver.activationNames()
        if (top.isEmpty() && value.isEmpty() && activation.isEmpty()) return known
        return (known + top + value + activation).distinct()
    }

    /**
     * The resolution of a qualified head by its qname ([absoluteMatch]), as the schema language resolves a qualified
     * name (`README.md`, "Packages"; `docs/specs/defaults-as-typed-data.md` §3.1).
     *
     * Deliberate: it does not fall through to the preset table ([headFromTable]), since a preset name is a map key and
     * never qualified (`docs/specs/presets-spec.md` §6.1).
     */
    private fun resolveAbsoluteHead(
        doc: String,
        head: ConfigQualifiedName,
        errors: MutableList<EvalError>,
    ): HeadResolution? {
        val qname = qnameOf(head)
        val match = absoluteMatch(qname)
        errors += when {
            match == null -> unknownAbsolute(
                doc, head, qname,
                concreteQNames() + registry.allTraits().filterNot { it.isQuotationOnly() }.map { it.qname },
            )
            match is Match.Trt && match.t.isQuotationOnly() -> quotationOnlyHead(doc, head)
            else -> return headResolutionFor(match)
        }
        return null
    }

    /**
     * The declaration that [qname] names, or null; [matchesFor] is the same for a bare head. At most one of the four
     * lookups finds one, since the declared names of a package share one namespace across every kind
     * (`docs/specs/defaults-as-typed-data.md` §3.1).
     */
    private fun absoluteMatch(qname: QName): Match? =
        registry.resolveRootByQName(qname)?.let(Match::Root)
            ?: registry.resolveExtensionByQName(qname)?.let(Match::Ext)
            ?: registry.resolveRecord(qname)?.let(Match::Rec)
            ?: registry.resolveTrait(qname)?.let(Match::Trt)

    private fun qnameOf(name: ConfigQualifiedName): QName = QName(name.parts.map { it.name })

    private val QName.packageParts: List<String> get() = parts.dropLast(1)

    /**
     * The declared names of the [candidates] that the package of [written] declares. They are the candidates of the
     * did-you-mean of a qualified head or component that names nothing. [unknown] scores the last segment of [written]
     * against them and qualifies each suggestion with the package, so that an author can paste it. It is the rule of a
     * qualified schema reference (`docs/specs/schema-registry.md` §5.2), which gives the reason.
     *
     * Each caller passes the declarations of its position, those of its pool for a bare head. At a solo head, these are
     * the concrete scopes and the traits that are not quotation-only ([SchemaRegistry.knownRuleHeadNames]). At a preset
     * head, they are the concrete scopes ([SchemaRegistry.knownConcreteRuleHeadNames]), and at a component of a
     * compound head, the traits ([SchemaRegistry.knownTraitNames]). They hold no block name, since a qualified rule
     * head names a declared qname (`docs/specs/defaults-as-typed-data.md` §3.1). [unknownAbsolute] gives the hint of a
     * head written as a block name.
     *
     * Deliberate: it computes the candidates at each call, and not from an index by package in the registry, since it
     * runs only on the error path.
     */
    private fun namesInPackageOf(written: QName, candidates: List<QName>): List<String> {
        val pkg = written.packageParts
        return candidates.mapNotNull { q -> q.last.takeIf { q.packageParts == pkg } }
    }

    /**
     * The unknown-target error of the qualified solo or preset head [head], which names nothing. Its did-you-mean is
     * the near misses of [pool] in the package of [qname] ([namesInPackageOf]). The last segment of [qname] may be the
     * block name of a root or an extension of that package, such as `a.javaLib` for
     * `root JavaLibrary { javaLib { … } }`. The did-you-mean is then the declared qname of each such declaration,
     * sorted, in place of the near misses (`docs/specs/defaults-as-typed-data.md` §3.1).
     *
     * The message gives the reason before that suggestion, as the top level does for its hint from `a.JavaLibrary` to
     * `a.javaLib` (`qualifiedTopLevelRoot` in `EvaluatorImpl`). An author who copies a top-level `a.javaLib` would
     * otherwise get the suggestion with no reason, since the bare block name resolves at a rule head.
     *
     * Every suggestion resolves, since a root and an extension are the only declarations with a block name, and both
     * positions take either. A component of a compound head names a trait, which has no block name, and gets no hint.
     */
    private fun unknownAbsolute(doc: String, head: ConfigQualifiedName, qname: QName, pool: List<QName>): EvalError {
        val pkg = qname.packageParts
        val declared = (registry.rootsWithBlockName(qname.last) + registry.findExtensionsByBlockName(qname.last))
            .map { it.qname }
            .filter { it.packageParts == pkg }
        return if (declared.isEmpty()) unknown(doc, head, namesInPackageOf(qname, pool))
        else unknownTarget(
            doc, head, declared.map { it.toString() }.sorted(),
            reason = "; a qualified rule head names a declaration by its declared name",
        )
    }

    /**
     * The qnames of the roots, the extensions and the records, the concrete part of the candidates of a qualified head.
     */
    private fun concreteQNames(): List<QName> =
        registry.allRoots().map { it.qname } + registry.allExtensions().map { it.qname } +
            registry.allRecords().map { it.qname }

    private fun matchQName(m: Match): String = when (m) {
        is Match.Root -> m.t.qname.toString()
        is Match.Ext -> m.e.qname.toString()
        is Match.Trt -> m.t.qname.toString()
        is Match.Rec -> m.r.qname.toString()
    }

    private fun headResolutionFor(match: Match): HeadResolution = when (match) {
        is Match.Root -> scopeHeadResolution(match.t)
        is Match.Ext -> scopeHeadResolution(match.e)
        is Match.Rec -> scopeHeadResolution(match.r)
        is Match.Trt -> HeadResolution(
            fanOut = registry.scopesWithTrait(match.t), validProps = match.t.properties,
            key = ScopeKey.Trait(TraitMembers.of(match.t.qname)), rank = RANK_TRAIT,
            declaringLabel = "trait '${match.t.qname.last}'",
        )
    }

    /**
     * The [HeadResolution] of a root, an extension or a record, built only from the scope. A head that resolves by the
     * preset table (`docs/specs/presets-spec.md` §17.3) then gets what a head that names the scope gets, except
     * [HeadResolution.inheritedLayer]. A trait reaches several scopes, and [headResolutionFor] resolves it.
     */
    private fun scopeHeadResolution(
        scope: ExtensibleScope,
        inheritedLayer: DefaultsEnvironment? = null,
    ): HeadResolution = when (scope) {
        is ResolvedRoot -> HeadResolution(
            fanOut = listOf(scope), validProps = scope.rootProperties,
            key = ScopeKey.Root(scope.blockName), rank = RANK_ROOT,
            declaringLabel = "root '${scope.blockName}'",
            inheritedLayer = inheritedLayer,
        )
        is ResolvedExtension -> HeadResolution(
            fanOut = listOf(scope), validProps = scope.rootProperties,
            key = ScopeKey.Extension(scope.blockName), rank = RANK_EXTENSION,
            declaringLabel = "extension '${scope.blockName}'",
            inheritedLayer = inheritedLayer,
        )
        is ResolvedRecord -> HeadResolution(
            fanOut = listOf(scope), validProps = scope.declaredProperties,
            key = ScopeKey.Record(scope.qname), rank = RANK_RECORD,
            declaringLabel = "record '${scope.qname.last}'",
            inheritedLayer = inheritedLayer,
        )
    }

    /**
     * The resolution of a compound head, `A & B { … }`, a trait intersection. Each component resolves against the
     * traits and the records. A root or an extension is one scope, and not a set of scopes that an intersection selects
     * from. A record may be the only component of a head, and is an error in an intersection. A qualified component
     * resolves by its qname, which names at most one declaration ([absoluteMatch]). Both spellings read every trait,
     * the quotation-only ones included, which [matchesFor] leaves out.
     *
     * A component that repeats a trait of the intersection is an error at the repeat, and is not removed
     * (`docs/specs/defaults-as-typed-data.md` §3.1).
     *
     * The did-you-mean and the rewrites of a failing component ([ambiguous]) leave out every trait that another
     * component names ([namedBesides]). Writing that trait would give the repeat. The message lists every match.
     */
    private fun resolveCompoundHead(doc: String, head: List<ConfigQualifiedName>, errors: MutableList<EvalError>): HeadResolution? {
        val traits = ArrayList<ResolvedTrait>(head.size)
        for ((index, component) in head.withIndex()) {
            val qname = if (component.isQualified) qnameOf(component) else null
            val traitCands = qname?.let { listOfNotNull(registry.resolveTrait(it)) }
                ?: registry.traitsWithSimpleName(component.text)
            val recordCands = qname?.let { listOfNotNull(registry.resolveRecord(it)) }
                ?: registry.recordsWithSimpleName(component.text)
            val trait = when (traitCands.size + recordCands.size) {
                0 -> {
                    val named = namedBesides(head, index, traits)
                    val pool = qname?.let { q ->
                        namesInPackageOf(q, registry.allTraits().filter { t -> named.none { it === t } }.map { it.qname })
                    } ?: registry.knownTraitNames().filter { name -> named.none { it === soleTraitNamed(name) } }
                    errors += unknown(doc, component, pool)
                    return null
                }
                1 -> traitCands.singleOrNull() ?: run {
                    errors += EvalError(
                        loc = component.loc, endLoc = component.endLoc, documentName = doc,
                        message = "record '${component.text}' cannot be combined in a trait intersection",
                    )
                    return null
                }
                else -> {
                    val named = namedBesides(head, index, traits)
                    errors += ambiguous(
                        doc, component, traitCands.map { it.qname.toString() } + recordCands.map { it.qname.toString() },
                        qualifiable = traitCands.filter { t -> named.none { it === t } }.map { it.qname.toString() },
                    )
                    return null
                }
            }
            if (traits.any { it === trait }) {
                errors += EvalError(
                    loc = component.loc, endLoc = component.endLoc, documentName = doc,
                    message = "repeated component '${component.text}' in a trait intersection; " +
                        "'&' is idempotent, so each trait may appear once",
                )
                return null
            }
            traits += trait
        }
        val scopes = traits.map { registry.scopesWithTrait(it).toSet() }.reduce { a, b -> a intersect b }
        // In the order in which they are written in the head, which the label follows. `TraitMembers.of` refuses a
        // repeat, which the check above has reported.
        val key = ScopeKey.Trait(TraitMembers.of(traits.map { it.qname }))
        return HeadResolution(
            fanOut = scopes.toList(),
            validProps = traits.flatMap { it.properties },
            key = key,
            rank = RANK_TRAIT_INTERSECTION,
            declaringLabel = renderScopeLabel(key),
        )
    }

    /**
     * The traits that the components of [head] other than the component at [index] name. These are [resolved], the
     * traits of the earlier components, and the trait of each later component that names one ([soleTrait]). It runs
     * only for a component that fails.
     */
    private fun namedBesides(head: List<ConfigQualifiedName>, index: Int, resolved: List<ResolvedTrait>): List<ResolvedTrait> =
        resolved + head.subList(index + 1, head.size).mapNotNull(::soleTrait)

    /**
     * The only trait that [component] names, as [resolveCompoundHead] reads it, or null when it is unknown, ambiguous
     * or a record.
     */
    private fun soleTrait(component: ConfigQualifiedName): ResolvedTrait? =
        if (component.isQualified) registry.resolveTrait(qnameOf(component)) else soleTraitNamed(component.text)

    private fun soleTraitNamed(name: String): ResolvedTrait? =
        registry.traitsWithSimpleName(name).singleOrNull()?.takeIf { registry.recordsWithSimpleName(name).isEmpty() }

    /**
     * The resolution of the head of a named rule, which names a root, an extension or a record, and no trait
     * (`docs/specs/presets-spec.md` §4). A compound head is an error, and so is a bare head that matches only traits. A
     * trait still takes part in the matches of [matchesFor]. A head that matches a trait and a concrete declaration, or
     * two concrete declarations, is then the ambiguity of [resolveSimpleHead]. The did-you-mean of an unknown head
     * offers only concrete names ([SchemaRegistry.knownConcreteRuleHeadNames]).
     *
     * A quotation-only trait takes no part in the matches, as at the head of an ambient rule (§4). A head that names
     * only such a trait still gets the error of a trait head.
     *
     * A head that matches no schema name may name another preset, whose scope it then takes ([headFromTable], §17.3).
     * The table never takes a schema name, since every error above comes before it (§6.1).
     */
    fun resolvePresetHead(doc: String, head: List<ConfigQualifiedName>, errors: MutableList<EvalError>): HeadResolution? {
        if (head.size > 1) {
            errors += EvalError(
                loc = head.first().loc, endLoc = head.last().endLoc, documentName = doc,
                message = "a preset head must be a single root, extension, or record name; " +
                    "'${head.headText()}' is a trait intersection",
            )
            return null
        }
        val name = head[0]
        if (name.isQualified) return resolveAbsolutePresetHead(doc, name, errors)
        val matches = matchesFor(name.text)
        val concrete = matches.filterNot { it is Match.Trt }
        return when {
            // No trait is invocable (`docs/specs/presets-spec.md` §4). A quotation-only trait never makes a record of
            // the same name ambiguous, since this probe runs only when nothing matches.
            matches.isEmpty() && namesQuotationOnlyTrait(name.text) -> {
                errors += traitPresetHeadError(doc, name)
                null
            }
            matches.isEmpty() -> headFromTable(doc, name, registry.knownConcreteRuleHeadNames(), errors)
            concrete.isEmpty() -> {
                errors += traitPresetHeadError(doc, name)
                null
            }
            matches.size == 1 -> headResolutionFor(concrete.first())
            else -> {
                errors += ambiguous(doc, name, matches.map { matchQName(it) }, concrete.map { matchQName(it) })
                null
            }
        }
    }

    /**
     * The same as [resolveAbsoluteHead], for the head of a named rule (`docs/specs/presets-spec.md` §4). A trait gets
     * the error of a trait head. Like [resolveAbsoluteHead], it reads no preset table, and a qualified head never
     * refines a preset (§17.3).
     */
    private fun resolveAbsolutePresetHead(
        doc: String,
        head: ConfigQualifiedName,
        errors: MutableList<EvalError>,
    ): HeadResolution? {
        val qname = qnameOf(head)
        errors += when (val match = absoluteMatch(qname)) {
            null -> unknownAbsolute(doc, head, qname, concreteQNames())
            is Match.Trt -> traitPresetHeadError(doc, head)
            else -> return headResolutionFor(match)
        }
        return null
    }

    private fun traitPresetHeadError(doc: String, head: ConfigQualifiedName): EvalError = EvalError(
        loc = head.loc, endLoc = head.endLoc, documentName = doc,
        message = "a preset head must name a root, extension, or record; '${head.text}' is a trait",
    )

    /**
     * The label of the first root, extension or record that [name] matches, in the order of [matchesFor], or null when
     * it matches none. The warning of a shadowed preset writes it (`docs/specs/presets-spec.md` §5.1 and §17.4). A
     * trait is left out, since the positions that invoke a preset read no trait name (§6.2).
     *
     * A record's name, and the declared name of a root or an extension, get a label too. Yet a configuration still
     * invokes a preset of such a name at some positions (§5.1).
     *
     * TODO: Name [name] in the label, as `docs/specs/presets-spec.md` §17.4 writes it. Today the label names the block
     * name of a root or an extension that [name] matches by its declared name, such as `javaLib` for the preset
     * `JavaLibrary`.
     */
    fun firstConcreteMatchLabel(name: String): String? =
        when (val m = matchesFor(name).firstOrNull { it !is Match.Trt } ?: return null) {
            is Match.Root -> "root block name '${m.t.blockName}'"
            is Match.Ext -> "extension block name '${m.e.blockName}'"
            is Match.Rec -> "record '${m.r.qname.last}'"
            is Match.Trt -> error("unreachable: filtered above")
        }
    // endregion

    // region Body resolution
    /** The state of the walk of one rule's body, which every level of nesting shares. */
    private class WalkContext(
        val doc: String,
        val ruleKey: ScopeKey,
        val bodyEval: BodyEvaluator,
        val errors: MutableList<EvalError>,
        val contributions: MutableList<LeafContribution>,
        val activations: MutableList<ExtActivation>,
        val inheritedPoisons: MutableList<InheritedPoison>,
        val appliedMarks: MutableList<AppliedMark> = ArrayList(),
    ) {
        /** The walk whose errors are dropped, after [silentTwin] builds it. */
        var silent: WalkContext? = null
    }

    /**
     * [ctx] with an error list and a [BodyEvaluator] of its own, whose errors nothing drains. It walks the body of a
     * value-position reference a second time, for the contributions (`docs/specs/presets-spec.md` §17.5). The first
     * evaluation of the body, by the handle of [ctx], builds the record that the rule shows and reports every error of
     * the body. The values of this walk are those of the first evaluation, since only the error lists differ. It fills
     * the lists of contributions, activations and inherited poisons of [ctx].
     *
     * Deliberate: it does not share the error list of [ctx], with which this walk would report each error again.
     *
     * The walk of a rule builds it at most once. Its [WalkContext.silent] is itself, so that a reference nested in a
     * reference reports no error either.
     */
    private fun silentTwin(ctx: WalkContext): WalkContext =
        ctx.silent ?: WalkContext(
            ctx.doc, ctx.ruleKey, Evaluator.bodyEvaluator(registry, presetResolver),
            errors = ArrayList(), contributions = ctx.contributions,
            activations = ctx.activations, inheritedPoisons = ctx.inheritedPoisons,
            appliedMarks = ctx.appliedMarks,
        ).also {
            it.silent = it
            ctx.silent = it
        }

    private fun buildEntry(
        doc: String,
        rule: NamedBlock,
        resolved: HeadResolution,
        bodyEval: BodyEvaluator,
        errors: MutableList<EvalError>,
    ): ResolvedRule {
        val contributions = ArrayList<LeafContribution>()
        val activations = ArrayList<ExtActivation>()
        val inheritedPoisons = ArrayList<InheritedPoison>()
        val appliedMarks = ArrayList<AppliedMark>()
        val ctx = WalkContext(doc, resolved.key, bodyEval, errors, contributions, activations, inheritedPoisons, appliedMarks)
        // One path for each scope of the fan-out, with no step, which keys the cells of the top-level assignments
        // (`docs/specs/composable-defaults-spec.md` §7.2). For an extension head, it is the extension's type scope,
        // where the rule supplies defaults and activates nothing (§7).
        val topTargets = resolved.fanOut.map { CellTarget(ActivationPath.of(it)) }
        val effProps = walkBody(ctx, rule.properties, resolved.validProps, topTargets, topLevelLabel = resolved.declaringLabel)
        // A head that names another preset adds the base's layer, as inherited points
        // (`docs/specs/presets-spec.md` §17.3). It comes after the written walk, so that the written contributions come
        // first in their cells, as at a reference in the body. Each path stays as it is, since the rule's fan-out is
        // the base's scope.
        resolved.inheritedLayer?.let { layer ->
            inheritLayer(ctx, layer, Plane.Refined, reroot = { listOf(it) })
        }
        return ResolvedRule(
            rule,
            EffectiveDefaultsEntry(
                scope = resolved.key,
                ownerScope = resolved.fanOut.firstOrNull(),
                head = rule.head,
                properties = effProps,
                loc = rule.loc,
                endLoc = rule.endLoc,
                // Null for a preset, whose doc is on its map entry; see `EffectiveDefaultsEntry.doc`.
                doc = rule.docComment?.text,
            ),
            resolved.fanOut, resolved.rank, renderScopeLabel(resolved.key), contributions, activations, inheritedPoisons,
            appliedMarks,
        )
    }

    /**
     * The properties that the rule shows for [assignments], one body of the rule: its top level, a nested record, an
     * activation or a union branch. Appends the contributions of the body to [ctx], in the same walk. [targets] are the
     * paths of their cells, and [validProps] the properties that the body may assign. The shown properties have
     * configuration provenance. The evaluation reports a missing required property on the instance that it builds, and
     * this walk does not (`docs/specs/composable-defaults-spec.md` §7). [topLevelLabel], the label of the head at the
     * top level and null below, chooses the message of an unknown property ([handleUnknown]).
     */
    private fun walkBody(
        ctx: WalkContext,
        assignments: List<xdl.data.ast.PropertyAssignment>,
        validProps: List<ResolvedProperty>,
        targets: List<CellTarget>,
        topLevelLabel: String?,
    ): List<EffectiveProperty> {
        val byName = validProps.associateBy { it.name }
        val effProps = ArrayList<EffectiveProperty>()
        for (assignment in assignments) {
            val rp = byName[assignment.name.name]
            if (rp == null) {
                handleUnknown(ctx, assignment, targets, validProps, topLevelLabel)
                continue
            }
            // A rule body assigns no quotation slot, at any depth (`docs/specs/defaults-as-typed-data.md` §3.3,
            // `docs/specs/presets-spec.md` §4).
            if (rp.type.containsDefaultRule()) {
                ctx.errors += EvalError(
                    loc = assignment.name.loc, endLoc = assignment.name.endLoc, documentName = ctx.doc,
                    message = "a defaults rule may not assign '${renderTypeName(rp.type)}'-typed property '${rp.name}' " +
                        "(no defaults-about-defaults)",
                )
                continue
            }
            dispatchKnownProperty(ctx, assignment, rp, targets, effProps)
        }
        return effProps
    }

    private fun dispatchKnownProperty(
        ctx: WalkContext,
        assignment: xdl.data.ast.PropertyAssignment,
        rp: ResolvedProperty,
        targets: List<CellTarget>,
        effProps: MutableList<EffectiveProperty>,
    ) {
        when (val type = rp.type) {
            is ResolvedList -> {
                val descriptor = ctx.bodyEval.extractListDescriptor(assignment.value, type) ?: return
                val display = EffectiveContainerContribution(
                    ContainerContribution.OfList(descriptor, type), assignment.value.loc, assignment.value.endLoc,
                )
                effProps += displayProperty(rp, display, assignment)
                ctx.contributions += LeafContribution(targets, rp.name, EntryValue.ListContribution(descriptor, ctx.doc, assignment.loc, assignment.endLoc, ctx.ruleKey))
            }
            is ResolvedMap -> {
                val descriptor = ctx.bodyEval.extractMapDescriptor(assignment.value, type) ?: return
                val display = EffectiveContainerContribution(
                    ContainerContribution.OfMap(descriptor, type), assignment.value.loc, assignment.value.endLoc,
                )
                effProps += displayProperty(rp, display, assignment)
                ctx.contributions += LeafContribution(targets, rp.name, EntryValue.MapContribution(descriptor, ctx.doc, assignment.loc, assignment.endLoc, ctx.ruleKey))
            }
            is ResolvedRecord -> handleRecordProperty(ctx, assignment, rp, type, targets, effProps)
            is ResolvedUnion -> handleUnionProperty(ctx, assignment, rp, type, targets, effProps)
            else -> {
                // A scalar or a refinement. The handle collects its errors, which `resolveRuleList` drains.
                val value = ctx.bodyEval.evaluateStandalone(assignment.value, type) ?: return
                effProps += displayProperty(rp, value, assignment)
                ctx.contributions += LeafContribution(targets, rp.name, EntryValue.Whole(ResolvedDefault(value, ctx.ruleKey, ctx.doc, assignment.loc, assignment.endLoc, layer)))
            }
        }
    }

    /**
     * Walks the value of a record-typed property. A body `{ … }` contributes the presence of the record at [targets],
     * and its leaves a step deeper (`docs/specs/composable-defaults-spec.md` §7.2). A typed head that names a preset of
     * [type] is a reference, which contributes as the body would ([contributeReference], `docs/specs/presets-spec.md`
     * §17.5). Any other value contributes nothing, and the evaluation reports its error.
     */
    private fun handleRecordProperty(
        ctx: WalkContext,
        assignment: xdl.data.ast.PropertyAssignment,
        rp: ResolvedProperty,
        type: ResolvedRecord,
        targets: List<CellTarget>,
        effProps: MutableList<EffectiveProperty>,
    ) {
        when (val value = assignment.value) {
            is xdl.data.ast.AnonymousBlock -> {
                ctx.contributions += LeafContribution(targets, rp.name, EntryValue.RecordPresence(ctx.doc, assignment.loc, assignment.endLoc, ctx.ruleKey))
                // For example, `svcA { dep { … } }` reaches the `dep` of `svcA` and no other `Dep`.
                val childProps = walkBody(ctx, value.properties, type.declaredProperties, stepTargets(targets, rp.name, type), topLevelLabel = null)
                val record = EffectiveRecord(childProps, emptyList(), type, nameLoc = -1, nameEndLoc = -1, loc = value.loc, endLoc = value.endLoc)
                effProps += displayProperty(rp, record, assignment)
            }
            is NamedBlock -> {
                val reference = valueReference(value) { it === type }
                if (reference == null) {
                    // The evaluation reports the error, and gives no value. The error is that of a poisoned name, of a
                    // preset of another kind or of another record, or of a typed head that names no preset.
                    ctx.bodyEval.evaluateStandalone(value, type)
                    return
                }
                // The evaluation builds the merged record that the rule shows (`docs/specs/presets-spec.md` §17.5), and
                // reports every error of the reference, its body included.
                val evaluated = ctx.bodyEval.evaluateStandalone(value, type) ?: return
                effProps += displayProperty(rp, evaluated, assignment)
                // The presence is a written point, since it is written in the referencing rule.
                ctx.contributions += LeafContribution(targets, rp.name, EntryValue.RecordPresence(ctx.doc, assignment.loc, assignment.endLoc, ctx.ruleKey))
                contributeReference(ctx, reference, value, rp.name, targets)
            }
            else -> ctx.bodyEval.evaluateStandalone(value, type)
        }
    }

    /** A value-position reference: the record that its preset targets, a branch for a union, and the preset's layer. */
    private class ValueReference(val scope: ResolvedRecord, val layer: DefaultsEnvironment)

    /**
     * The reference that the head of [value] makes to a preset of a record that [accepts] takes, or null. [accepts] is
     * the test of the position, as in the evaluation: the record itself at a record-typed property, and a branch at a
     * union-typed one. It resolves against the empty environment, since a rule body has no ambient one. The layer of
     * the result is then the preset's, each cell with its definition site and the name of its innermost preset.
     *
     * It is null for every other head, a poisoned name and a preset of another kind included. The caller then leaves
     * the error to the evaluation.
     *
     * The schema names come first (`docs/specs/presets-spec.md` §6.1). At a union-typed property, the caller has tried
     * the branches before. At a record-typed property, a preset that a record's name shadows
     * ([firstConcreteMatchLabel]) is referenced here when [presetResolver] holds it (§5.1).
     */
    private inline fun valueReference(value: NamedBlock, accepts: (ResolvedRecord) -> Boolean): ValueReference? {
        val name = value.simpleName?.name ?: return null
        val found = presetResolver.resolveValue(name, DefaultsEnvironment.EMPTY) as? PresetResolution.Found ?: return null
        val scope = found.target as? ResolvedRecord ?: return null
        return if (accepts(scope)) ValueReference(scope, found.environment) else null
    }

    /**
     * Appends the contributions of the value-position reference [value] at the property [propName], which are those of
     * a body `{ … }` there (`docs/specs/presets-spec.md` §17.5). The walk of the reference's body against the
     * referenced record, a step deeper, gives the written ones. The preset's cells follow as inherited points,
     * rooted at the same step (`docs/specs/composable-defaults-spec.md` §7.2). A cell `(R, P)` becomes
     * `(carrier, [propName:R] + P)`, the cell of a leaf of the body, so that `prop ref { }` reaches the positions that
     * `prop { … }` reaches.
     *
     * The written contributions come first, as at a head that names a preset ([buildEntry]).
     */
    private fun contributeReference(ctx: WalkContext, reference: ValueReference, value: NamedBlock, propName: String, targets: List<CellTarget>) {
        val scope = reference.scope
        val childTargets = stepTargets(targets, propName, scope)
        walkBody(silentTwin(ctx), value.properties, scope.declaredProperties, childTargets, topLevelLabel = null)
        inheritLayer(ctx, reference.layer, Plane.Referenced, reroot = { path -> rerootUnder(path, scope, childTargets) })
    }

    /** [targets], each with the step `name:scope` after its path (`docs/specs/composable-defaults-spec.md` §7.2). */
    private fun stepTargets(targets: List<CellTarget>, name: String, scope: ExtensibleScope): List<CellTarget> {
        val step = Step(name, scope)
        return targets.map { CellTarget(it.path + step) }
    }

    /**
     * The paths of [path], a path of a referenced layer, at the referencing position. A path headed by [head], the head
     * of the preset, becomes the path of each of [childTargets] followed by its steps. A path with another head stays.
     */
    private fun rerootUnder(path: ActivationPath, head: ExtensibleScope, childTargets: List<CellTarget>): List<ActivationPath> =
        if (path.head != head) listOf(path) else childTargets.map { it.path + path.steps }

    /**
     * Walks the value of a union-typed property (`docs/specs/composable-defaults-spec.md` §7). A typed head names a
     * record branch, `u Branch { … }`, and [SchemaRegistry.selectUniqueBestRecordBranch] infers the branch of an
     * anonymous body from its keys. An anonymous body that several branches accept, or that no branch accepts, is an
     * error. Any other value, such as `u 5` or `u ["a"]`, contributes its value on the branch it matches.
     *
     * The inference tests the keys of the body also when the union has one record branch. The evaluation of a
     * configuration takes a lone record branch with no such test. A rule and a configuration can then report different
     * errors there.
     */
    private fun handleUnionProperty(
        ctx: WalkContext,
        assignment: xdl.data.ast.PropertyAssignment,
        rp: ResolvedProperty,
        type: ResolvedUnion,
        targets: List<CellTarget>,
        effProps: MutableList<EffectiveProperty>,
    ) {
        when (val value = assignment.value) {
            is NamedBlock -> {
                val head = value.soleName
                val branch = head?.let(type::recordBranchNamed)
                if (branch != null) {
                    contributeUnionBranch(
                        ctx, assignment, rp, targets, effProps, branch, value.properties,
                        nameLoc = head.last.loc, nameEndLoc = head.last.endLoc, valueLoc = value.loc, valueEndLoc = value.endLoc,
                    )
                    return
                }
                // A reference to a preset of a branch contributes as at a record-typed property
                // (`docs/specs/presets-spec.md` §17.5). The branch is an inherited point, since the preset selects
                // it, and not the referencing text.
                val reference = valueReference(value) { s -> type.branches.any { it === s } }
                if (reference == null) {
                    // The evaluation reports the error, such as a preset of a record outside the union, a poisoned
                    // name, or a head that names no branch.
                    ctx.bodyEval.evaluateStandalone(value, type)
                    return
                }
                // As at a record-typed property, the evaluation builds the record that the rule shows, and reports the
                // errors of the body.
                val evaluated = ctx.bodyEval.evaluateStandalone(value, type) ?: return
                effProps += displayProperty(rp, evaluated, assignment)
                ctx.contributions += LeafContribution(
                    targets, rp.name,
                    EntryValue.UnionBranch(reference.scope, null, ctx.doc, assignment.loc, assignment.endLoc, ctx.ruleKey),
                    Plane.Referenced,
                )
                contributeReference(ctx, reference, value, rp.name, targets)
            }
            is xdl.data.ast.AnonymousBlock -> {
                val keys = value.properties.map { it.name.name }.toSet()
                val branch = registry.selectUniqueBestRecordBranch(type, keys)
                if (branch != null) {
                    contributeUnionBranch(
                        ctx, assignment, rp, targets, effProps, branch, value.properties,
                        nameLoc = -1, nameEndLoc = -1, valueLoc = value.loc, valueEndLoc = value.endLoc,
                    )
                    return
                }
                val accepting = type.branches.filterIsInstance<ResolvedRecord>().filter { registry.recordBranchAcceptsKeys(keys, it) }
                ctx.errors += if (accepting.size >= 2) {
                    EvalError(
                        loc = value.loc, endLoc = value.endLoc, documentName = ctx.doc,
                        message = "ambiguous union record-branch default; properties {${keys.sorted().joinToString(", ")}} match branches " +
                            "[${accepting.joinToString(", ") { it.qname.last }}] — name the branch: '${rp.name} <Branch> { … }'",
                    )
                } else {
                    EvalError(
                        loc = value.loc, endLoc = value.endLoc, documentName = ctx.doc,
                        message = "no record branch of union [${type.branches.joinToString(", ") { renderTypeName(it) }}] " +
                            "structurally matches {${keys.sorted().joinToString(", ")}}",
                    )
                }
            }
            else -> {
                val evaluated = ctx.bodyEval.evaluateStandalone(value, type) ?: return
                effProps += displayProperty(rp, evaluated, assignment)
                ctx.contributions += LeafContribution(targets, rp.name, EntryValue.UnionBranch(evaluated.type, evaluated, ctx.doc, assignment.loc, assignment.endLoc, ctx.ruleKey))
            }
        }
    }

    /**
     * Appends the contribution of the record branch [branch] at the property of [rp], and walks the branch's body a
     * step deeper. A named branch and an inferred one share it.
     */
    private fun contributeUnionBranch(
        ctx: WalkContext,
        assignment: xdl.data.ast.PropertyAssignment,
        rp: ResolvedProperty,
        targets: List<CellTarget>,
        effProps: MutableList<EffectiveProperty>,
        branch: ResolvedRecord,
        bodyProps: List<xdl.data.ast.PropertyAssignment>,
        nameLoc: Int,
        nameEndLoc: Int,
        valueLoc: Int,
        valueEndLoc: Int,
    ) {
        ctx.contributions += LeafContribution(targets, rp.name, EntryValue.UnionBranch(branch, null, ctx.doc, assignment.loc, assignment.endLoc, ctx.ruleKey))
        // The step names the selected branch, so that the leaves of two branches never share a cell
        // (`docs/specs/composable-defaults-spec.md` §7.2).
        val childProps = walkBody(ctx, bodyProps, branch.declaredProperties, stepTargets(targets, rp.name, branch), topLevelLabel = null)
        effProps += displayProperty(rp, EffectiveRecord(childProps, emptyList(), branch, nameLoc, nameEndLoc, valueLoc, valueEndLoc), assignment)
    }

    /**
     * Walks an assignment whose name the scope does not declare. It is an extension activation
     * (`docs/specs/composable-defaults-spec.md` §7), an activation-position reference to a preset
     * (`docs/specs/presets-spec.md` §14), or an error. At the top level, the error of an unknown property says that the
     * head does not declare it. In a nested body, it is the message of the evaluation.
     */
    private fun handleUnknown(
        ctx: WalkContext,
        assignment: xdl.data.ast.PropertyAssignment,
        targets: List<CellTarget>,
        validProps: List<ResolvedProperty>,
        topLevelLabel: String?,
    ) {
        val name = assignment.name.name
        val exts = registry.findExtensionsByBlockName(name)
        if (exts.isNotEmpty()) {
            activateExtensionInRule(ctx, assignment, exts, targets)
            return
        }
        // An activation-position reference, `ref { … }`, comes after the schema names (`docs/specs/presets-spec.md`
        // §6.1 and §14). The walk reads the resolver itself, since this class walks the names of a body, and not the
        // evaluation.
        when (val resolution = presetResolver.resolveActivation(name, DefaultsEnvironment.EMPTY)) {
            null -> {
                // The name is a preset that an ambient rule cannot invoke (`docs/specs/presets-spec.md` §14). The error
                // gives the reason, in place of the error of an undeclared property.
                val reason = presetResolver.unavailableReason(name)
                if (reason != null) {
                    ctx.errors += EvalError(loc = assignment.name.loc, endLoc = assignment.name.endLoc, documentName = ctx.doc, message = reason)
                    return
                }
            }
            is PresetResolution.Found -> {
                val ext = resolution.target as ResolvedExtension
                // The reference activates the extension (`docs/specs/presets-spec.md` §6.2), and its body gives written
                // contributions of this rule.
                activateExtensionInRule(ctx, assignment, listOf(ext), targets)
                // The preset's layer joins the fold as inherited points, below the body
                // (`docs/specs/presets-spec.md` §17.2).
                inheritReferencedLayer(ctx, resolution.environment, ext, targets)
                return
            }
            is PresetResolution.Poisoned -> {
                ctx.errors += EvalError(
                    loc = assignment.name.loc, endLoc = assignment.name.endLoc, documentName = ctx.doc,
                    message = "preset '$name' is poisoned: ${resolution.detail}",
                )
                return
            }
            is PresetResolution.WrongKind -> {
                ctx.errors += EvalError(
                    loc = assignment.name.loc, endLoc = assignment.name.endLoc, documentName = ctx.doc,
                    message = "preset '$name' targets ${resolution.kindLabel} '${resolution.scopeName}' — " +
                        "not usable as an extension activation",
                )
                return
            }
        }
        ctx.errors += if (topLevelLabel != null) {
            val suggestions = DidYouMean.suggestNames(name, validProps.map { it.name }.sorted())
            EvalError(
                loc = assignment.name.loc, endLoc = assignment.name.endLoc, documentName = ctx.doc,
                message = "property '$name' is not declared on $topLevelLabel" +
                    (DidYouMean.formatSuffix(suggestions) ?: ""),
                code = if (suggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
                data = if (suggestions.isNotEmpty()) DiagnosticData.Suggestions(suggestions) else null,
            )
        } else {
            // TODO: Report an unknown property in a nested body of a rule whose head reaches no scope, such as a trait
            // that no scope carries. Today `targets` is then empty, and `first` throws `NoSuchElementException` out of
            // the resolution of the rule.
            val scope = targets.first().scope as ResolvedType
            val suggestions = registry.unknownPropertySuggestions(name, scope)
            EvalError(
                loc = assignment.name.loc, endLoc = assignment.name.endLoc, documentName = ctx.doc,
                message = registry.unknownPropertyMessage(name, scope),
                code = if (suggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
                data = if (suggestions.isNotEmpty()) DiagnosticData.Suggestions(suggestions) else null,
            )
        }
    }

    /**
     * Walks an extension activation in a rule body. An extension that applies at no scope of [targets] is an error at
     * its name ([SchemaRegistry.extensionApplicabilityError]). At each path of [targets] where an extension applies, it
     * appends an [ExtActivation] at the path of the activation's body, and walks the body there. The rule then
     * activates the extension only at the scopes that its head reaches (`docs/specs/composable-defaults-spec.md` §7).
     * The rule shows no activation, since an [EffectiveDefaultsEntry] holds no extension.
     *
     * Deliberate: it walks each path of [targets], and not each distinct scope. A trait head reaches two carriers by
     * two paths that can end at one scope. Keyed by that scope, the activation would reach every instance of it (§7.2).
     */
    private fun activateExtensionInRule(
        ctx: WalkContext,
        assignment: xdl.data.ast.PropertyAssignment,
        exts: List<ResolvedExtension>,
        targets: List<CellTarget>,
    ) {
        val carriers = targets.map { it.scope }.distinct()
        val applicable = exts.filter { ext -> carriers.any { registry.extensionApplicabilityError(ext, it) == null } }
        if (applicable.isEmpty()) {
            val ext = exts.first()
            val reason = carriers.firstNotNullOfOrNull { registry.extensionApplicabilityError(ext, it) }
                ?: "extension '${assignment.name.name}' is not applicable here"
            ctx.errors += EvalError(loc = assignment.name.loc, endLoc = assignment.name.endLoc, documentName = ctx.doc, message = reason)
            return
        }
        val value = assignment.value
        if (value !is xdl.data.ast.AnonymousBlock) {
            ctx.errors += EvalError(
                loc = value.loc, endLoc = value.endLoc, documentName = ctx.doc,
                message = "extension '${assignment.name.name}' must be activated with a '{ ... }' block",
            )
            return
        }
        for (ext in applicable) {
            val extTargets = stepTargets(applicableTargets(targets, ext), ext.blockName, ext)
            for (target in extTargets) {
                ctx.activations += ExtActivation(target.path, ctx.doc, assignment.name.loc, assignment.name.endLoc, layer)
            }
            walkBody(ctx, value.properties, ext.rootProperties, extTargets, topLevelLabel = null)
        }
    }

    /**
     * The paths of [targets] at which [ext] applies, each once. A trait head can reach a carrier at which the extension
     * does not apply, and the walk skips that carrier, as the evaluation does. [inheritReferencedLayer] reads the same
     * paths, so that the inherited cells of a reference are only at the paths of its activations.
     */
    private fun applicableTargets(targets: List<CellTarget>, ext: ResolvedExtension): List<CellTarget> =
        targets.distinctBy { it.path }.filter { registry.extensionApplicabilityError(ext, it.scope) == null }

    /**
     * Appends the cells of [layer], the layer of a preset of [ext] referenced at an activation position, as inherited
     * contributions on [Plane.Referenced] (`docs/specs/presets-spec.md` §17.2). An inherited container descriptor then
     * folds below the op records of the referencing body (§17.1).
     *
     * [layer] is the merge of the preset's layer over the empty environment. Each cell then names its innermost preset
     * and its definition site, and this function changes only its path.
     *
     * The paths of the layer's cells start at [ext], such as `(Outer, [inner:Inner])`, since the layer has no carrier.
     * Each becomes the path of a target, the step of the activation and its own steps, such as
     * `(T, [outer:Outer, inner:Inner])` (`docs/specs/composable-defaults-spec.md` §7.2). That is the path of a nested
     * activation written in the referencing body.
     */
    private fun inheritReferencedLayer(
        ctx: WalkContext,
        layer: DefaultsEnvironment,
        ext: ResolvedExtension,
        targets: List<CellTarget>,
    ) {
        if (layer.isEmpty) return
        val extTargets = stepTargets(applicableTargets(targets, ext), ext.blockName, ext)
        if (extTargets.isEmpty()) return
        inheritLayer(ctx, layer, Plane.Referenced, reroot = { path -> rerootUnder(path, ext, extTargets) })
    }

    /**
     * Appends every node of [layer] as inherited contributions on [plane], at the paths that [reroot] gives for its
     * path. Three places inherit a layer through it:
     *
     * - an activation-position reference ([inheritReferencedLayer]);
     * - a value-position reference ([contributeReference], `docs/specs/presets-spec.md` §17.5);
     * - a head that names another preset ([buildEntry], §17.3).
     *
     * Every node takes part, not only the cells of the head's scope (§17.2), and each keeps its activation origins.
     */
    private inline fun inheritLayer(
        ctx: WalkContext,
        layer: DefaultsEnvironment,
        plane: Plane,
        reroot: (ActivationPath) -> List<ActivationPath>,
    ) {
        if (layer.isEmpty) return
        for ((path, node) in layer.nodes()) {
            if (node.cells.isEmpty() && node.activationOrigins.isEmpty() && node.appliedPresets.isEmpty()) continue
            for (newPath in reroot(path)) {
                val targets = listOf(CellTarget(newPath))
                // The marks of the presets that the referenced layer applies move with its cells
                // (`docs/specs/presets-spec.md` §6.4). The referencing preset then holds them at the new path. A mark
                // of a refined base is one depth deeper, since its presets rank below those that the refining body
                // names (§17.2 and §17.3).
                val deeper = if (plane == Plane.Refined) 1 else 0
                for ((name, a) in node.appliedPresets) ctx.appliedMarks += AppliedMark(newPath, name, a.by, a.depth + deeper)
                // Each origin stays an activation of its own, at its definition site, since activation is a union of
                // mentions (`docs/specs/composable-defaults-spec.md` §7).
                for (origin in node.activationOrigins) {
                    ctx.activations += ExtActivation(newPath, origin.documentName, origin.loc, origin.endLoc, origin.layer)
                }
                for ((name, cell) in node.cells) inheritCell(ctx, targets, name, cell, plane)
            }
        }
    }

    /**
     * Appends the contributions from which the composition folded [cell], a cell of a referenced layer. A container
     * cell gives one for each point, on [plane], with the point's [ContainerOrigin], which the new fold keeps, and its
     * level in the cell ([ContainerCellComposer.levels]). A presence and a union branch carry their display fields
     * ([EntryValue.Restamped]). A poisoned cell, a container cell with a `cellPoison` included, gives an
     * [InheritedPoison] and no contribution.
     */
    private fun inheritCell(ctx: WalkContext, targets: List<CellTarget>, name: String, cell: DefaultsCell, plane: Plane) {
        when (cell) {
            is ResolvedDefault ->
                ctx.contributions += LeafContribution(targets, name, EntryValue.Whole(cell), plane)
            is UnionCell -> ctx.contributions += LeafContribution(
                targets, name,
                EntryValue.UnionBranch(cell.branch, cell.scalarValue, cell.documentName, cell.loc, cell.endLoc, cell.source, cell.layer, cell.preset),
                plane,
            )
            is RecordPresenceCell -> ctx.contributions += LeafContribution(
                targets, name,
                EntryValue.RecordPresence(cell.documentName, cell.loc, cell.endLoc, cell.source, cell.layer, cell.preset),
                plane,
            )
            is ListComposedCell ->
                if (cell.cellPoison != null) ctx.inheritedPoisons += InheritedPoison(targets, name, cell)
                else {
                    val levels = ContainerCellComposer.levels(cell.descriptors.size, cell.reachableBelow)
                    for (i in cell.descriptors.indices) {
                        val origin = cell.origins[i]
                        ctx.contributions += LeafContribution(
                            targets, name,
                            EntryValue.ListContribution(
                                cell.descriptors[i], origin.documentName, origin.loc, origin.endLoc, origin.scope, origin,
                                inheritedFrom = cell, inheritedLevel = levels[i],
                            ),
                            plane,
                        )
                    }
                }
            is MapComposedCell ->
                if (cell.cellPoison != null) ctx.inheritedPoisons += InheritedPoison(targets, name, cell)
                else {
                    val levels = ContainerCellComposer.levels(cell.descriptors.size, cell.reachableBelow)
                    for (i in cell.descriptors.indices) {
                        val origin = cell.origins[i]
                        ctx.contributions += LeafContribution(
                            targets, name,
                            EntryValue.MapContribution(
                                cell.descriptors[i], origin.documentName, origin.loc, origin.endLoc, origin.scope, origin,
                                inheritedFrom = cell, inheritedLevel = levels[i],
                            ),
                            plane,
                        )
                    }
                }
            is PoisonedCell -> ctx.inheritedPoisons += InheritedPoison(targets, name, cell)
        }
    }

    private fun displayProperty(rp: ResolvedProperty, value: EffectiveValue, assignment: xdl.data.ast.PropertyAssignment): EffectiveProperty =
        EffectiveProperty(rp.name, rp.type, value, Provenance.Config, assignment.name.loc, assignment.name.endLoc)
    // endregion

    // region Unknown and ambiguous targets
    /**
     * The unknown-target error of [name], with the near misses of [known] as its did-you-mean. For a qualified [name],
     * [known] are names of its package ([namesInPackageOf]), and each suggestion is qualified with the package.
     */
    private fun unknown(doc: String, name: ConfigQualifiedName, known: List<String>): EvalError {
        val suggestions = if (name.isQualified) {
            val pkg = name.parts.dropLast(1).joinToString(".") { it.name }
            DidYouMean.suggestNames(name.last.name, known).map { "$pkg.$it" }
        } else {
            DidYouMean.suggestNames(name.text, known)
        }
        return unknownTarget(doc, name, suggestions)
    }

    /**
     * The unknown-target error of [name], with [suggestions] after [reason], a `; …` clause that says why the head
     * names nothing. Only the declared names of [unknownAbsolute] take a reason.
     */
    private fun unknownTarget(
        doc: String,
        name: ConfigQualifiedName,
        suggestions: List<String>,
        reason: String = "",
    ): EvalError = EvalError(
        loc = name.loc, endLoc = name.endLoc, documentName = doc,
        message = "unknown target '${name.text}' in a defaults rule" + reason +
            (DidYouMean.formatSuffix(suggestions) ?: ""),
        code = if (suggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
        data = if (suggestions.isNotEmpty()) DiagnosticData.Suggestions(suggestions) else null,
    )

    /**
     * The ambiguity error of [name], which matches [qnames]. Each match is also a rewrite of the head that resolves,
     * since a qualified head resolves by its qname (`docs/specs/defaults-as-typed-data.md` §3.1). The error carries the
     * rewrites as [DiagnosticData.Suggestions] under [DiagnosticCodes.C_AMBIGUOUS_TARGET], and its message lists every
     * match.
     *
     * The rewrites are the candidates of [qualifiable] with a package, since a qname of one segment has no qualified
     * spelling. A caller passes fewer candidates where a rewrite would only give the next error. At a preset head, it
     * leaves out the traits, since a preset head names no trait (`docs/specs/presets-spec.md` §4). At a component of a
     * compound head, it leaves out the records, which no intersection takes, and every trait that another component
     * names ([resolveCompoundHead]).
     *
     * Deliberate: the message lists every match, and not only the rewrites. The name matches each, and a message
     * without one would describe a collision that the author cannot see.
     */
    private fun ambiguous(
        doc: String,
        name: ConfigQualifiedName,
        qnames: List<String>,
        qualifiable: List<String> = qnames,
    ): EvalError {
        val candidates = qualifiable.filter { it.contains('.') }.sorted()
        return EvalError(
            loc = name.loc, endLoc = name.endLoc, documentName = doc,
            message = "ambiguous target '${name.text}' in a defaults rule; it matches " +
                qnames.sorted().joinToString(", ") + " — qualify the name to disambiguate",
            code = if (candidates.isNotEmpty()) DiagnosticCodes.C_AMBIGUOUS_TARGET else null,
            data = if (candidates.isNotEmpty()) DiagnosticData.Suggestions(candidates) else null,
        )
    }
    // endregion

    /**
     * The specificity ranks of a rule head (`docs/specs/composable-defaults-spec.md` §2), where a lower rank is more
     * specific. Two rules of one contributor at one rank that disagree conflict (§12.6). An extension head has the rank
     * of a record, more specific than a trait that the extension carries (§7). Within one contributor, a longer rule
     * path comes before the rank ([ActivationPath]).
     */
    internal companion object {
        const val RANK_ROOT = 0
        const val RANK_EXTENSION = 1
        const val RANK_RECORD = 1
        const val RANK_TRAIT_INTERSECTION = 2
        const val RANK_TRAIT = 3

        /**
         * The rank of the points of an activated preset, more specific than [RANK_ROOT] (`docs/specs/presets-spec.md`
         * §6.3). No rule head resolves to it. The activation of a preset gives it to the preset's points when it folds
         * them over an ambient container cell ([xdl.eval.ComposedCell]). The points enter at the layer of the invoking
         * document. There, this rank orders them above an ambient root rule of the same contributor.
         */
        const val RANK_PRESET_ACTIVATION = -1
    }
}
