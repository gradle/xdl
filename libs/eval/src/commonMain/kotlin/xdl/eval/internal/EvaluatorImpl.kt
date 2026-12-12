package xdl.eval.internal

import xdl.data.ast.AnonymousBlock
import xdl.data.ast.Block
import xdl.data.ast.BoolValue
import xdl.data.ast.ConfigFile
import xdl.data.ast.FloatValue
import xdl.data.ast.Identifier
import xdl.data.ast.IdentifierValue
import xdl.data.ast.IntValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.QualifiedName
import xdl.data.ast.StringValue
import xdl.data.ast.SymbolValue
import xdl.data.ast.Value
import xdl.data.ast.headText
import xdl.eval.foldList
import xdl.eval.recordBranchNamed
import xdl.eval.ActivationOrigin
import xdl.eval.DiagnosticCodes
import xdl.eval.DiagnosticData
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveExtension
import xdl.eval.EffectiveList
import xdl.eval.EffectiveMapEntry
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveValue
import xdl.eval.EvalError
import xdl.eval.EvalWarning
import xdl.eval.ExtensibleScope
import xdl.eval.PathNode
import xdl.eval.containsDefaultRule
import xdl.eval.declaredProperties
import xdl.eval.kindLabel
import xdl.eval.BodyEvaluator
import xdl.eval.DefaultsRuleResolver
import xdl.eval.DefaultsEnvironment
import xdl.eval.NoPresets
import xdl.eval.PresetResolution
import xdl.eval.PresetResolver
import xdl.eval.DidYouMean
import xdl.eval.EvaluationResult
import xdl.eval.ListDescriptor
import xdl.eval.MapDescriptor
import xdl.eval.MapValueContribution
import xdl.eval.RecordLeafContribution
import xdl.eval.PrimitiveKind
import xdl.eval.DefaultsCell
import xdl.eval.PoisonedCell
import xdl.eval.RecordPresenceCell
import xdl.eval.relatedLocations
import xdl.eval.ResolvedDefault
import xdl.eval.ScopeKey
import xdl.eval.UnionCell
import xdl.eval.ResolvedDefaultRule
import xdl.eval.PrimitiveValue
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.Provenance
import xdl.eval.QName
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedPrimitive
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.SeedOp
import xdl.eval.renderTypeName
import xdl.schema.ast.LiteralValue
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.containerReaches
import xdl.eval.AppliedPreset
import xdl.eval.ContainerOrigin
import xdl.eval.ContainerPoison
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposition
import xdl.eval.LeafPoison
import xdl.eval.ListComposedCell
import xdl.eval.MapComposedCell
import xdl.eval.MapFoldResult
import xdl.eval.MapOrderPoison
import xdl.eval.MapValueFold
import xdl.eval.renderMapOrderConflict
import xdl.eval.renderPoisonPath
import xdl.eval.PoisonKind
import xdl.eval.EffectivePoison
import xdl.eval.PoisonedMapEntry
import xdl.eval.CleanMapEntry
import xdl.eval.PoisonContributor
import xdl.eval.PoisonPathStep
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveMap
import xdl.eval.EffectiveRecord
import xdl.eval.buildListValue
import xdl.eval.buildMapValue
import xdl.eval.foldMap
import xdl.eval.forEachOrderedPair
import xdl.eval.precedes
import xdl.eval.KEYS_PER_ORDER_EDGE
import xdl.eval.valueKey

/**
 * The document name of every diagnostic that the evaluator locates in the configuration it evaluates. The caller does
 * not give the evaluator the file name of the configuration. [xdl.eval.EvalErrorFormatter.format] resolves a diagnostic
 * of this name against the source map of the configuration, and prints the name as its file label.
 */
internal const val CONFIG_DOCUMENT_NAME = "config"

/**
 * The record width up to which [EvaluatorImpl.evaluateRecordBody] finds the assignment of a name by a linear scan of
 * the record's assignments. A wider record gets a hash index of them, which keeps the lookups linear in its width.
 *
 * Deliberate: [EvaluatorImpl.evaluateRecordBody] scans a narrow record, and does not index it. The scan allocates
 * nothing and hashes no name, while the index allocates a map for each record body.
 */
private const val LINEAR_SCAN_MAX = 16

private const val CHAIN_STRIDE = 3

private const val CHAIN_STEP = 0
private const val CHAIN_SCOPE = 1
private const val CHAIN_CURSORS = 2

/**
 * The initial capacity of [EvaluatorImpl.chain], in slots. Each growth doubles the capacity, which keeps it a multiple
 * of [CHAIN_STRIDE], as the test of a full array in [EvaluatorImpl.pushChainFrame] requires.
 */
private const val CHAIN_INITIAL = CHAIN_STRIDE * 4

/**
 * The rule resolver of an evaluator given none, which resolves no rule, since the resolution of a rule is not in this
 * module. The evaluator leaves out of the effective tree a rule that this resolver resolves to null. It also leaves
 * out a rule whose head a given resolver cannot resolve. With either resolver, the errors of the head and the body of
 * a rule come from the build of its [DefaultsEnvironment], not from the evaluation.
 */
private val DefaultDefaultsRuleResolver = DefaultsRuleResolver { _, _ -> null }

/**
 * The ops of a list op record, in the order of `docs/specs/composable-defaults-spec.md` §4, which the "expected one of"
 * messages print.
 */
private val LIST_OPS: Set<String> = linkedSetOf("seed", "prepend", "append", "remove", "reset", "restrict")

/** The ops of a map op record, in the order of `docs/specs/composable-defaults-spec.md` §4. */
private val MAP_OPS: Set<String> = linkedSetOf("seed", "put", "sort", "remove", "reset", "restrict")

/** The seed-setting ops, of which an op record holds at most one (`docs/specs/composable-defaults-spec.md` §12.1). */
private val SEED_OPS: Set<String> = setOf("seed", "reset", "restrict")

/**
 * The checked ops of a list op record (`docs/specs/composable-defaults-spec.md` §4), which
 * [EvaluatorImpl.parseListOpRecord] gives. The two functions that build a [ListDescriptor] from an op record, for a
 * configuration and for a rule body, read it.
 */
private class ParsedListOps(
    val seed: SeedOp?,
    val seedElements: List<EffectiveValue>,
    val prepend: List<EffectiveValue>,
    val append: List<EffectiveValue>,
    val remove: List<EffectiveValue>,
)

/**
 * The checked ops of a map op record, as [ParsedListOps] are for a list, which [EvaluatorImpl.parseMapOpRecord] gives.
 */
private class ParsedMapOps(
    val seed: SeedOp?,
    val seedEntries: List<Pair<EffectiveValue, MapValueContribution>>,
    val put: List<Pair<EffectiveValue, MapValueContribution>>,
    val removeKeys: List<EffectiveValue>,
    val sortKeys: List<EffectiveValue>,
)

/**
 * The evaluator behind [xdl.eval.Evaluator]: the [EffectiveDefinition] of [configFile] against [registry], with its
 * errors and warnings. An instance serves one use, which is one [evaluate] call or the calls of one caller through
 * [BodyEvaluator], in sequence. Its mutable state lives for that use only. An instance reads [registry] without writing
 * it (`docs/specs/schema-registry.md` §7.1).
 *
 * An evaluation reads the defaults rules from a [DefaultsEnvironment], and resolves rules and presets with resolvers
 * that its caller provides. Without them, no rule applies or resolves, and the evaluation invokes no preset.
 */
internal class EvaluatorImpl(
    private val registry: SchemaRegistry,
    private val configFile: ConfigFile,
    defaults: DefaultsEnvironment = DefaultsEnvironment.EMPTY,
    defaultsRuleResolver: DefaultsRuleResolver? = null,
    /**
     * The resolver of a head that names no schema declaration, at the top level, at a value or at an activation
     * (`docs/specs/presets-spec.md` §6.1). With [NoPresets], such a head is the ordinary error of an unknown name. The
     * resolver of a quoted rule body is at [xdl.eval.Evaluator.bodyEvaluator].
     */
    private val presetResolver: PresetResolver = NoPresets,
) : BodyEvaluator {
    private val errors = ArrayList<EvalError>()

    private val warnings = ArrayList<EvalWarning>()

    /**
     * The defaults environment this evaluation reads, at first the `defaults` of the constructor. [bareTopLevelRoot]
     * replaces it when the top-level head invokes a preset, whose layer then reaches every body of the tree
     * (`docs/specs/presets-spec.md` §6.2). [withPresetLayer] replaces it for the subtree of a nested invocation, and
     * restores it after.
     *
     * It is a plain `var`, since an instance serves one use (see [EvaluatorImpl]). The top-level replacement happens
     * before any descent reads it.
     */
    private var activeDefaults: DefaultsEnvironment = defaults

    /**
     * Whether [activeDefaults] has a node ([DefaultsEnvironment.isEmpty]). When it does not, the evaluation looks up no
     * default. Every function that replaces [activeDefaults] sets it again.
     */
    private var hasDefaults = !activeDefaults.isEmpty

    /**
     * Whether this is a first pass ([xdl.eval.Evaluator.evaluateSelectingNested]), which [evaluate] sets when given
     * `only`. In that pass, a default materializes no body. As in any pass, the pass evaluates a body written in
     * the configuration.
     */
    private var selecting = false

    /**
     * The scopes that a default is materializing on the current descent, each a record or an extension that is not
     * written in the configuration. A default does not materialize a scope already in the set, which bounds every cycle
     * of materialization. Examples are a record and an extension that materialize each other, and an extension
     * `extension E with T for T` applicable to its own body.
     *
     * The two guards of a materialization are in `docs/specs/composable-defaults-spec.md` §7.2. The descent that adds a
     * scope removes it in a `finally`.
     */
    private val defaultDescentPath = HashSet<ResolvedType>()

    // region Owner path and rule-path chain state
    /**
     * The names from the root of the definition down to the current record body. [pathTo] gives it as the path of a
     * `C-DEFAULT-CONFLICT` error ([DiagnosticData.ConflictingDefaults.path]). A scalar [PoisonedCell], or a poisoned
     * container cell, leaves its property out of the tree. A reader of the effective view places the marker of such a
     * conflict by its path (`docs/specs/effective-view.md` §3.6).
     *
     * Each named descent pushes its name: the root ([evaluate]), a property that is not a container, and an extension
     * activation. The evaluator keeps the path only when [hasDefaults] is set, since a poisoned cell exists only in a
     * defaults environment.
     *
     * [pathBarrier] counts the list and map walks around the current body. No name reaches an element or an entry, so a
     * poison under one reports an empty path (`docs/specs/effective-view.md` §3.6).
     */
    private val ownerPath = ArrayList<String>()
    private var pathBarrier = 0

    /**
     * The rule-path chain of the current descent (`docs/specs/composable-defaults-spec.md` §7.2), with one frame for
     * each body under evaluation, innermost last. A frame is [CHAIN_STRIDE] slots:
     *
     * - [CHAIN_STEP] holds the name of the step into the body. It is `null` at the root of a chain: the top-level body,
     *   a container element (§7.2), or the body where a preset layer sets [hasDefaults].
     * - [CHAIN_SCOPE] holds the scope of the body.
     * - [CHAIN_CURSORS] holds the live cursors of the body. An ancestor that is an instance of a head has a live cursor
     *   when its trie has a node at the steps to the body. The cursor is that [PathNode]. They are in order, farthest
     *   head first, which puts the type scope of the body last. The slot holds `null` for no cursor and the [PathNode]
     *   for one, so that only a body that several heads reach allocates a list.
     *
     * The cells of a body are then those of its farthest live cursor, which the evaluator reads by reference
     * ([PathNode.cells]). A default activates an extension at a body when a live cursor has a child at the step
     * `(blockName, ext)` with activation origins. The evaluator builds no [xdl.eval.ActivationPath].
     *
     * The evaluator keeps the chain only when [hasDefaults] is set, as it keeps [ownerPath]. Within a descent,
     * [hasDefaults] turns on only where [withPresetLayer] merges a preset layer over an empty environment, since a
     * merge removes no node. The paths of that layer start at the invoked scope, and the [evaluateRecord] of that scope
     * starts the chain.
     *
     * Deliberate: the chain is one array, which its first push allocates, and not an `ArrayList` for each slot. Every
     * evaluation would allocate three lists, with defaults or without. The lists were measured with JMH and `-prof gc`,
     * at 1,000 configurations an operation. They cost 256 more bytes for each configuration with defaults and 92 more
     * without (benchmark and platform not recorded). On `PresetBenchmark` in `:benchmark`, they cost about 11% more
     * time (platform not recorded). The first push happens only when [hasDefaults] is set.
     */
    private var chain: Array<Any?>? = null

    /** The number of live frames in [chain]. The slots from `chainSize * CHAIN_STRIDE` on hold `null`. */
    private var chainSize = 0

    private inline fun <T> underPathSegment(name: String, body: () -> T): T {
        if (!hasDefaults) return body()
        ownerPath.add(name)
        try {
            return body()
        } finally {
            ownerPath.removeAt(ownerPath.size - 1)
        }
    }

    private inline fun <T> underPathBarrier(body: () -> T): T {
        if (!hasDefaults) return body()
        pathBarrier++
        val savedElementDepth = elementOwnerDepth
        elementOwnerDepth = ownerPath.size
        try {
            return body()
        } finally {
            pathBarrier--
            elementOwnerDepth = savedElementDepth
        }
    }

    /**
     * The size of [ownerPath] at the innermost open [underPathBarrier], or `-1` outside every container walk.
     * [evaluateRecord] reads a body whose [ownerPath] is not longer than this size as a container element, which starts
     * a path of its own (`docs/specs/composable-defaults-spec.md` §7.2). The evaluator pushes no name between the
     * barrier and an element. A record property inside the element pushes its name, and is a step from the element.
     */
    private var elementOwnerDepth = -1

    private fun pathTo(propName: String): List<String> =
        if (pathBarrier > 0) emptyList() else ownerPath + propName
    // endregion

    private val ruleResolver: DefaultsRuleResolver = defaultsRuleResolver ?: DefaultDefaultsRuleResolver

    override fun evaluateStandalone(value: Value, expected: ResolvedType): EffectiveValue? =
        evaluateValue(value, expected)

    override fun takeErrors(): List<EvalError> = errors.toList().also { errors.clear() }

    // region Top-level body
    /**
     * The evaluation of [configFile]. A non-null [only] makes it a first pass, whose contract is at
     * [xdl.eval.Evaluator.evaluateSelectingNested]. It passes [only] to the root body and to no nested body, so that it
     * evaluates every nested body in full.
     */
    fun evaluate(only: Set<String>? = null): EvaluationResult {
        selecting = only != null
        if (configFile.bodies.isEmpty()) {
            errors += EvalError(
                loc = 0,
                endLoc = 0,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "configuration is empty; expected a top-level body block",
            )
            return EvaluationResult(null, errors.toList())
        }

        if (configFile.bodies.size > 1) {
            val first = configFile.bodies[0].head.headText()
            val second = configFile.bodies[1]
            errors += EvalError(
                loc = second.loc,
                endLoc = second.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "multiple top-level bodies are not yet supported; found '$first' and '${second.head.headText()}'",
            )
            return EvaluationResult(null, errors.toList())
        }

        val body = configFile.bodies[0]
        // A top-level body names a root by its block name, bare or qualified (`docs/specs/root-block-names.md` §2.1).
        // A compound head names no root and is not a misspelling of one, so its error has no suggestion.
        val soleName = body.soleName
        if (soleName == null) {
            errors += EvalError(
                loc = body.head.first().loc,
                endLoc = body.head.last().endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "'${body.head.headText()}' is not a valid root",
            )
            return EvaluationResult(null, errors.toList())
        }
        val root = (
            if (soleName.isQualified) qualifiedTopLevelRoot(soleName) else bareTopLevelRoot(soleName.last)
        ) ?: return EvaluationResult(null, errors.toList())

        val record = underPathSegment(root.blockName) {
            evaluateRecord(body, root.rootProperties, root.blockName, root, only)
        }

        // This function returns a definition whatever the errors, partial where they are; see `EvaluationResult`.
        return EvaluationResult(
            definition = EffectiveDefinition(root.blockName, root, record),
            errors = errors.toList(),
            warnings = warnings.toList(),
        )
    }

    /**
     * The root that a bare top-level head names, by its block name or else through the presets
     * (`docs/specs/presets-spec.md` §6.1), or null after the error. A block name that several roots share is a schema
     * name. This function reports its ambiguity, and does not invoke a preset of the same name
     * (`docs/specs/root-block-names.md` §2.2).
     *
     * A preset replaces [activeDefaults] with the merge of the environment and its layer, for the whole evaluation
     * (`docs/specs/presets-spec.md` §6.2). The ranges of the definition stay those of the written head, [headIdent].
     */
    private fun bareTopLevelRoot(headIdent: Identifier): ResolvedRoot? {
        val blockName = headIdent.name
        val declarers = registry.rootsWithBlockName(blockName)
        if (declarers.size == 1) return declarers[0]
        if (declarers.isNotEmpty()) {
            errors += BlockNames.ambiguousHead(
                blockName, headIdent.loc, headIdent.endLoc, declarers,
                registry::qualifiedBlockNameOf, registry.schemaSourceMaps(),
            )
            return null
        }
        when (val resolution = presetResolver.resolveTopLevel(blockName)) {
            null -> {
                // The candidates leave out the block names that several roots share (`docs/specs/root-block-names.md`
                // §5.1).
                //
                // TODO: Leave out of the preset names a preset that a shared block name shadows. Today such a preset is
                // in `topLevelNames`, so the message can suggest the shared block name, which gives the error above.
                val suggestions = DidYouMean.suggestNames(
                    blockName,
                    registry.knownBlockNames().filter { registry.rootsWithBlockName(it).size == 1 } +
                        presetResolver.topLevelNames(),
                )
                errors += EvalError(
                    loc = headIdent.loc,
                    endLoc = headIdent.endLoc,
                    documentName = CONFIG_DOCUMENT_NAME,
                    message = "'$blockName' is not a valid root" + (DidYouMean.formatSuffix(suggestions) ?: ""),
                    code = if (suggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
                    data = if (suggestions.isNotEmpty()) DiagnosticData.Suggestions(suggestions) else null,
                )
                return null
            }
            is PresetResolution.Found -> {
                // The cast holds by the contract of `PresetResolver.resolveTopLevel`, which gives `WrongKind` for a
                // target that is not a root.
                activeDefaults = resolution.environment
                hasDefaults = !activeDefaults.isEmpty
                return resolution.target as ResolvedRoot
            }
            is PresetResolution.Poisoned -> {
                errors += presetPoisonedError(blockName, resolution.contributors, resolution.detail, headIdent.loc, headIdent.endLoc)
                return null
            }
            is PresetResolution.WrongKind -> {
                errors += presetPositionMismatchError(
                    blockName, resolution.kindLabel, resolution.scopeName,
                    "a top-level body", headIdent.loc, headIdent.endLoc,
                )
                return null
            }
        }
    }

    /**
     * The root that a qualified top-level head names ([SchemaRegistry.rootsAtTopLevel]), or null after the error. A
     * head that several roots match, because one package declares the block name twice, takes the ambiguity error of a
     * bare head (`docs/specs/root-block-names.md` §4.2).
     *
     * It locates a miss at the whole head, and gives it the suggestions of §5.2. It suggests only a root with a
     * qualified block name (§1.3).
     */
    private fun qualifiedTopLevelRoot(head: QualifiedName): ResolvedRoot? {
        val parts = head.parts.map { it.name }
        val matches = registry.rootsAtTopLevel(parts)
        if (matches.size == 1) return matches[0]
        if (matches.isNotEmpty()) {
            errors += BlockNames.ambiguousHead(
                head.text, head.loc, head.endLoc, matches, registry::qualifiedBlockNameOf, registry.schemaSourceMaps(),
            )
            return null
        }
        val typeRoot = registry.resolveRootByQName(QName(parts))
        val suggestions: List<String>
        val reason: String
        if (typeRoot != null) {
            suggestions = listOfNotNull(registry.qualifiedBlockNameOf(typeRoot))
            reason = "; a top-level body names a root by its block name"
        } else {
            val pkg = parts.subList(0, parts.size - 1)
            val pool = registry.allRoots()
                .filter { it.qname.parts.subList(0, it.qname.parts.size - 1) == pkg && registry.qualifiedBlockNameOf(it) != null }
                .map { it.blockName }
            suggestions = DidYouMean.suggestNames(parts.last(), pool).map { (pkg + it).joinToString(".") }
            reason = ""
        }
        errors += EvalError(
            loc = head.loc,
            endLoc = head.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "'${head.text}' is not a valid root$reason" + (DidYouMean.formatSuffix(suggestions) ?: ""),
            code = if (suggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
            data = if (suggestions.isNotEmpty()) DiagnosticData.Suggestions(suggestions) else null,
        )
        return null
    }
    // endregion

    // region Preset invocation
    /**
     * The "usable at" clause of the error of the invocation of a preset at a wrong position, from the position matrix
     * of `docs/specs/presets-spec.md` §6.2. [kindLabel] is the kind of the resolved target, and not of the position.
     * The clause of an extension names no scope, as the matrix does.
     */
    private fun invocationPositionPhrase(kindLabel: String, scopeName: String): String = when (kindLabel) {
        "record" -> "a $scopeName-typed property"
        "extension" -> "an activation position inside a carrier the extension applies to"
        "root" -> "the top-level body"
        else -> "its matching invocation position"
    }

    /**
     * The error of an invocation of the poisoned preset [name], at the head, at every position
     * (`docs/specs/presets-spec.md` §5.1 and §8). [PresetResolution.Poisoned] carries no name, so the caller passes the
     * name it looked up.
     */
    private fun presetPoisonedError(name: String, contributors: List<PoisonContributor>, detail: String, loc: Int, endLoc: Int): EvalError =
        EvalError(
            loc = loc,
            endLoc = endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "conflicting preset '$name': " +
                contributors.joinToString(" and ") { it.label } +
                " ($detail); invoking a conflicting preset name is not resolvable",
            code = DiagnosticCodes.C_PRESET_CONFLICT,
            related = relatedLocations(contributors),
        )

    /**
     * The error of a preset whose target is not usable at the position of the invocation (`docs/specs/presets-spec.md`
     * §6.2), the same at every position. [kindLabel] and [scopeName] name the resolved target, and [positionClause]
     * names the position, such as `"a top-level body"` or `"an extension activation"`.
     *
     * It is also the error of a record-headed preset whose record is not the expected one. Only the caller has the
     * expected type, so it passes the kind and the name of the target of the [PresetResolution.Found].
     */
    private fun presetPositionMismatchError(name: String, kindLabel: String, scopeName: String, positionClause: String, loc: Int, endLoc: Int): EvalError =
        EvalError(
            loc = loc,
            endLoc = endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "preset '$name' targets $kindLabel '$scopeName' — " +
                "usable at ${invocationPositionPhrase(kindLabel, scopeName)}, " +
                "not as $positionClause",
            code = DiagnosticCodes.C_PRESET_KIND_MISMATCH,
        )

    /**
     * The presets applied at the body that the step of [stepName] and [scope] enters from the current frame
     * ([PathNode.appliedPresets]). The function reads the child at that step of each live cursor, and the root of
     * [scope], the positions from which [cursorsFor] reads the cells of the body. Of two marks of one name, it keeps
     * the mark that [AppliedPreset.preferredOver] keeps. A null [stepName] stands for a container element, a fresh root
     * that only the root of [scope] reaches. The result is empty with no defaults or no preset resolver, since then no
     * mark exists.
     */
    private fun presetsAppliedAt(stepName: String?, scope: ExtensibleScope): Map<String, AppliedPreset> {
        if (!hasDefaults || presetResolver === NoPresets) return emptyMap()
        var out: MutableMap<String, AppliedPreset>? = null
        fun add(applied: Map<String, AppliedPreset>?) {
            if (applied.isNullOrEmpty()) return
            val m = out ?: LinkedHashMap<String, AppliedPreset>().also { out = it }
            for ((name, a) in applied) {
                val prior = m[name]
                if (prior == null || a.preferredOver(prior)) m[name] = a
            }
        }
        if (stepName != null && chainSize > 0) {
            val cursors = currentCursors()
            if (cursors is PathNode) {
                add(cursors.child(stepName, scope)?.appliedPresets)
            } else if (cursors != null) {
                // A cursor slot that holds neither `null` nor a `PathNode` holds the `ArrayList<PathNode>` of
                // `cursorsFor`.
                @Suppress("UNCHECKED_CAST")
                val list = cursors as ArrayList<PathNode>
                for (i in list.indices) add(list[i].child(stepName, scope)?.appliedPresets)
            }
        }
        add(activeDefaults.root(scope)?.appliedPresets)
        return out ?: emptyMap()
    }

    /**
     * The name of the step by which [evaluateRecord] enters the body at the current value position, read before it
     * descends. It is the name of the property under evaluation, or null for a container element.
     */
    private fun valueStepName(): String? =
        if (chainSize == 0 || ownerPath.size <= elementOwnerDepth) null else ownerPath.lastOrNull()

    /**
     * The presets of [applied] above which no other preset of [applied] ranks ([ranksAbove]), the most specific names
     * for the position.
     */
    private fun mostSpecificApplied(applied: Map<String, AppliedPreset>): List<String> =
        applied.keys.filter { p -> applied.keys.none { q -> q != p && ranksAbove(q, p, applied) } }.sorted()

    /**
     * Whether the applied preset [q] ranks above the applied preset [p] at a position. It does when [q] refines [p]
     * (`docs/specs/presets-spec.md` §17.3), or when [p] has the greater depth ([AppliedPreset.depth]). For example, a
     * preset that the body of a refinement references ranks above the presets of the base that it refines (§17.2).
     */
    private fun ranksAbove(q: String, p: String, applied: Map<String, AppliedPreset>): Boolean {
        if (p in presetResolver.presetsIncludedBy(q)) return true
        val dq = applied[q]?.depth ?: return false
        val dp = applied[p]?.depth ?: return false
        return dq < dp
    }

    /**
     * [resolution], or null when its preset is applied at this position already. Such an invocation composes
     * (`docs/specs/presets-spec.md` §6.4). Only its body applies, over the current environment, which holds the cells
     * of the preset where the outer application placed them. [withPresetLayer] merges a resolution that this function
     * returns. Reports the warning of [respecifiedWarning] when a more specific preset is applied at the position
     * ([mostSpecificApplied]).
     */
    private fun composeIfApplied(
        resolution: PresetResolution.Found,
        stepName: String?,
        scope: ExtensibleScope,
        loc: Int,
        endLoc: Int,
    ): PresetResolution.Found? {
        val applied = presetsAppliedAt(stepName, scope)
        val name = resolution.presetName
        if (name !in applied) return resolution
        val specific = mostSpecificApplied(applied)
        if (name !in specific) respecifiedWarning(name, specific.filter { ranksAbove(it, name, applied) }, applied, loc, endLoc)
        return null
    }

    /**
     * The clause of the warning of [respecifiedWarning] that says why the applied preset [mark] takes the place of
     * [replaced] at a position ([ranksAbove]). An inner invocation brought it, or a refinement replaced the preset that
     * its base applies.
     */
    private fun whyInPlaceOf(mark: AppliedPreset, replaced: AppliedPreset, applied: Map<String, AppliedPreset>): String {
        if (mark.via != null && replaced.via != null && mark.via != replaced.via) {
            return "'${mark.via}' is invoked inside '${replaced.via}'"
        }
        val refiner = mark.by ?: mark.via ?: return "a refinement replaces it"
        // The replaced preset can reach the position through a chain of presets that apply presets. The loop follows
        // its appliers to the first that the refiner refines, the preset that the clause names.
        val bases = presetResolver.presetsIncludedBy(refiner)
        var applier = replaced.by
        var hops = 0
        while (applier != null && applier !in bases && hops++ < applied.size) applier = applied[applier]?.by
        return if (applier != null && applier in bases) "'$refiner' refines '$applier'" else "'$refiner' refines the preset that applies it"
    }

    /**
     * The error at [loc] for [name], a preset that cannot be invoked here ([PresetResolver.unavailableReason]), or null
     * when [name] is not such a preset.
     */
    private fun presetUnavailableError(name: String?, loc: Int, endLoc: Int): EvalError? {
        val reason = name?.let(presetResolver::unavailableReason) ?: return null
        return EvalError(loc = loc, endLoc = endLoc, documentName = CONFIG_DOCUMENT_NAME, message = reason)
    }

    /**
     * Reports [DiagnosticCodes.W_PRESET_RESPECIFIED] at [loc] when [specific] is not empty. [written] names a position
     * at which the presets of [specific] are applied. It is a record type, the block name of an extension, or a preset
     * that one of them refines. The presets of [specific] stay applied whatever the configuration writes, and the
     * warning names the preset to write.
     */
    private fun respecifiedWarning(written: String, specific: List<String>, applied: Map<String, AppliedPreset>, loc: Int, endLoc: Int) {
        if (specific.isEmpty()) return
        val message = if (specific.size == 1) {
            val p = specific[0]
            val mark = applied[p]
            val by = mark?.by?.let { " by preset '$it'" } ?: ""
            val replaced = applied[written]
            when {
                written in presetResolver.presetsIncludedBy(p) ->
                    "preset '$p', which includes '$written', is still applied here$by; use '$p { … }' instead of '$written { … }' to avoid confusion"
                mark != null && replaced != null ->
                    "preset '$p' is still applied here$by, in place of ${replaced.by?.let { "the '$written' that preset '$it' applies" } ?: "'$written'"}, " +
                        "since ${whyInPlaceOf(mark, replaced, applied)}; use '$p { … }' instead of '$written { … }' to avoid confusion"
                else ->
                    "preset '$p' is still applied here$by; use '$p { … }' instead of '$written { … }' to avoid confusion"
            }
        } else {
            val names = specific.joinToString(", ") { "'$it'" }
            "presets $names are still applied here; name one of them instead of '$written { … }' to avoid confusion"
        }
        warnings += EvalWarning(
            loc = loc,
            endLoc = endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = message,
            code = DiagnosticCodes.W_PRESET_RESPECIFIED,
        )
    }

    /**
     * The result of [body], which this function runs with the environment of [resolution] in place of [activeDefaults].
     * The layer of the preset reaches only the subtree of the invocation (`docs/specs/presets-spec.md` §6.4), since a
     * `finally` restores the environment when [body] returns.
     *
     * The resolver has already merged the layer of [resolution] over the current [activeDefaults], as
     * [PresetResolver.resolveValue] says, so this function merges nothing for a nested invocation.
     */
    private inline fun <T> withPresetLayer(resolution: PresetResolution.Found?, body: () -> T): T {
        if (resolution == null) return body()
        val savedDefaults = activeDefaults
        val savedHasDefaults = hasDefaults
        activeDefaults = resolution.environment
        hasDefaults = !activeDefaults.isEmpty
        // The cursors of the chain are nodes of the trie of the old environment. `recomputeCursors` rebuilds them for
        // the new one from the step names and the scopes of the frames, which do not depend on the environment. The
        // rebuild is one pass over the live frames, at an invocation only. With it, the bodies below read the merged
        // layer through the ordinary walk.
        recomputeCursors()
        try {
            return body()
        } finally {
            activeDefaults = savedDefaults
            hasDefaults = savedHasDefaults
            recomputeCursors()
        }
    }

    /** Rebuilds the cursors of every live frame of [chain] for the current [activeDefaults]; see [withPresetLayer]. */
    private fun recomputeCursors() {
        val frames = chain ?: return
        for (i in 0 until chainSize) {
            val base = i * CHAIN_STRIDE
            val stepName = frames[base + CHAIN_STEP] as String?
            // The cursor slot of the enclosing frame, which this pass has already rebuilt.
            val enclosing = if (stepName == null || i == 0) null else frames[base - CHAIN_STRIDE + CHAIN_CURSORS]
            frames[base + CHAIN_CURSORS] = cursorsFor(stepName, frames[base + CHAIN_SCOPE] as ExtensibleScope, enclosing)
        }
    }
    // endregion

    /**
     * The origins of the rules that activate [ext] at the body of the live [cursors], over every head that reaches it,
     * farthest first. Each rule keeps its definition site, and presence is a union of mentions
     * (`docs/specs/composable-defaults-spec.md` §7). It returns the list of a single head by reference.
     *
     * An origin that several heads reach is in the list once. The merge of a preset at an invocation can place one
     * activation of a rule at two paths, the path of a bundle and the type-scoped path of the invoked layer
     * (`docs/specs/presets-spec.md` §6.4).
     */
    private fun activationOriginsAt(cursors: Any?, ext: ResolvedExtension): List<ActivationOrigin> {
        if (cursors == null) return emptyList()
        if (cursors is PathNode) return cursors.child(ext.blockName, ext)?.activationOrigins ?: emptyList()
        // A cursor slot that holds neither `null` nor a `PathNode` holds the `ArrayList<PathNode>` of `cursorsFor`.
        @Suppress("UNCHECKED_CAST")
        val list = cursors as ArrayList<PathNode>
        var single: List<ActivationOrigin>? = null
        var all: ArrayList<ActivationOrigin>? = null
        for (i in list.indices) {
            val origins = list[i].child(ext.blockName, ext)?.activationOrigins
            if (origins.isNullOrEmpty()) continue
            val first = single
            when {
                all != null -> for (o in origins) if (o !in all) all.add(o)
                first == null -> single = origins
                else -> {
                    val merged = ArrayList<ActivationOrigin>(first.size + origins.size)
                    merged.addAll(first)
                    for (o in origins) if (o !in merged) merged.add(o)
                    all = merged
                }
            }
        }
        return all ?: single ?: emptyList()
    }

    // region Preset table probes
    /**
     * The record-headed presets whose record is a branch of [expected], which widen the suggestions for an unknown
     * branch name (`docs/specs/presets-spec.md` §6.1). It resolves every record-headed preset, merging its environment,
     * and the evaluator calls it only when the branch name is already an error.
     */
    private fun unionPresetCandidates(expected: ResolvedUnion): List<String> {
        val names = presetResolver.valueNames()
        if (names.isEmpty()) return emptyList()
        return names.filter { candidate ->
            val resolved = presetResolver.resolveValue(candidate, activeDefaults)
            resolved is PresetResolution.Found && expected.branches.any { it === resolved.target }
        }
    }

    /**
     * The extension-headed presets whose extension is in [applicableExts], which widen the suggestions for an unknown
     * property name (`docs/specs/presets-spec.md` §6.1). The evaluator calls it only on that error, as it calls
     * [unionPresetCandidates].
     */
    private fun activationPresetCandidates(applicableExts: List<ResolvedExtension>): List<String> {
        if (applicableExts.isEmpty()) return emptyList()
        val names = presetResolver.activationNames()
        if (names.isEmpty()) return emptyList()
        return names.filter { candidate ->
            val resolved = presetResolver.resolveActivation(candidate, activeDefaults)
            resolved is PresetResolution.Found && applicableExts.any { it === resolved.target }
        }
    }

    /**
     * The message of a name that a body assigns twice, worded for what [name] is there (`docs/specs/presets-spec.md`
     * §6.2). The block name of an applicable extension activates it, and the name of an extension-headed preset invokes
     * it. Neither is a property. It tests schema names first, as in the resolution of a name
     * (`docs/specs/presets-spec.md` §6.1). The probe of the preset table changes no state, and runs only on this error.
     */
    private fun duplicateNameMessage(
        name: String,
        applicableExts: List<ResolvedExtension>,
        recordType: ResolvedType,
    ): String {
        if (applicableExts.any { it.blockName == name }) return "extension '$name' is activated more than once"
        if (recordType is ExtensibleScope) {
            val target = (presetResolver.resolveActivation(name, activeDefaults) as? PresetResolution.Found)?.target
            if (target is ResolvedExtension && target in applicableExts) return "preset '$name' is invoked more than once"
        }
        return "property '$name' is assigned more than once"
    }

    /**
     * The extensions that an assignment of [assignments] activates by invoking a preset (`docs/specs/presets-spec.md`
     * §6.2). An invocation is the activation of its extension, so [evaluateRecordBody] does not also activate that
     * extension from defaults, as for a written block name. The merged layer of the preset holds the ambient cells of
     * the extension.
     *
     * It resolves each name at most once. [evaluateRecordBody] calls it once for each record body, only with a real
     * resolver and a live cursor, outside the first settings pass. [consumedMask] and [consumedBig] mark the
     * assignments that a declared property consumed. It skips such an assignment with no probe, since the assignment
     * invokes no preset.
     */
    private fun presetActivatedExtensionTargets(
        assignments: List<PropertyAssignment>,
        consumedMask: Long,
        consumedBig: LongArray?,
    ): Set<ExtensibleScope> {
        var targets: MutableSet<ExtensibleScope>? = null
        for (i in assignments.indices) {
            val consumed =
                if (consumedBig != null) consumedBig[i ushr 6] and (1L shl i) != 0L
                else consumedMask and (1L shl i) != 0L
            if (consumed) continue
            // TODO: Skip an assignment whose name is the block name of an applicable extension, since a schema name
            // comes before a preset (`docs/specs/presets-spec.md` §6.1). Today this loop probes a preset that this
            // block name shadows. When it targets another extension, that extension loses its defaults-only activation,
            // with no diagnostic. For example, a preset `a` targets the extension `b`, which a default activates. A
            // body `t { a {} }` then activates `[a, b]` with no preset resolver, and `[a]` with one.
            val resolved = presetResolver.resolveActivation(assignments[i].name.name, activeDefaults)
            if (resolved is PresetResolution.Found) {
                (targets ?: LinkedHashSet<ExtensibleScope>().also { targets = it }) += resolved.target
            }
        }
        return targets ?: emptySet()
    }
    // endregion

    // region Rule-path chain
    /**
     * The [evaluateRecordBody] of [block], inside a frame of the rule-path chain
     * (`docs/specs/composable-defaults-spec.md` §7.2). The frame depends on the kind of the body:
     *
     * - The first body of the chain starts it at its scope. It is the top-level body, or the body where a preset layer
     *   sets [hasDefaults] (see [chain]).
     * - A container element starts a new chain, which only a rule headed by its type reaches (§7.2). This function
     *   finds it by [elementOwnerDepth].
     * - Any other body is a step, whose name is the last name of [ownerPath]. It is `(dep, Dep)` for a record property,
     *   `(u, R)` for the selected branch of a union, and `(e1, E1)` for an activation.
     *
     * It reads the step name from [ownerPath], where each of the three descents already pushes it, and no caller
     * passes it. It pushes no frame when [hasDefaults] is not set, since nothing reads the chain then.
     */
    private fun evaluateRecord(
        block: Block,
        declaredProperties: List<ResolvedProperty>,
        ownerLabel: String,
        recordType: ResolvedType,
        only: Set<String>? = null,
    ): EffectiveRecord {
        if (!hasDefaults || recordType !is ExtensibleScope) {
            return evaluateRecordBody(block, declaredProperties, ownerLabel, recordType, only)
        }
        val stepName = if (chainSize == 0 || ownerPath.size <= elementOwnerDepth) null else ownerPath.lastOrNull()
        pushChainFrame(stepName, recordType)
        try {
            return evaluateRecordBody(block, declaredProperties, ownerLabel, recordType, only)
        } finally {
            popChainFrame()
        }
    }

    /**
     * Pushes the frame of a body onto [chain]. A null [stepName] starts a path at [scope], and any other is the step
     * `(stepName, scope)` from the enclosing body, whose cursors it advances; see [chain].
     */
    private fun pushChainFrame(stepName: String?, scope: ExtensibleScope) {
        val base = chainSize * CHAIN_STRIDE
        var frames = chain
        if (frames == null) {
            frames = arrayOfNulls(CHAIN_INITIAL)
            chain = frames
        } else if (base == frames.size) {
            frames = frames.copyOf(frames.size * 2)
            chain = frames
        }
        // A caller gives a step name only when an enclosing frame exists (see `evaluateRecord`).
        val enclosing = if (stepName == null) null else frames[base - CHAIN_STRIDE + CHAIN_CURSORS]
        frames[base + CHAIN_STEP] = stepName
        frames[base + CHAIN_SCOPE] = scope
        frames[base + CHAIN_CURSORS] = cursorsFor(stepName, scope, enclosing)
        chainSize++
    }

    /** The farthest live cursor of a frame, whose cells are complete; see [PathNode.cells]. */
    private fun farthest(frame: Any?): PathNode? = when (frame) {
        null -> null
        is PathNode -> frame
        else -> {
            // A cursor slot that holds neither `null` nor a `PathNode` holds the `ArrayList<PathNode>` of `cursorsFor`.
            @Suppress("UNCHECKED_CAST")
            (frame as ArrayList<PathNode>)[0]
        }
    }

    private fun popChainFrame() {
        chainSize--
        // This function clears the slots so that a popped cursor does not keep its `PathNode` subtree reachable for the
        // rest of the evaluation.
        val frames = chain!!
        val base = chainSize * CHAIN_STRIDE
        frames[base + CHAIN_STEP] = null
        frames[base + CHAIN_SCOPE] = null
        frames[base + CHAIN_CURSORS] = null
    }

    /**
     * The live cursors of the innermost frame. The evaluator calls it only with [hasDefaults] set and an
     * [ExtensibleScope] body, the condition under which [evaluateRecord] pushes a frame.
     */
    private fun currentCursors(): Any? = chain!![(chainSize - 1) * CHAIN_STRIDE + CHAIN_CURSORS]

    /**
     * The live cursors of a body that the step `(stepName, scope)` enters from the cursors [enclosing]. They are the
     * child at that step of each enclosing cursor, farthest head first, then the root of [scope] in [activeDefaults],
     * the nearest head. A body with a null [stepName] has only that root. The result is null when no cursor lives, as
     * for a body that no rule names.
     */
    private fun cursorsFor(stepName: String?, scope: ExtensibleScope, enclosing: Any?): Any? {
        val own = activeDefaults.root(scope)
        if (stepName == null) return own
        var single: PathNode? = null
        var many: ArrayList<PathNode>? = null
        if (enclosing is PathNode) {
            single = enclosing.child(stepName, scope)
        } else if (enclosing != null) {
            // A cursor slot that holds neither `null` nor a `PathNode` holds the `ArrayList<PathNode>` of `cursorsFor`.
            @Suppress("UNCHECKED_CAST")
            val list = enclosing as ArrayList<PathNode>
            for (i in list.indices) {
                val child = list[i].child(stepName, scope) ?: continue
                when {
                    many != null -> many.add(child)
                    single == null -> single = child
                    else -> many = ArrayList<PathNode>(list.size + 1).also { it.add(single); it.add(child) }
                }
            }
        }
        if (own == null) return many ?: single
        return when {
            many != null -> many.also { it.add(own) }
            single == null -> own
            else -> ArrayList<PathNode>(2).also { it.add(single); it.add(own) }
        }
    }

    /** The cells that reach the current body, those of its farthest live cursor, by reference; see [PathNode.cells]. */
    private fun currentScopeDefaults(): Map<String, DefaultsCell> =
        farthest(currentCursors())?.cells ?: emptyMap()
    // endregion

    // region Record body
    private fun evaluateRecordBody(
        block: Block,
        declaredProperties: List<ResolvedProperty>,
        ownerLabel: String,
        recordType: ResolvedType,
        only: Set<String>?,
    ): EffectiveRecord {
        val assignments = block.properties

        // This function looks up the assignments by name for each declared property, for each applicable extension and
        // for the duplicate check; see `firstIndexOf`.
        val byName: Map<String, Int>? =
            if (assignments.size > LINEAR_SCAN_MAX) {
                HashMap<String, Int>(assignments.size).apply {
                    for (i in assignments.indices) getOrPut(assignments[i].name.name) { i }
                }
            } else {
                null
            }

        val applicableExts: List<ResolvedExtension>
        val scopeDefaults: Map<String, DefaultsCell>
        if (recordType is ExtensibleScope) {
            applicableExts = registry.extensionsFor(recordType)
            scopeDefaults = if (hasDefaults) currentScopeDefaults() else emptyMap()
        } else {
            applicableExts = emptyList()
            scopeDefaults = emptyMap()
        }

        // This function finds an unknown name by exclusion. The passes over the declared properties and the applicable
        // extensions mark each assignment they consume. A first assignment of a name that stays unmarked is unknown. It
        // builds no set of the acceptable names.
        //
        // Deliberate: the marks of a record of at most `LINEAR_SCAN_MAX` assignments are the bits of a `Long`, which
        // allocates nothing. A wider record already allocates its index, and gets a `LongArray` beside it.
        var consumedMask = 0L
        val consumedBig = if (byName != null) LongArray((assignments.size + 63) ushr 6) else null

        val effective = ArrayList<EffectiveProperty>(declaredProperties.size)
        for (di in declaredProperties.indices) {
            val rp = declaredProperties[di]
            // The first settings pass skips a declared property outside `only`; see
            // `Evaluator.evaluateSelectingNested`. Its assignment stays unmarked, and the scan of unknown names below
            // does not report it, since its name is not in `only` either.
            if (only != null && rp.name !in only) continue
            val cell: DefaultsCell? = if (hasDefaults) scopeDefaults[rp.name] else null
            val idx = firstIndexOf(assignments, byName, rp.name)

            // A container-typed property takes the cascade of `docs/specs/composable-defaults-spec.md` §2, when a cell
            // or an op record of the configuration gives it something to compose. Otherwise it takes the fast path
            // below. The test of its type is the only cost of this branch to any other property.
            val rpType = rp.type
            if (rpType is ResolvedList || rpType is ResolvedMap) {
                if (idx >= 0) {
                    if (consumedBig != null) consumedBig[idx ushr 6] = consumedBig[idx ushr 6] or (1L shl idx)
                    else consumedMask = consumedMask or (1L shl idx)
                }
                val configAssignment = if (idx >= 0) assignments[idx] else null
                val opRecord = configAssignment?.value as? AnonymousBlock
                // A `[default]` or `[String: default]` slot is a quotation of rules
                // (`docs/specs/defaults-as-typed-data.md` §3.2, `docs/specs/presets-spec.md` §2). The op algebra has no
                // meaning over a rule, so an op record on a slot is an error. The test runs only when an op record for
                // a container is written in the configuration.
                //
                // Deliberate: a fold would build a composed list of rules, which `CompositionRendering` cannot render,
                // and whose rules the extraction of rules does not read.
                if (opRecord != null && rpType.containsDefaultRule()) {
                    val shape = if (rpType is ResolvedList) "list" else "map"
                    errors += EvalError(
                        loc = opRecord.loc,
                        endLoc = opRecord.endLoc,
                        documentName = CONFIG_DOCUMENT_NAME,
                        message = "'${rp.name}' is a rule $shape and has no composition ops; write the rules directly",
                    )
                    continue
                }
                val configIsOpRecord = opRecord != null
                if (cell == null && !configIsOpRecord) {
                    if (configAssignment != null) {
                        val validated = evaluateValue(configAssignment.value, rp.type)
                        if (validated != null) {
                            effective += EffectiveProperty(
                                name = rp.name,
                                type = rp.type,
                                value = validated,
                                provenance = Provenance.Config,
                                nameLoc = configAssignment.name.loc,
                                nameEndLoc = configAssignment.name.endLoc,
                            )
                        }
                    } else if (rp.optional) {
                        // An absent optional property has no entry in the effective tree.
                    } else {
                        errors += EvalError(
                            loc = block.loc,
                            endLoc = block.endLoc,
                            documentName = CONFIG_DOCUMENT_NAME,
                            message = "missing required property '${rp.name}' on '$ownerLabel'",
                            code = DiagnosticCodes.C_MISSING_PROPERTY,
                            data = DiagnosticData.MissingProperty(rp.name, ownerLabel),
                        )
                    }
                } else {
                    // This branch folds every contribution point (`docs/specs/composable-defaults-spec.md` §5 and §6).
                    // The node choice of §8 projects the result.
                    val property = if (rpType is ResolvedList) {
                        projectListProperty(rp, rpType, cell as ListComposedCell?, configAssignment, ownerLabel, block)
                    } else {
                        projectMapProperty(rp, rpType as ResolvedMap, cell as MapComposedCell?, configAssignment, ownerLabel, block)
                    }
                    property?.let { effective += it }
                }
                continue
            }

            if (idx >= 0) {
                if (consumedBig != null) consumedBig[idx ushr 6] = consumedBig[idx ushr 6] or (1L shl idx)
                else consumedMask = consumedMask or (1L shl idx)
                val configAssignment = assignments[idx]
                val validated = underPathSegment(rp.name) { evaluateValue(configAssignment.value, rp.type) }
                if (validated != null) {
                    effective += EffectiveProperty(
                        name = rp.name,
                        type = rp.type,
                        value = validated,
                        provenance = Provenance.Config,
                        nameLoc = configAssignment.name.loc,
                        nameEndLoc = configAssignment.name.endLoc,
                    )
                }
            } else if (cell is ResolvedDefault) {
                // The default of a rule, which takes precedence over the schema default and which the configuration
                // overrides. Its value comes from one evaluation against the declared type of the property in the
                // target scope. This branch places it as it is (`docs/specs/defaults-as-typed-data.md` §0). Its
                // provenance names the scope and the range of the rule, and the preset when a preset layer won the cell
                // (`docs/specs/presets-spec.md` §7).
                val provenance = defaultsProvenance(cell.source, cell.documentName, cell.loc, cell.endLoc, cell.layer, cell.preset)
                effective += EffectiveProperty(
                    name = rp.name,
                    type = rp.type,
                    value = cell.value,
                    provenance = provenance,
                    nameLoc = -1,
                    nameEndLoc = -1,
                )
            } else if (cell is RecordPresenceCell && !selecting && recordPresenceMaterializes(rp.type) && rp.type !in defaultDescentPath) {
                // A record property that a default materializes (`docs/specs/composable-defaults-spec.md` §7.2). The
                // property carries the provenance of the presence cell, and each leaf its own. A self-referential
                // record type, the first settings pass and a type on `defaultDescentPath` fall through to the tail
                // below.
                val recordType = rp.type as ResolvedRecord
                effective += EffectiveProperty(
                    name = rp.name,
                    type = rp.type,
                    value = underPathSegment(rp.name) { descendDefaultRecord(recordType, recordType.qname.last, block.loc, block.endLoc) },
                    provenance = defaultsProvenance(cell.source, cell.documentName, cell.loc, cell.endLoc, cell.layer, cell.preset),
                    nameLoc = -1,
                    nameEndLoc = -1,
                )
            } else if (cell is UnionCell && !selecting && unionCanMaterialize(cell)) {
                // A union property whose branch a default selects (`docs/specs/composable-defaults-spec.md` §7). The
                // property carries the provenance of the branch cell, with the preset when a preset layer won it
                // (`docs/specs/presets-spec.md` §7).
                val prov = defaultsProvenance(cell.source, cell.documentName, cell.loc, cell.endLoc, cell.layer, cell.preset)
                val scalar = cell.scalarValue
                val value = if (scalar != null) scalar else {
                    val branchRecord = cell.branch as ResolvedRecord
                    underPathSegment(rp.name) { descendDefaultRecord(branchRecord, branchRecord.qname.last, block.loc, block.endLoc) }
                }
                effective += EffectiveProperty(rp.name, rp.type, value, prov, nameLoc = -1, nameEndLoc = -1)
            } else if (cell is PoisonedCell) {
                // A poisoned cell is an error where the evaluator would use its default
                // (`docs/specs/composable-defaults-spec.md` §2). This branch tests it before optionality, so that an
                // optional property does not dissolve it. The configuration dissolves it in the branch above, and a
                // higher layer at the build of the environment. Its W-class warning comes from the build of the
                // environment.
                errors += EvalError(
                    loc = block.loc,
                    endLoc = block.endLoc,
                    documentName = CONFIG_DOCUMENT_NAME,
                    message = "conflicting defaults for property '${rp.name}' on '$ownerLabel': " +
                        cell.contributors.joinToString(" and ") { it.label } +
                        " ${cell.detail}; set it explicitly to resolve the conflict",
                    code = DiagnosticCodes.C_DEFAULT_CONFLICT,
                    related = relatedLocations(cell.contributors),
                    // `docs/specs/composable-defaults-spec.md` §14 specifies the data of the conflict. With its
                    // path, the effective view places the property that the tree leaves out
                    // (`docs/specs/effective-view.md` §3.6). The detail of a scalar cell holds parentheses, which the
                    // data does not; see `DiagnosticData.ConflictingDefaults.detail`.
                    data = DiagnosticData.ConflictingDefaults(
                        rp.name,
                        cell.contributors.mapNotNull { it.valueLiteral }.distinct(),
                        path = pathTo(rp.name),
                        contributors = cell.contributors,
                        detail = cell.detail.removeSurrounding("(", ")"),
                    ),
                )
            } else if (rp.default != null) {
                val defaultValue = literalToEffectiveValue(rp.default, rp.type)
                effective += EffectiveProperty(
                    name = rp.name,
                    type = rp.type,
                    value = defaultValue,
                    provenance = Provenance.SchemaDefault,
                    nameLoc = -1,
                    nameEndLoc = -1,
                )
            } else if (rp.optional) {
                // An absent optional property has no entry in the effective tree.
            } else {
                errors += EvalError(
                    loc = block.loc,
                    endLoc = block.endLoc,
                    documentName = CONFIG_DOCUMENT_NAME,
                    message = "missing required property '${rp.name}' on '$ownerLabel'",
                    code = DiagnosticCodes.C_MISSING_PROPERTY,
                    data = DiagnosticData.MissingProperty(rp.name, ownerLabel),
                )
            }
        }

        // The extensions that a written block or a default activates come first, in registry order. Those that a
        // preset invocation activates follow; see `docs/specs/extension-targets.md` §3.7.
        val activeExtensions = ArrayList<EffectiveExtension>()
        // The preset that activated each block name, which the error of a double activation below names
        // (`docs/specs/presets-spec.md` §6.2). The first activation by a preset allocates it.
        var presetActivations: HashMap<String, String>? = null
        // The live cursors of this body; see `chain`. When `activateExtension` descends into an activation body, the
        // same walk reads its cells, so this function passes no cells to the activation.
        val cursors: Any? =
            if (hasDefaults && recordType is ExtensibleScope) currentCursors() else null
        val presetActivatedExtTargets: Set<ExtensibleScope> =
            if (presetResolver !== NoPresets && hasDefaults && !selecting && cursors != null) {
                presetActivatedExtensionTargets(assignments, consumedMask, consumedBig)
            } else {
                emptySet()
            }
        for (ei in applicableExts.indices) {
            val ext = applicableExts[ei]
            val idx = firstIndexOf(assignments, byName, ext.blockName)
            // The rules that activate this extension, which the effective view shows as the provenance of the
            // activation (`docs/specs/effective-view.md` §3.2). The list is empty when only the configuration activates
            // it.
            val extActivationOrigins = activationOriginsAt(cursors, ext)
            if (idx >= 0) {
                if (consumedBig != null) consumedBig[idx ushr 6] = consumedBig[idx ushr 6] or (1L shl idx)
                else consumedMask = consumedMask or (1L shl idx)
                // An activation by the block name where a preset is applied keeps the preset applied, so the evaluator
                // warns, with the preset to write (`docs/specs/presets-spec.md` §6.4).
                if (presetResolver !== NoPresets) {
                    val applied = presetsAppliedAt(ext.blockName, ext)
                    if (applied.isNotEmpty()) {
                        val nameTok = assignments[idx].name
                        respecifiedWarning(ext.blockName, mostSpecificApplied(applied), applied, nameTok.loc, nameTok.endLoc)
                    }
                }
                val activated = activateExtension(assignments[idx], ext, extActivationOrigins) ?: continue
                activeExtensions += activated
            } else if (hasDefaults && !selecting && ext !in defaultDescentPath && extActivationOrigins.isNotEmpty() &&
                ext !in presetActivatedExtTargets
            ) {
                // A default activates the extension that is not written in the configuration
                // (`docs/specs/composable-defaults-spec.md` §7). A rule that reaches this body names the step of the
                // activation. Activation is a union of the mentions on the paths of the rules (§7.2). A rule headed by
                // the extension does not activate it, since its leaves reach only an active extension. This branch
                // evaluates an empty block in the activation body, whose cells the chain walk reads.
                // `defaultDescentPath` breaks a cycle of activations. A preset that the scan below invokes for the same
                // extension activates it in place of this branch; see `presetActivatedExtensionTargets`.
                activeExtensions += activateDefaultExtension(ext, block.loc, block.endLoc, extActivationOrigins)
            }
        }

        // The duplicate and the unknown names, in one scan after the two passes above have marked the assignments they
        // consume. A first assignment of a name that stays unmarked is unknown. A later one is a duplicate, which this
        // scan reports once for each name, at the second assignment. `EvalErrorFormatter` sorts the errors by position,
        // so the order in which this scan finds them does not matter.
        var dupReported: HashSet<String>? = null
        for (i in assignments.indices) {
            val a = assignments[i]
            val name = a.name.name
            if (firstIndexOf(assignments, byName, name) == i) {
                val unconsumed =
                    if (consumedBig != null) consumedBig[i ushr 6] and (1L shl i) == 0L
                    else consumedMask and (1L shl i) == 0L
                // In the first settings pass, this scan does not report an unknown name outside `only`; see
                // `Evaluator.evaluateSelectingNested`.
                if (unconsumed && (only == null || name in only)) {
                    // An unknown name can invoke an extension-headed preset (`docs/specs/presets-spec.md` §6.2). The
                    // scan reads the table only after the schema names, as at the top level (§6.1). A scope that is not
                    // extensible has no activation, and reads no table.
                    val activation = if (recordType is ExtensibleScope) presetResolver.resolveActivation(name, activeDefaults) else null
                    when (activation) {
                        null -> {
                            val unavailable = presetUnavailableError(name, a.name.loc, a.name.endLoc)
                            if (unavailable != null) {
                                errors += unavailable
                                continue
                            }
                            val presetCandidates = activationPresetCandidates(applicableExts)
                            val suggestions = registry.unknownPropertySuggestions(name, recordType, presetCandidates)
                            errors += EvalError(
                                loc = a.name.loc,
                                endLoc = a.name.endLoc,
                                documentName = CONFIG_DOCUMENT_NAME,
                                message = registry.unknownPropertyMessage(name, recordType, presetCandidates),
                                code = if (suggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
                                data = if (suggestions.isNotEmpty()) DiagnosticData.Suggestions(suggestions) else null,
                            )
                        }
                        is PresetResolution.Poisoned -> {
                            errors += presetPoisonedError(name, activation.contributors, activation.detail, a.name.loc, a.name.endLoc)
                        }
                        is PresetResolution.WrongKind -> {
                            errors += presetPositionMismatchError(
                                name, activation.kindLabel, activation.scopeName,
                                "an extension activation", a.name.loc, a.name.endLoc,
                            )
                        }
                        is PresetResolution.Found -> {
                            val ext = activation.target as ResolvedExtension
                            if (ext !in applicableExts) {
                                // The message names the extension, then gives the reason a written block name gets
                                // (`docs/specs/presets-spec.md` §6.2), in the form of the double-activation message
                                // below.
                                val reason = (recordType as? ExtensibleScope)?.let { registry.applicabilityFailure(ext, it) }
                                    ?: "is not applicable here"
                                errors += EvalError(
                                    loc = a.name.loc,
                                    endLoc = a.name.endLoc,
                                    documentName = CONFIG_DOCUMENT_NAME,
                                    message = "preset '${activation.presetName}' activates extension '${ext.qname.last}', which $reason",
                                )
                            } else if (activeExtensions.any { it.blockName == ext.blockName }) {
                                // A body activates an extension at most once (`docs/specs/presets-spec.md` §6.2). The
                                // loop above, which runs first, consumes the written block name. This arm reports
                                // the error at the invocation whatever the order in the text, so its words make no
                                // claim of order.
                                val by = presetActivations?.get(ext.blockName)
                                errors += EvalError(
                                    loc = a.name.loc,
                                    endLoc = a.name.endLoc,
                                    documentName = CONFIG_DOCUMENT_NAME,
                                    message = "preset '${activation.presetName}' activates extension '${ext.blockName}', " +
                                        if (by != null) "which is already activated by preset '$by'"
                                        else "which is already activated directly",
                                )
                            } else {
                                // The invocation is the activation (`docs/specs/presets-spec.md` §6.2). It takes the
                                // path of a written activation, with the layer of the preset active in the activation
                                // body only (§6.4). The evaluator reads the ambient activation origins before
                                // `withPresetLayer` puts the layer in place, so that a rule that activates `ext` here,
                                // such as an enclosing bundle, stays an origin. A preset applied here already composes
                                // (`composeIfApplied`).
                                val ambientOrigins = activationOriginsAt(cursors, ext)
                                val layer = composeIfApplied(activation, ext.blockName, ext, a.name.loc, a.name.endLoc)
                                val activated = withPresetLayer(layer) {
                                    activateExtension(a, ext, ambientOrigins)
                                }
                                if (activated != null) {
                                    activeExtensions += activated
                                    (presetActivations ?: HashMap<String, String>().also { presetActivations = it })[ext.blockName] =
                                        activation.presetName
                                }
                            }
                        }
                    }
                }
            } else {
                val reported = dupReported ?: HashSet<String>().also { dupReported = it }
                if (reported.add(name)) {
                    errors += EvalError(
                        loc = a.name.loc,
                        endLoc = a.name.endLoc,
                        documentName = CONFIG_DOCUMENT_NAME,
                        message = duplicateNameMessage(name, applicableExts, recordType),
                    )
                }
            }
        }

        // See `EffectiveRecord.nameLoc`.
        val nameSegment = (block as? NamedBlock)?.soleName?.last
        return EffectiveRecord(
            properties = effective,
            activeExtensions = activeExtensions,
            type = recordType,
            nameLoc = nameSegment?.loc ?: -1,
            nameEndLoc = nameSegment?.endLoc ?: -1,
            loc = block.loc,
            endLoc = block.endLoc,
        )
    }
    // endregion

    // region Container-property cascade
    // See `docs/specs/composable-defaults-spec.md` §2, §5, §6 and §8. The projection of the descriptors into nodes is
    // in `ContainerProjection.kt`, whose functions take no evaluator.

    private fun toCompositionOrigin(origin: ContainerOrigin): CompositionOrigin.Contribution =
        CompositionOrigin.Contribution(origin.documentName, origin.layer, origin.rank, origin.scope, origin.loc, origin.endLoc, origin.preset)

    /**
     * The provenance of a value that the evaluator places from a defaults cell (`docs/specs/presets-spec.md` §7).
     * [preset] names the preset whose layer won the cell, and is null when no preset layer won it. The merge of a
     * preset layer sets it.
     */
    private fun defaultsProvenance(source: ScopeKey, documentName: String, loc: Int, endLoc: Int, layer: String, preset: String?): Provenance =
        preset?.let { name -> Provenance.Preset(name, source, documentName, loc, endLoc, layer) }
            ?: Provenance.UserDefault(source, documentName, loc, endLoc, layer)

    /**
     * The provenance of a container cell whose projection is a plain node, from the lone `seed` of a rule, with no
     * configuration (`docs/specs/composable-defaults-spec.md` §8). It has the form of the provenance of a scalar
     * default, the [ScopeKey] of the rule included. A plain container then reads as a scalar default does.
     */
    private fun plainDefaultProvenance(origin: ContainerOrigin): Provenance =
        defaultsProvenance(origin.scope, origin.documentName, origin.loc, origin.endLoc, origin.layer, origin.preset)

    private fun containerProperty(
        rp: ResolvedProperty,
        value: EffectiveValue,
        provenance: Provenance,
        configAssignment: PropertyAssignment?,
    ): EffectiveProperty = EffectiveProperty(
        name = rp.name,
        type = rp.type,
        value = value,
        provenance = provenance,
        nameLoc = configAssignment?.name?.loc ?: -1,
        nameEndLoc = configAssignment?.name?.endLoc ?: -1,
    )

    /**
     * Whether the map at [path] in [fold], the fold with the configuration, has an order conflict
     * ([MapFoldResult.orderConflict]). The map of an empty [path] is [fold]. A path whose key the configuration dropped
     * reaches no map, and gives false.
     */
    private fun orderConflictSurvives(fold: MapFoldResult, path: List<PoisonPathStep>): Boolean {
        var map = fold
        for (step in path) {
            val key = (step as? PoisonPathStep.Key)?.key ?: return false
            val nested = map.entries.firstOrNull { valueKey(it.key) == valueKey(key) }?.value as? MapValueFold.MapValue ?: return false
            map = nested.fold
        }
        return map.orderConflict != null
    }

    /**
     * Reports the order conflict [poison] of the map property [propName] as an error of this instance
     * (`docs/specs/map-ordering-spec.md` §1). The message is that of [renderMapOrderConflict], with the resolution that
     * the error of §2 gives.
     */
    private fun containerOrderPoisonError(propName: String, ownerLabel: String, poison: MapOrderPoison, block: Block) {
        errors += EvalError(
            loc = block.loc,
            endLoc = block.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = renderMapOrderConflict(propName, poison) +
                ".\nRemove the conflicting order in one plugin, or pin the order in a higher layer (e.g. a settings 'sort [...]')",
            code = DiagnosticCodes.C_COMPOSE_ORDER_CONFLICT,
            related = relatedLocations(poison.cycle.map { it.contributor }.distinct()),
        )
    }

    /**
     * Reports a poisoned container cell that this instance reaches as an error, whatever its optionality
     * (`docs/specs/composable-defaults-spec.md` §2). The message has the form of the error of a scalar [PoisonedCell]
     * in [evaluateRecordBody].
     *
     * TODO: Give a poisoned container cell advice that resolves it. Today the message ends with "set it explicitly to
     * resolve the conflict", as for a scalar cell. But a value of the configuration that is not a `reset` dissolves no
     * container poison (`docs/specs/composable-defaults-spec.md` §5.4). A comparable reset above a restrict, or two
     * comparable restricts, gets that advice too, though only a `reset` of the configuration floors such a pair.
     */
    private fun containerPoisonError(propName: String, ownerLabel: String, poison: ContainerPoison, block: Block) {
        errors += EvalError(
            loc = block.loc,
            endLoc = block.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "conflicting defaults for property '$propName' on '$ownerLabel': " +
                poison.contributors.joinToString(" and ") { it.label } +
                " (${poison.detail}); set it explicitly to resolve the conflict",
            code = DiagnosticCodes.C_DEFAULT_CONFLICT,
            related = relatedLocations(poison.contributors),
            // The candidates are the literals of the contributors that write only a seed, the only ones with a
            // `valueLiteral` (see `PoisonContributor`). The data describes the property that the tree leaves out
            // (`docs/specs/composable-defaults-spec.md` §14). The scalar site in `evaluateRecordBody` does the same.
            data = DiagnosticData.ConflictingDefaults(
                propName,
                poison.contributors.mapNotNull { it.valueLiteral }.distinct(),
                escapes = poison.escapes,
                path = pathTo(propName),
                contributors = poison.contributors,
                detail = poison.detail,
            ),
        )
    }

    /**
     * The per-(key, leaf) poisons of [leafPoisons] that the configuration does not dissolve
     * (`docs/specs/composable-defaults-spec.md` §6.4). The caller places a poison node, and reports an error, for
     * each. The configuration is above every rule. It dissolves the poison of a [MapValueFold.ScalarValue] leaf when
     * [fold] takes the leaf from the configuration. It dissolves the poison of any other value when an entry is written
     * in it at the key ([configTouchedKeys]). The result leaves out a poison whose path [fold] no longer reaches,
     * floored or removed.
     */
    private fun survivingLeafPoisons(
        fold: MapFoldResult,
        leafPoisons: List<LeafPoison>,
        origins: List<CompositionOrigin>,
        configTouchedKeys: Set<Any>,
    ): List<LeafPoison> = leafPoisons.filter { lp ->
        when (val terminal = foldValueAt(fold, lp.path) ?: return@filter false) {
            is MapValueFold.ScalarValue -> origins.getOrNull(terminal.originIndex) != CompositionOrigin.Config
            // TODO: Keep the poison of a list or map value that the entry of the configuration at its key does not
            // resolve. A container leaf has no witness escape (`docs/specs/composable-defaults-spec.md` §6.4). Today
            // any entry at the key dissolves it. An `append` clash in a nested list then projects in the order of the
            // tiebreak, with no error. So does a `seed` clash, which projects the last seed of the tiebreak.
            else -> valueKey((lp.path.first() as PoisonPathStep.Key).key) !in configTouchedKeys
        }
    }

    /**
     * The value cell at the end of [path] in [fold], or null when [fold] floors or removes it. The descriptor of the
     * configuration is part of [fold].
     */
    private fun foldValueAt(fold: MapFoldResult, path: List<PoisonPathStep>): MapValueFold? {
        val head = path.first() as PoisonPathStep.Key
        var current: MapValueFold = fold.entries.firstOrNull { valueKey(it.key) == valueKey(head.key) }?.value ?: return null
        for (step in path.drop(1)) {
            current = when (step) {
                is PoisonPathStep.Leaf -> (current as? MapValueFold.RecordMerge)?.leaves?.firstOrNull { it.first == step.name }?.second
                is PoisonPathStep.Key -> (current as? MapValueFold.MapValue)?.fold?.entries?.firstOrNull { valueKey(it.key) == valueKey(step.key) }?.value
            } ?: return null
        }
        return current
    }

    /**
     * Reports every poison node of [value], at any depth, as an error of this instance
     * (`docs/specs/composable-defaults-spec.md` §6.4). The error names the poisoned leaf by its path
     * (` key "<k>" leaf '<name>'`), as the error of a scalar poison names its property. It reports a poison that the
     * composition computed and one that a nested fold of this module found in the same form. For one conflict, the two
     * can differ in the contributors, the detail and the advice. When the key is written in the configuration, the
     * nested fold also names a contributor that only seeds the container.
     *
     * [containsPoison] builds no path, and the walk that builds the paths runs only when it finds a poison.
     *
     * It locates the error at [block], the enclosing instance, and never at the node. A nested poison node carries
     * `-1`, since a merged record leaf has no written range.
     */
    private fun emitMaterializedPoisons(propName: String, ownerLabel: String, value: EffectiveValue, block: Block) {
        if (!containsPoison(value)) return
        collectPoisons(value, ArrayList()) { path, contributors, detail, kind, escapes ->
            errors += EvalError(
                loc = block.loc,
                endLoc = block.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "conflicting defaults for property '$propName'${renderPoisonPath(path)} on '$ownerLabel': " +
                    contributors.joinToString(" and ") { it.label } +
                    " ($detail)" + poisonAdvice(kind),
                code = DiagnosticCodes.C_DEFAULT_CONFLICT_LEAF,
                related = relatedLocations(contributors),
                // TODO: Give the error of a per-(key, leaf) conflict the literals of its contributors as candidates,
                // with the path of the leaf that each sets. Today it carries none, since a candidate of
                // `DiagnosticData.ConflictingDefaults` sets the value of the whole property.
                data = DiagnosticData.ConflictingDefaults(propName, emptyList(), escapes = escapes),
            )
        }
    }

    /**
     * The closing advice of the error of a materialized poison, which the top-level error of the same conflict gives
     * too ([PoisonKind]). A restrict collision gets none, for the reason that [containerRestrictCollisionError] gives.
     *
     * TODO: Give a window inversion and a comparable restrict collision of a leaf no advice to set the value. Today
     * both advise "set it explicitly to resolve the conflict", as [containerWindowInversionError] does. But nothing
     * written in the configuration resolves a window inversion at the top level, and only a `reset` clears a leaf
     * restrict collision (`docs/specs/composable-defaults-spec.md` §5.4).
     */
    private fun poisonAdvice(kind: PoisonKind): String = when (kind) {
        PoisonKind.StructuralRestrictCollision -> ""
        PoisonKind.Precomputed, PoisonKind.StructuralWindowInversion -> "; set it explicitly to resolve the conflict"
    }

    private fun containsPoison(value: EffectiveValue): Boolean = when (value) {
        is EffectivePoison -> true
        is EffectiveComposedMap -> value.entries.any {
            it is PoisonedMapEntry || (it is CleanMapEntry && containsPoison(it.value))
        }
        is EffectiveMap -> value.entries.any { containsPoison(it.value) }
        is EffectiveRecord -> value.properties.any { containsPoison(it.value) }
        else -> false
    }

    /**
     * Calls [emit] for every poison node of [value], with the path that locates it. Its steps are those of the path of
     * a [LeafPoison] that the composition builds, so that a computed poison renders the same path. [path] is a buffer,
     * which it copies at each poison.
     *
     * It does not walk the elements of a composed list. An element takes its value from a contribution, so no function
     * of `ContainerProjection.kt` places a poison there. [PoisonPathStep] has no step for an index either.
     */
    private fun collectPoisons(
        value: EffectiveValue,
        path: ArrayList<PoisonPathStep>,
        emit: (List<PoisonPathStep>, List<PoisonContributor>, String, PoisonKind, List<String>) -> Unit,
    ) {
        when (value) {
            is EffectivePoison -> emit(ArrayList(path), value.contributors, value.detail, value.kind, value.escapes)
            is EffectiveComposedMap -> for (entry in value.entries) {
                path.add(PoisonPathStep.Key(entry.key))
                when (entry) {
                    is PoisonedMapEntry -> emit(ArrayList(path), entry.contributors, entry.detail, entry.kind, entry.escapes)
                    is CleanMapEntry -> collectPoisons(entry.value, path, emit)
                }
                path.removeAt(path.size - 1)
            }
            is EffectiveMap -> for (entry in value.entries) {
                path.add(PoisonPathStep.Key(entry.key))
                collectPoisons(entry.value, path, emit)
                path.removeAt(path.size - 1)
            }
            is EffectiveRecord -> for (prop in value.properties) {
                path.add(PoisonPathStep.Leaf(prop.name))
                collectPoisons(prop.value, path, emit)
                path.removeAt(path.size - 1)
            }
            else -> Unit
        }
    }

    /**
     * Reports a window inversion, a `reset` that reaches a `restrict`, that the fold of this module finds in a cell
     * with no [ContainerPoison]. The composition poisons an inversion among the rules of a cell it builds. In such a
     * cell, the inversion that this function reports comes from the configuration's descriptor, such as a `reset` above
     * a rule's `restrict`. The fold finds the inversion by the positions of the two ops, whatever their payloads.
     *
     * TODO: End the message with only the structural resolutions (`docs/specs/composable-defaults-spec.md` §5.4).
     * Today it ends with "set it explicitly to resolve the conflict", which nothing written in the configuration does.
     */
    private fun containerWindowInversionError(propName: String, ownerLabel: String, block: Block) {
        errors += EvalError(
            loc = block.loc,
            endLoc = block.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "conflicting defaults for property '$propName' on '$ownerLabel': a reset sits above a " +
                "restrict — the floor discards the lock, the lock forbids the floor; set it explicitly to " +
                "resolve the conflict",
            code = DiagnosticCodes.C_COMPOSE_WINDOW_INVERSION,
        )
    }

    /**
     * Reports at the configuration a restrict collision of two comparable points
     * (`docs/specs/composable-defaults-spec.md` §5.4 and §6.4). A rule locks the property with a `restrict`, and a
     * `restrict` with another value is written in the configuration. The fold puts the configuration's descriptor above
     * every rule. Without this error, the lower lock, the rule's, would then take precedence with no diagnostic. The
     * composition does not report it, since the point of the configuration is not in the cell.
     *
     * Deliberate: the message does not end in "set it explicitly to resolve the conflict", as the errors of a poison
     * do. The configuration has already set the value, with the op that collides. The message names the two ways to
     * resolve the conflict.
     */
    private fun containerRestrictCollisionError(propName: String, ownerLabel: String, block: Block) {
        errors += EvalError(
            loc = block.loc,
            endLoc = block.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "conflicting defaults for property '$propName' on '$ownerLabel': a restrict sits above " +
                "another restrict with a different value — the lower lock forbids everything above it, the " +
                "higher lock asserts otherwise; drop one of the two restricts, or make their values agree",
            code = DiagnosticCodes.C_COMPOSE_RESTRICT_COLLISION,
        )
    }

    /**
     * Reports `W-COMPOSE-NONEMPTY-EMPTY-SEED` (`docs/specs/composable-defaults-spec.md` §4) when an empty list
     * literal is written in the configuration and the composed list is not empty. The empty literal is a `seed`, which
     * keeps the sticky ops of other levels.
     */
    private fun emitEmptySeedWarningForList(configAssignment: PropertyAssignment, value: EffectiveValue) {
        val configValue = configAssignment.value
        if (configValue !is ListValue || configValue.elements.isNotEmpty()) return
        val composed = value as? EffectiveComposedList ?: return
        if (composed.elements.isEmpty()) return
        warnings += EvalWarning(
            loc = configValue.loc,
            endLoc = configValue.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "'[]' sets an empty seed but ${composed.elements.size} contributed element(s) remain — " +
                "write '{ reset [] }' to empty the value (${DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED})",
            code = DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED,
        )
    }

    private fun emitEmptySeedWarningForMap(configAssignment: PropertyAssignment, value: EffectiveValue) {
        val configValue = configAssignment.value
        if (configValue !is MapValue || configValue.entries.isNotEmpty()) return
        val composed = value as? EffectiveComposedMap ?: return
        if (composed.entries.isEmpty()) return
        warnings += EvalWarning(
            loc = configValue.loc,
            endLoc = configValue.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "'[:]' sets an empty seed but ${composed.entries.size} contributed element(s) remain — " +
                "write '{ reset [:] }' to empty the value (${DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED})",
            code = DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED,
        )
    }

    /**
     * The [ListDescriptor] of a list written in the configuration, marked [ListDescriptor.isConfigDescriptor], or null
     * after an error. A bare literal is a `seed` (`docs/specs/composable-defaults-spec.md` §0).
     * [parseListOpRecord] checks an op record, as it checks the op record of a rule body.
     */
    private fun extractConfigListDescriptor(value: Value, expected: ResolvedList): ListDescriptor? {
        if (value is AnonymousBlock) {
            val parsed = parseListOpRecord(value, expected) ?: return null
            return ListDescriptor(parsed.seed, parsed.seedElements, parsed.prepend, parsed.append, parsed.remove, isConfigDescriptor = true)
        }
        if (value !is ListValue) {
            typeMismatch(value, renderTypeName(expected))
            return null
        }
        return ListDescriptor(seed = SeedOp.SEED, seedElements = evaluateListLiteralElements(value, expected), isConfigDescriptor = true)
    }

    /**
     * The [MapDescriptor] of a map written in the configuration, as [extractConfigListDescriptor] gives it for a
     * list.
     */
    private fun extractConfigMapDescriptor(value: Value, expected: ResolvedMap): MapDescriptor? {
        if (value is AnonymousBlock) {
            val parsed = parseMapOpRecord(value, expected) ?: return null
            return MapDescriptor(parsed.seed, parsed.seedEntries, parsed.put, parsed.removeKeys, parsed.sortKeys, isConfigDescriptor = true)
        }
        if (value !is MapValue) {
            typeMismatch(value, renderTypeName(expected))
            return null
        }
        return MapDescriptor(seed = SeedOp.SEED, seedEntries = evaluateMapLiteralEntries(value, expected), isConfigDescriptor = true)
    }

    /**
     * [value] with the mark of the `remove` op of the configuration when [wroteRemove], or [value] as it is otherwise.
     * The mark is [EffectiveComposedList.configWroteRemove] or [EffectiveComposedMap.configWroteRemove], with the range
     * of the last `remove`. A reader of the tree reads the outcome of the `remove` from it, with no search of the
     * configuration. [value] is then a composed list or map, since a descriptor with a `remove` is not a lone seed
     * ([xdl.eval.isLoneSeed]).
     */
    private fun withConfigRemoveOutcome(value: EffectiveValue, configAssignment: PropertyAssignment?, wroteRemove: Boolean): EffectiveValue {
        if (!wroteRemove) return value
        val opRecord = configAssignment?.value as? AnonymousBlock ?: return value
        val last = opRecord.properties.lastOrNull { it.name.name == "remove" } ?: return value
        return when (value) {
            is EffectiveComposedList -> value.copy(configWroteRemove = true, configRemoveLoc = last.loc, configRemoveEndLoc = last.endLoc)
            is EffectiveComposedMap -> value.copy(configWroteRemove = true, configRemoveLoc = last.loc, configRemoveEndLoc = last.endLoc)
            else -> value
        }
    }

    /**
     * The list property [rp], or null after an error. It folds the descriptors of [cell] and the descriptor of the
     * configuration, above them (`docs/specs/composable-defaults-spec.md` §2). The node choice of §8
     * projects the result. A poisoned [cell] is an error of the instance, unless a `reset` is written in the
     * configuration, which floors every point below it.
     */
    private fun projectListProperty(
        rp: ResolvedProperty,
        type: ResolvedList,
        cell: ListComposedCell?,
        configAssignment: PropertyAssignment?,
        ownerLabel: String,
        block: Block,
    ): EffectiveProperty? {
        val configDescriptor = configAssignment?.let { extractConfigListDescriptor(it.value, type) }
        if (configAssignment != null && configDescriptor == null) return null

        val cellPoison = cell?.cellPoison
        if (cellPoison != null) {
            if (configDescriptor?.seed != SeedOp.RESET) {
                containerPoisonError(rp.name, ownerLabel, cellPoison, block)
                return null
            }
            val built = buildListValue(listOf(configDescriptor), listOf(CompositionOrigin.Config), type, configAssignment.value.loc, configAssignment.value.endLoc)
                ?: error("a single descriptor can never structurally poison the fold")
            val value = withConfigRemoveOutcome(built, configAssignment, configDescriptor.remove.isNotEmpty())
            return containerProperty(rp, value, Provenance.Composed, configAssignment)
        }

        val cellDescriptors = cell?.descriptors ?: emptyList()
        val cellOrigins = cell?.origins?.map(::toCompositionOrigin) ?: emptyList()
        val descriptors = cellDescriptors + listOfNotNull(configDescriptor)
        val origins: List<CompositionOrigin> = cellOrigins + listOfNotNull(configDescriptor?.let { CompositionOrigin.Config })
        val hostLoc = configAssignment?.value?.loc ?: -1
        val hostEndLoc = configAssignment?.value?.endLoc ?: -1
        val reaches = containerReaches(cell?.reachableBelow, configDescriptor != null)
        val built = buildListValue(descriptors, origins, type, hostLoc, hostEndLoc, reaches)
        if (built == null) {
            // `buildListValue` returns null for both structural poisons. The fold runs again, on this error only, to
            // find which one it was. It takes the same `reaches`, which the window reads
            // (`docs/specs/composable-defaults-spec.md` §12.13), so that it agrees with the fold that failed.
            if (foldList(descriptors, reaches).restrictCollision) containerRestrictCollisionError(rp.name, ownerLabel, block)
            else containerWindowInversionError(rp.name, ownerLabel, block)
            return null
        }
        val value = withConfigRemoveOutcome(built, configAssignment, configDescriptor?.remove?.isNotEmpty() == true)
        if (configDescriptor != null) emitEmptySeedWarningForList(configAssignment, value)
        val provenance = when {
            value is EffectiveComposition -> Provenance.Composed
            configDescriptor != null -> Provenance.Config
            else -> plainDefaultProvenance(cell!!.origins[0])
        }
        return containerProperty(rp, value, provenance, configAssignment)
    }

    /**
     * The map property [rp], as [projectListProperty] gives a list property. It places the per-(key, leaf) poisons of
     * [cell] that the configuration does not dissolve as poison nodes.
     */
    private fun projectMapProperty(
        rp: ResolvedProperty,
        type: ResolvedMap,
        cell: MapComposedCell?,
        configAssignment: PropertyAssignment?,
        ownerLabel: String,
        block: Block,
    ): EffectiveProperty? {
        val configDescriptor = configAssignment?.let { extractConfigMapDescriptor(it.value, type) }
        if (configAssignment != null && configDescriptor == null) return null

        val cellPoison = cell?.cellPoison
        if (cellPoison != null) {
            if (configDescriptor?.seed != SeedOp.RESET) {
                containerPoisonError(rp.name, ownerLabel, cellPoison, block)
                return null
            }
            val built = buildMapValue(listOf(configDescriptor), listOf(CompositionOrigin.Config), emptyList(), emptyList(), type, configAssignment.value.loc, configAssignment.value.endLoc)
                ?: error("a single descriptor can never structurally poison the fold")
            val value = withConfigRemoveOutcome(built, configAssignment, configDescriptor.removeKeys.isNotEmpty())
            return containerProperty(rp, value, Provenance.Composed, configAssignment)
        }

        val cellDescriptors = cell?.descriptors ?: emptyList()
        val cellOrigins = cell?.origins?.map(::toCompositionOrigin) ?: emptyList()
        val descriptors = cellDescriptors + listOfNotNull(configDescriptor)
        val origins: List<CompositionOrigin> = cellOrigins + listOfNotNull(configDescriptor?.let { CompositionOrigin.Config })
        val hostLoc = configAssignment?.value?.loc ?: -1
        val hostEndLoc = configAssignment?.value?.endLoc ?: -1
        val reaches = containerReaches(cell?.reachableBelow, configDescriptor != null)

        // The order conflicts that the cell carries (`docs/specs/map-ordering-spec.md` §1). The configuration is above
        // every rule, and can resolve any of them. A conflict is an error of this instance when the fold with the
        // configuration still has a conflict at its path.
        //
        // TODO: Handle an order conflict that only the configuration's order edges close. What this case should give
        // depends on an open question (`docs/specs/composable-defaults-spec.md` §6.4). Today this function does not
        // report the conflict, and the map renders in a fallback order. This function reports the conflict when a
        // rule above the contributors writes the same edges.
        //
        // TODO: Name the conflict of the fold with the configuration in the error. Today the error names the conflict
        // that the cell carries, also when the configuration resolves it and closes another at the same path.
        val withConfigFold = foldMap(descriptors, reaches)
        var wholeCellOrderPoisoned = false
        for (orderPoison in cell?.orderPoisons.orEmpty()) {
            if (!orderConflictSurvives(withConfigFold, orderPoison.path)) continue
            containerOrderPoisonError(rp.name, ownerLabel, orderPoison, block)
            if (orderPoison.path.isEmpty()) wholeCellOrderPoisoned = true
        }

        // A cell with no per-(key, leaf) poison skips the fold.
        //
        // TODO: Fold with `reaches`, as `buildMapValue` does. Today this fold runs in index order, while the window and
        // a `remove` read reach (`docs/specs/composable-defaults-spec.md` §12.13 and §12.7). When an incomparable
        // `reset` or `remove` is last in that order, this fold drops the key, and its poison disappears. The entry then
        // projects as a plain override, with no error.
        val cellLeafPoisons = cell?.leafPoisons ?: emptyList()
        val configTouchedKeys: Set<Any> = configDescriptor?.let { d -> (d.seedEntries + d.put).map { valueKey(it.first) }.toSet() } ?: emptySet()
        val survivors =
            if (cellLeafPoisons.isEmpty()) emptyList()
            else survivingLeafPoisons(foldMap(descriptors), cellLeafPoisons, origins, configTouchedKeys)

        val built = buildMapValue(descriptors, origins, survivors, emptyList(), type, hostLoc, hostEndLoc, reaches)
        if (built == null) {
            // `buildMapValue` returns null for both structural poisons. The `restrictCollision` of the fold with the
            // configuration, above, gives which one it was.
            if (withConfigFold.restrictCollision) containerRestrictCollisionError(rp.name, ownerLabel, block)
            else containerWindowInversionError(rp.name, ownerLabel, block)
            return null
        }
        val value = withConfigRemoveOutcome(built, configAssignment, configDescriptor?.removeKeys?.isNotEmpty() == true)
        // Every poison that the instance materializes is an error (`docs/specs/composable-defaults-spec.md` §6.4), and
        // the projected tree holds them. The projection finds a poison that the composition did not compute, where the
        // descriptor of the configuration joins a nested fold. It also drops a poison that a nested fold resolves.
        //
        // Deliberate: this function reports the errors from the projected tree, and not from `survivors`, which it
        // gives `buildMapValue` to place. The tree holds every poison, top-level and nested, so that one walk reports
        // both in the same words.
        emitMaterializedPoisons(rp.name, ownerLabel, value, block)
        // TODO: Report a required leaf that a record of the projected value lacks, and give it its schema defaults
        // (`docs/specs/composable-defaults-spec.md` §7). Today the evaluator does neither for a value written in an op
        // record or in a rule. The same record written as a literal map value has both.
        if (configDescriptor != null) emitEmptySeedWarningForMap(configAssignment, value)
        // A reported order conflict of the map leaves the property out. A map with no defined entry order has no
        // presentation (`docs/specs/map-ordering-spec.md` §1). This function leaves it out only here, so that it
        // reports the errors of its leaves too. An order conflict of a nested map leaves the property, with that map in
        // a fallback order.
        if (wholeCellOrderPoisoned) return null
        val provenance = when {
            value is EffectiveComposition -> Provenance.Composed
            configDescriptor != null -> Provenance.Config
            else -> plainDefaultProvenance(cell!!.origins[0])
        }
        return containerProperty(rp, value, provenance, configAssignment)
    }
    // endregion

    /**
     * The index of the first assignment of [name] in [assignments]. [byName] is the index of a record wider than
     * [LINEAR_SCAN_MAX], and null for a narrower one. A caller finds a duplicate by comparing the result with the index
     * of an assignment.
     */
    private fun firstIndexOf(
        assignments: List<PropertyAssignment>,
        byName: Map<String, Int>?,
        name: String,
    ): Int {
        if (byName != null) return byName[name] ?: -1
        for (i in assignments.indices) {
            if (assignments[i].name.name == name) return i
        }
        return -1
    }

    // region Default materialization and extension activation
    /**
     * Whether a presence cell can materialize a property of [type]. A self-referential record type cannot
     * (`docs/specs/composable-defaults-spec.md` §7.2).
     */
    private fun recordPresenceMaterializes(type: ResolvedType): Boolean =
        type is ResolvedRecord && !registry.isSelfReferentialRecord(type)

    private fun unionCanMaterialize(cell: UnionCell): Boolean =
        cell.scalarValue != null || (recordPresenceMaterializes(cell.branch) && cell.branch !in defaultDescentPath)

    /**
     * The record of [recordType] that a default materializes, which this function evaluates from an empty block
     * (`docs/specs/composable-defaults-spec.md` §7). The evaluation merges the schema defaults and the leaves of the
     * rules that reach it (§7.2), and reports a required property that none supplies. It locates that error at the
     * enclosing block of the configuration, [blockLoc] to [blockEndLoc].
     */
    private fun descendDefaultRecord(recordType: ResolvedRecord, ownerLabel: String, blockLoc: Int, blockEndLoc: Int): EffectiveRecord {
        defaultDescentPath.add(recordType)
        try {
            return evaluateRecord(AnonymousBlock(emptyList(), blockLoc, blockEndLoc), recordType.properties, ownerLabel, recordType)
        } finally {
            defaultDescentPath.remove(recordType)
        }
    }

    /**
     * The activation of [ext] by a default, which is not written in the configuration
     * (`docs/specs/composable-defaults-spec.md` §7). This function evaluates it as an activation with an empty body,
     * whose cells the chain walk reads, since [evaluateRecord] pushes the step `(blockName, ext)`.
     */
    private fun activateDefaultExtension(
        ext: ResolvedExtension,
        blockLoc: Int,
        blockEndLoc: Int,
        activationOrigins: List<ActivationOrigin> = emptyList(),
    ): EffectiveExtension {
        defaultDescentPath.add(ext)
        try {
            val record = underPathSegment(ext.blockName) {
                evaluateRecord(AnonymousBlock(emptyList(), blockLoc, blockEndLoc), ext.rootProperties, ext.blockName, ext)
            }
            return EffectiveExtension(ext.blockName, record, nameLoc = -1, nameEndLoc = -1, activationOrigins = activationOrigins)
        } finally {
            defaultDescentPath.remove(ext)
        }
    }

    private fun activateExtension(
        assignment: PropertyAssignment,
        ext: ResolvedExtension,
        activationOrigins: List<ActivationOrigin> = emptyList(),
    ): EffectiveExtension? {
        val value = assignment.value
        if (value !is AnonymousBlock) {
            errors += EvalError(
                loc = value.loc,
                endLoc = value.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "extension '${ext.blockName}' must be activated with a '{ ... }' block",
            )
            return null
        }
        val record = underPathSegment(ext.blockName) {
            evaluateRecord(
                block = value,
                declaredProperties = ext.rootProperties,
                ownerLabel = ext.blockName,
                recordType = ext,
            )
        }
        return EffectiveExtension(
            blockName = ext.blockName,
            record = record,
            nameLoc = assignment.name.loc,
            nameEndLoc = assignment.name.endLoc,
            activationOrigins = activationOrigins,
        )
    }
    // endregion

    // region Value dispatch and quoted rules
    private fun evaluateValue(value: Value, expected: ResolvedType): EffectiveValue? {
        return when (expected) {
            is ResolvedPrimitive -> evaluatePrimitive(value, expected)
            is ResolvedList -> evaluateList(value, expected)
            is ResolvedMap -> evaluateMap(value, expected)
            is ResolvedRecord -> evaluateRecordValue(value, expected)
            is ResolvedUnion -> resolveUnion(value, expected)
            is ResolvedRefinement -> evaluateRefinement(value, expected)
            ResolvedDefaultRule -> evaluateDefaultRule(value)
            is ResolvedRoot, is ResolvedExtension -> {
                // A root or an extension is not the type of a property. `evaluate` evaluates the root of the
                // definition, and the activation of an extension evaluates the extension.
                errors += EvalError(
                    loc = value.loc,
                    endLoc = value.endLoc,
                    documentName = CONFIG_DOCUMENT_NAME,
                    message = "internal error: ${renderTypeName(expected)} type at value position",
                )
                null
            }
        }
    }

    /**
     * The [EffectiveDefaultsEntry] of a quoted rule, an element of a `[default]` list or a value of a
     * `[String: default]` map. [evaluateList] and [evaluateMap] pass it here through [evaluateValue]. A rule is a
     * [NamedBlock]. [ruleResolver] resolves its head in the namespace of rule heads. The resolver also evaluates its
     * body against its target scope, not against the body that holds it (`docs/specs/defaults-as-typed-data.md` §0).
     *
     * It checks only the shape of the rule, and does not report the errors of the rule a second time. The build of the
     * [DefaultsEnvironment] reports them.
     */
    private fun evaluateDefaultRule(value: Value): EffectiveValue? {
        if (value !is NamedBlock) {
            errors += EvalError(
                loc = value.loc,
                endLoc = value.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "expected a defaults rule ('Head { … }')",
            )
            return null
        }
        return ruleResolver.resolve(registry, value)
    }
    // endregion

    // region Refinements
    /** The value of [value] under the refinement [expected], or null after an error. */
    private fun evaluateRefinement(value: Value, expected: ResolvedRefinement): EffectiveValue? {
        val primitive = evaluatePrimitive(value, expected.base) as? EffectivePrimitive ?: return null
        return applyRefinement(primitive, expected, value.loc, value.endLoc)
    }

    /**
     * [primitive] with [expected] as its type, when it satisfies the predicate of [expected], or null after it reports
     * the violation from [loc] to [endLoc]. The value carries the refinement as its type, and not its base, so that a
     * consumer of the tree reads the name of the refinement.
     */
    private fun applyRefinement(
        primitive: EffectivePrimitive,
        expected: ResolvedRefinement,
        loc: Int,
        endLoc: Int,
    ): EffectiveValue? {
        if (!RefinementChecker.satisfies(primitive, expected.predicate)) {
            val suggestions = RefinementChecker.suggestionNames(primitive, expected.predicate)
            errors += EvalError(
                loc = loc,
                endLoc = endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = RefinementChecker.violationMessage(primitive, expected),
                code = if (suggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
                data = if (suggestions.isNotEmpty()) DiagnosticData.Suggestions(suggestions) else null,
            )
            return null
        }
        return primitive.copy(type = expected)
    }
    // endregion

    // region Unions
    private fun resolveUnion(value: Value, expected: ResolvedUnion): EffectiveValue? {
        // `selectUnionRecordBranch` picks the branch of a block. This call allows a preset invocation
        // (`docs/specs/presets-spec.md` §6.2), and the call of `unionContribution` does not (§11). The literal walk of
        // `evaluateMap` evaluates a `[K: Union]` map value here. It invokes a preset that the extraction of the same
        // value refuses.
        when (val selection = selectUnionRecordBranch(value, expected, allowPreset = true)) {
            is BranchSelection.Failed -> return null
            // `evaluateRecord` evaluates a typed record, since `evaluateRecordValue` refuses a typed record at a record
            // type.
            is BranchSelection.Matched -> return withPresetLayer(selection.preset) {
                if (value is NamedBlock) {
                    evaluateRecord(
                        block = value,
                        declaredProperties = selection.branch.properties,
                        ownerLabel = selection.branch.qname.last,
                        recordType = selection.branch,
                    )
                } else {
                    evaluateValue(value, selection.branch)
                }
            }
            is BranchSelection.NotABlock -> Unit
        }

        val candidates = ArrayList<ResolvedType>(expected.branches.size)
        for (i in expected.branches.indices) {
            val branch = expected.branches[i]
            if (branchAcceptsKind(branch, value)) candidates += branch
        }

        if (candidates.isEmpty()) {
            errors += EvalError(
                loc = value.loc,
                endLoc = value.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "value of type ${valueKind(value)} does not match union [${branchListString(expected)}]",
            )
            return null
        }

        if (candidates.size == 1) {
            val branch = candidates[0]
            // The value of a refinement branch comes from `verifyRefinementBranch`, which `branchAcceptsKind` has
            // already called for the same value. This arm tests the predicate again.
            if (branch is ResolvedRefinement) return verifyRefinementBranch(value, branch)
            return evaluateValue(value, branch)
        }

        // No value reaches this error; see `branchAcceptsKind`.
        errors += EvalError(
            loc = value.loc,
            endLoc = value.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "value matches multiple non-record branches of union [${branchListString(expected)}]; this is not supported",
        )
        return null
    }

    /** The branch that [selectUnionRecordBranch] selects for a value. */
    private sealed interface BranchSelection {
        /**
         * The value is a block of the record [branch]. [preset] is the invocation that selected the branch
         * (`docs/specs/presets-spec.md` §6.2), or null when the head or the structure selected it.
         */
        data class Matched(val branch: ResolvedRecord, val preset: PresetResolution.Found? = null) : BranchSelection
        data object NotABlock : BranchSelection
        /** The value is a block that no branch accepts, and the selection has reported the error. */
        data object Failed : BranchSelection
    }

    /**
     * The record branch of [expected] that a block selects, with no evaluation of its body. A typed record selects a
     * branch by its head, and an anonymous block by structural inference (`README.md`, "Structural Inference"). With
     * [allowPreset], a record-headed preset whose record is a branch selects it too (`docs/specs/presets-spec.md`
     * §6.2). This function reports the errors of a selection, the same for every caller.
     *
     * [unionContribution] selects the branch of a `[K: Union]` value here, and does not allow a preset
     * (`docs/specs/presets-spec.md` §11). [resolveUnion] allows one.
     */
    private fun selectUnionRecordBranch(value: Value, expected: ResolvedUnion, allowPreset: Boolean = false): BranchSelection {
        // A branch name comes before a preset (`docs/specs/presets-spec.md` §6.1).
        if (value is NamedBlock) {
            val match = value.soleName?.let(expected::recordBranchNamed)
            if (match != null) {
                // A record type named where a preset of it is applied keeps the preset applied, so the evaluator warns,
                // with the preset to write (`docs/specs/presets-spec.md` §6.4). The check runs only on the value path,
                // since a container element is a fresh position that no outer preset marks.
                if (allowPreset) {
                    val applied = presetsAppliedAt(valueStepName(), match)
                    if (applied.isNotEmpty()) {
                        val head = value.soleName!!
                        respecifiedWarning(head.text, mostSpecificApplied(applied), applied, head.loc, head.endLoc)
                    }
                }
                return BranchSelection.Matched(match)
            }
            // A qualified head never names a preset; see `NamedBlock.simpleName`.
            val sn = value.simpleName
            if (allowPreset && sn != null) {
                when (val resolution = presetResolver.resolveValue(sn.name, activeDefaults)) {
                    null -> Unit // not a preset, which leaves the error below
                    is PresetResolution.Found -> {
                        val scope = resolution.target
                        if (scope is ResolvedRecord && expected.branches.any { it === scope }) {
                            return BranchSelection.Matched(scope, composeIfApplied(resolution, valueStepName(), scope, sn.loc, sn.endLoc))
                        }
                        // The preset is record-headed, but its record is not a branch of this union. Only this caller
                        // has the union, as `evaluateRecordValueNamedBlock` has the expected record.
                        errors += presetPositionMismatchError(
                            resolution.presetName, scope.kindLabel, scope.qname.last,
                            "a branch of union [${branchListString(expected)}]", value.loc, value.endLoc,
                        )
                        return BranchSelection.Failed
                    }
                    is PresetResolution.Poisoned -> {
                        errors += presetPoisonedError(sn.name, resolution.contributors, resolution.detail, value.loc, value.endLoc)
                        return BranchSelection.Failed
                    }
                    is PresetResolution.WrongKind -> {
                        errors += presetPositionMismatchError(
                            sn.name, resolution.kindLabel, resolution.scopeName,
                            "a branch of union [${branchListString(expected)}]", value.loc, value.endLoc,
                        )
                        return BranchSelection.Failed
                    }
                }
            }
            // The suggestions are the presets whose record is a branch (`docs/specs/presets-spec.md` §6.1), and never a
            // branch name.
            val presetSuggestions = if (allowPreset) unionPresetCandidates(expected) else emptyList()
            val suggestions = if (sn != null) DidYouMean.suggestNames(sn.name, presetSuggestions) else emptyList()
            errors += EvalError(
                loc = value.loc,
                endLoc = value.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "'${value.head.headText()}' is not a valid branch of union [${branchListString(expected)}]" +
                    (DidYouMean.formatSuffix(suggestions) ?: ""),
                code = if (suggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
                data = if (suggestions.isNotEmpty()) DiagnosticData.Suggestions(suggestions) else null,
            )
            return BranchSelection.Failed
        }
        if (value !is AnonymousBlock) return BranchSelection.NotABlock

        // Only a record branch accepts a block (see `branchAcceptsKind`).
        val candidates = expected.branches.filterIsInstance<ResolvedRecord>().filter { branchAcceptsKind(it, value) }
        if (candidates.isEmpty()) {
            errors += EvalError(
                loc = value.loc,
                endLoc = value.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "value of type ${valueKind(value)} does not match union [${branchListString(expected)}]",
            )
            return BranchSelection.Failed
        }
        if (candidates.size == 1) return BranchSelection.Matched(candidates[0])

        val configKeys = value.properties.map { it.name.name }.toSet()
        val accepting = candidates.filter { registry.recordBranchAcceptsKeys(configKeys, it) }
        if (accepting.isEmpty()) {
            errors += EvalError(
                loc = value.loc,
                endLoc = value.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "value does not structurally match any branch of union [${branchListString(expected)}]",
            )
            return BranchSelection.Failed
        }
        val maxScore = accepting.maxOf { registry.recordBranchScore(configKeys, it) }
        val topBranches = accepting.filter { registry.recordBranchScore(configKeys, it) == maxScore }
        if (topBranches.size == 1) return BranchSelection.Matched(topBranches[0])
        val branchNames = topBranches.map { renderTypeName(it) }
        errors += EvalError(
            loc = value.loc,
            endLoc = value.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "ambiguous record value matches branches [${branchNames.joinToString(", ")}]; clarify with 'BranchName { ... }'",
            code = DiagnosticCodes.C_AMBIGUOUS_UNION_BRANCH,
            data = DiagnosticData.AmbiguousBranches(branchNames),
        )
        return BranchSelection.Failed
    }

    private fun branchAcceptsKind(branch: ResolvedType, value: Value): Boolean {
        val primKind = value.primitiveKindOrNull
        if (primKind != null) return when (branch) {
            is ResolvedPrimitive -> branch.kind == primKind
            // The error of several accepting branches in `resolveUnion` is not reachable. A union has at most one
            // branch for each primitive, one list branch and one map branch (`docs/specs/union-branches.md` §2.1).
            is ResolvedRefinement -> verifyRefinementBranch(value, branch) != null
            else -> false
        }
        return when (value) {
            is ListValue -> branch is ResolvedList
            is MapValue -> branch is ResolvedMap
            is AnonymousBlock -> branch is ResolvedRecord
            // An identifier occurs only as a map key.
            is IdentifierValue -> false
            // Not reachable. `selectUnionRecordBranch` settles every typed record before a caller asks, and the test of
            // `primKind` above returns for every primitive.
            //
            // Deliberate: this branch lists the kinds, and not an `else`, so that a new kind of `Value` fails to
            // compile here.
            is NamedBlock, is BoolValue, is IntValue, is FloatValue, is StringValue, is SymbolValue -> false
        }
    }

    /**
     * The value of [value] with the refinement [branch] as its type, or null when its kind or the predicate refuses it.
     * [branchAcceptsKind] tests it as a predicate, and [resolveUnion] takes from it the value of a sole candidate.
     */
    private fun verifyRefinementBranch(value: Value, branch: ResolvedRefinement): EffectivePrimitive? {
        if (value.primitiveKindOrNull != branch.base.kind) return null
        val prim = value.toPrimitiveValueOrNull() ?: return null
        val candidate = EffectivePrimitive(prim, branch.base, value.loc, value.endLoc)
        if (!RefinementChecker.satisfies(candidate, branch.predicate)) return null
        return candidate.copy(type = branch)
    }

    private fun branchListString(union: ResolvedUnion): String =
        union.branches.joinToString(", ") { renderTypeName(it) }
    // endregion


    // region Record values
    private fun evaluateRecordValue(value: Value, expected: ResolvedRecord): EffectiveValue? {
        return when (value) {
            is AnonymousBlock -> evaluateRecord(
                block = value,
                declaredProperties = expected.properties,
                ownerLabel = expected.qname.last,
                recordType = expected,
            )
            is NamedBlock -> evaluateRecordValueNamedBlock(value, expected)
            else -> typeMismatch(value, renderTypeName(expected))
        }
    }

    /**
     * The value of a typed record at a record-typed position, which is an error unless its head invokes a preset of
     * [expected] (`docs/specs/presets-spec.md` §6.2). Typed-record syntax selects a branch of a union (`README.md`,
     * "Typed Record Definition"), and [resolveUnion] evaluates a union value.
     */
    private fun evaluateRecordValueNamedBlock(value: NamedBlock, expected: ResolvedRecord): EffectiveValue? {
        // A qualified head never names a preset; see `NamedBlock.simpleName`.
        val sn = value.simpleName
        if (sn != null) {
            when (val resolution = presetResolver.resolveValue(sn.name, activeDefaults)) {
                null -> Unit // not a preset, which leaves the error below
                is PresetResolution.Found -> {
                    val scope = resolution.target
                    if (scope === expected) {
                        val layer = composeIfApplied(resolution, valueStepName(), expected, sn.loc, sn.endLoc)
                        return withPresetLayer(layer) {
                            evaluateRecord(
                                block = value,
                                declaredProperties = expected.properties,
                                ownerLabel = expected.qname.last,
                                recordType = expected,
                            )
                        }
                    }
                    // The preset is record-headed, but its record is not the expected one. The resolver has no expected
                    // type, so the error comes from this function, and not from a `WrongKind`.
                    errors += presetPositionMismatchError(
                        resolution.presetName, scope.kindLabel, scope.qname.last,
                        "a ${renderTypeName(expected)}-typed value", value.loc, value.endLoc,
                    )
                    return null
                }
                is PresetResolution.Poisoned -> {
                    errors += presetPoisonedError(sn.name, resolution.contributors, resolution.detail, value.loc, value.endLoc)
                    return null
                }
                is PresetResolution.WrongKind -> {
                    errors += presetPositionMismatchError(
                        sn.name, resolution.kindLabel, resolution.scopeName,
                        "a ${renderTypeName(expected)}-typed value", value.loc, value.endLoc,
                    )
                    return null
                }
            }
        }
        presetUnavailableError(value.simpleName?.name, value.loc, value.endLoc)?.let { errors += it; return null }
        // The error has no suggestion, since a name close to the name of a record does not fix the syntax.
        errors += EvalError(
            loc = value.loc,
            endLoc = value.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "expected ${renderTypeName(expected)}; got '${value.head.headText()} {...}'",
        )
        return null
    }
    // endregion

    // region Lists
    private fun evaluateList(value: Value, expected: ResolvedList): EffectiveValue? {
        // A block at a list position is an op record (`docs/specs/composable-defaults-spec.md` §4). A bare literal is a
        // `seed`, which this function projects as a plain list, since no cell reaches a value that it evaluates.
        // `projectListProperty` evaluates a property with a cell instead.
        if (value is AnonymousBlock) return evaluateListOpRecord(value, expected)
        if (value !is ListValue) return typeMismatch(value, renderTypeName(expected))
        return EffectiveList(evaluateListLiteralElements(value, expected), expected, value.loc, value.endLoc)
    }

    /** The elements of the list literal [value], which is a bare literal or an op payload. */
    private fun evaluateListLiteralElements(value: ListValue, expected: ResolvedList): List<EffectiveValue> = underPathBarrier {
        val elements = ArrayList<EffectiveValue>(value.elements.size)
        for (i in value.elements.indices) {
            val validated = evaluateValue(value.elements[i], expected.element)
            if (validated != null) elements += validated
        }
        elements
    }

    /**
     * The checked ops of the list op record [block] (`docs/specs/composable-defaults-spec.md` §4), or null when its
     * structure has an error. It reports every error of its structure. Each name is an op of [LIST_OPS], with at most
     * one of [SEED_OPS]. The payload of each op is a list literal, never an op record, whose elements
     * [evaluateListLiteralElements] evaluates, a nested container included.
     *
     * It checks the op records of a configuration and of a rule body (§9) alike, so that both accept the same.
     */
    private fun parseListOpRecord(block: AnonymousBlock, expected: ResolvedList): ParsedListOps? {
        if (block.properties.isEmpty()) {
            errors += EvalError(
                loc = block.loc,
                endLoc = block.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "empty '{ }' is not a valid op record for '${renderTypeName(expected)}'; " +
                    "specify at least one of {${LIST_OPS.joinToString(", ")}}",
            )
            return null
        }

        var seedOp: PropertyAssignment? = null
        var seed: SeedOp? = null
        var seedElements: List<EffectiveValue> = emptyList()
        var prepend: List<EffectiveValue> = emptyList()
        var append: List<EffectiveValue> = emptyList()
        var remove: List<EffectiveValue> = emptyList()
        var clean = true
        for (p in block.properties) {
            val opName = p.name.name
            if (opName !in LIST_OPS) {
                val opSuggestions = opSuggestionNames(opName, LIST_OPS)
                errors += EvalError(
                    loc = p.name.loc,
                    endLoc = p.name.endLoc,
                    documentName = CONFIG_DOCUMENT_NAME,
                    message = "unknown op '$opName' for '${renderTypeName(expected)}'; expected one of " +
                        "{${LIST_OPS.joinToString(", ")}}${DidYouMean.formatSuffix(opSuggestions) ?: ""}",
                    code = if (opSuggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
                    data = if (opSuggestions.isNotEmpty()) DiagnosticData.Suggestions(opSuggestions) else null,
                )
                clean = false
                continue
            }
            if (opName in SEED_OPS) {
                val firstSeed = seedOp
                if (firstSeed != null) {
                    errors += EvalError(
                        loc = p.name.loc,
                        endLoc = p.name.endLoc,
                        documentName = CONFIG_DOCUMENT_NAME,
                        message = "'seed' / 'reset' / 'restrict' all set the value — choose one; " +
                            "'${firstSeed.name.name}' already does",
                    )
                    clean = false
                    continue
                }
                seedOp = p
            }
            val payload = p.value
            if (payload !is ListValue) {
                errors += EvalError(
                    loc = payload.loc,
                    endLoc = payload.endLoc,
                    documentName = CONFIG_DOCUMENT_NAME,
                    message = "op '$opName' expects a ${renderTypeName(expected)} list literal, got ${valueKind(payload)}",
                )
                clean = false
                continue
            }
            val elements = evaluateListLiteralElements(payload, expected)
            // `prepend`, `append` and `remove` can repeat, since `docs/specs/composable-defaults-spec.md` §4 sets no
            // limit, and this loop joins their payloads in the order of the source.
            when (opName) {
                "seed" -> { seed = SeedOp.SEED; seedElements = elements }
                "reset" -> { seed = SeedOp.RESET; seedElements = elements }
                "restrict" -> { seed = SeedOp.RESTRICT; seedElements = elements }
                "prepend" -> prepend = prepend + elements
                "append" -> append = append + elements
                "remove" -> remove = remove + elements
            }
        }
        if (!clean) return null
        return ParsedListOps(seed, seedElements, prepend, append, remove)
    }

    /**
     * The value of an op record at a list position that no cell reaches, such as a list element or a map value. It is
     * the only descriptor of its fold. A lone `seed` then projects a plain [EffectiveList], and any other op a composed
     * list (`docs/specs/composable-defaults-spec.md` §8). [projectListProperty] evaluates a container-typed property,
     * and folds its cell too.
     */
    private fun evaluateListOpRecord(block: AnonymousBlock, expected: ResolvedList): EffectiveValue? {
        val descriptor = extractConfigListDescriptor(block, expected) ?: return null
        return buildListValue(listOf(descriptor), listOf(CompositionOrigin.Config), expected, block.loc, block.endLoc)
            ?: error("a single descriptor can never structurally poison the fold")
    }

    override fun extractListDescriptor(value: Value, expected: ResolvedList): ListDescriptor? {
        if (value is AnonymousBlock) {
            val parsed = parseListOpRecord(value, expected) ?: return null
            return ListDescriptor(parsed.seed, parsed.seedElements, parsed.prepend, parsed.append, parsed.remove, isConfigDescriptor = false)
        }
        if (value !is ListValue) {
            typeMismatch(value, renderTypeName(expected))
            return null
        }
        return ListDescriptor(seed = SeedOp.SEED, seedElements = evaluateListLiteralElements(value, expected), isConfigDescriptor = false)
    }
    // endregion

    // region Op-name suggestions
    /**
     * The suggestions for the unknown op [opName]: the ops of [ownOps] close to it, else the matching op of the other
     * container ([crossContainerHint]). The second follows `docs/specs/composable-defaults-spec.md` §4. `put` and
     * `append` are close in meaning and not in spelling, beyond the distance that [DidYouMean] accepts.
     */
    private fun opSuggestionNames(opName: String, ownOps: Set<String>): List<String> {
        val fuzzy = DidYouMean.suggestNames(opName, ownOps.toList())
        if (fuzzy.isNotEmpty()) return fuzzy
        return crossContainerHint(opName)
    }

    private fun crossContainerHint(opName: String): List<String> = when (opName) {
        "put" -> listOf("append", "prepend")
        "append", "prepend" -> listOf("put")
        else -> emptyList()
    }
    // endregion

    // region Maps
    private fun evaluateMap(value: Value, expected: ResolvedMap): EffectiveValue? {
        // A block at a map position is an op record; see `evaluateList`.
        if (value is AnonymousBlock) return evaluateMapOpRecord(value, expected)
        if (value !is MapValue) return typeMismatch(value, renderTypeName(expected))
        val entries = ArrayList<EffectiveMapEntry>(value.entries.size)
        val seenKeys = HashSet<PrimitiveValue>(value.entries.size)
        underPathBarrier {
            for (ei in value.entries.indices) {
                val entry = value.entries[ei]
                val keyResolved = evaluateMapKey(entry.key, expected.key)
                val valueResolved = evaluateValue(entry.value, expected.value)
                if (keyResolved == null || valueResolved == null) continue
                // A key is a primitive or a refinement of one, and this function compares it by its primitive value
                // (`docs/specs/map-key-types.md` §3).
                val keyPrim = (keyResolved as EffectivePrimitive).value
                if (!seenKeys.add(keyPrim)) {
                    errors += EvalError(
                        loc = entry.key.loc,
                        endLoc = entry.key.endLoc,
                        documentName = CONFIG_DOCUMENT_NAME,
                        message = "duplicate map key ${renderPrimitiveLiteral(keyPrim)}",
                    )
                    continue
                }
                entries += EffectiveMapEntry(keyResolved, attachEntryDoc(valueResolved, entry.docComment), entry.loc, entry.endLoc)
            }
        }
        return EffectiveMap(entries, expected, value.loc, value.endLoc)
    }

    /**
     * [resolved] with the doc comment of its map entry, when it is a rule of a `[String: default]` map. The doc of a
     * preset is on its [xdl.data.ast.MapEntry] (`docs/specs/xdl-doc-comments.md` §3), while the rule resolver gets only
     * the [NamedBlock] of the value. [evaluateMap] has both, and copies the doc into the resolved rule here. With no
     * doc, it returns [resolved] as it is, which keeps the identity of a rule resolved once.
     */
    private fun attachEntryDoc(resolved: EffectiveValue, docComment: xdl.data.ast.DocComment?): EffectiveValue {
        if (docComment == null || resolved !is EffectiveDefaultsEntry) return resolved
        return resolved.copy(doc = docComment.text)
    }

    /**
     * The entries of the map literal [value] of a descriptor, each value as the contribution that
     * [mapValueContribution] gives. [evaluateMap] evaluates a value as a plain [EffectiveValue] instead.
     */
    private fun evaluateMapLiteralEntries(
        value: MapValue,
        expected: ResolvedMap,
    ): List<Pair<EffectiveValue, MapValueContribution>> = underPathBarrier {
        val entries = ArrayList<Pair<EffectiveValue, MapValueContribution>>(value.entries.size)
        val seenKeys = HashSet<PrimitiveValue>(value.entries.size)
        for (entry in value.entries) {
            val keyResolved = evaluateMapKey(entry.key, expected.key)
            val contribution = mapValueContribution(entry.value, expected.value)
            if (keyResolved == null || contribution == null) continue
            val keyPrim = (keyResolved as EffectivePrimitive).value
            if (!seenKeys.add(keyPrim)) {
                errors += EvalError(
                    loc = entry.key.loc,
                    endLoc = entry.key.endLoc,
                    documentName = CONFIG_DOCUMENT_NAME,
                    message = "duplicate map key ${renderPrimitiveLiteral(keyPrim)}",
                )
                continue
            }
            entries += keyResolved to contribution
        }
        entries
    }

    /**
     * The contribution of the value of a map entry, by [valueType] (`docs/specs/composable-defaults-spec.md` §6), or
     * null after an error. A list or map value becomes a descriptor of its own (§4). For example, `put [k: [ … ]]`
     * seeds the list of `k`, and `put [k: { append … }]` is an op on it. It decomposes a record value leaf by leaf
     * (§7), and a union value carries its selected branch ([unionContribution]). Any other value is a
     * [MapValueContribution.Scalar].
     */
    private fun mapValueContribution(value: Value, valueType: ResolvedType): MapValueContribution? = when (valueType) {
        // A nested descriptor keeps the range of its value in the source, the only range that contains its text. The
        // projection gives that range to the node it builds from the descriptor.
        is ResolvedList -> extractListDescriptor(value, valueType)?.let { MapValueContribution.NestedList(it, value.loc, value.endLoc) }
        is ResolvedMap -> extractMapDescriptor(value, valueType)?.let { MapValueContribution.NestedMap(it, value.loc, value.endLoc) }
        is ResolvedRecord -> recordContribution(value, valueType)
        is ResolvedUnion -> unionContribution(value, valueType)
        else -> evaluateValue(value, valueType)?.let { MapValueContribution.Scalar(it) }
    }

    /**
     * The [MapValueContribution.UnionValue] of a `[K: Union]` map value (`docs/specs/composable-defaults-spec.md` §7),
     * or null after an error. It decomposes a record branch leaf by leaf ([recordContribution]), so that two
     * contributions of one branch merge leaf by leaf. It reads only the leaves that a contributor writes.
     *
     * It resolves any other branch whole ([resolveUnion]) as a [MapValueContribution.Scalar]. §7 merges only records,
     * and a branch with no leaves composes by replacement.
     *
     * Deliberate: it does not evaluate the body of a record branch whole. An evaluation would report each nested error
     * a second time. It would also put into the value the schema default of each leaf that the contributor does not
     * write. Whether two contributors agree would then depend on schema defaults.
     */
    private fun unionContribution(value: Value, expected: ResolvedUnion): MapValueContribution? {
        when (val selection = selectUnionRecordBranch(value, expected)) {
            is BranchSelection.Failed -> return null
            is BranchSelection.Matched -> {
                val inner = recordContribution(value, selection.branch) ?: return null
                return MapValueContribution.UnionValue(selection.branch, inner, value.loc, value.endLoc)
            }
            is BranchSelection.NotABlock -> {
                val evaluated = resolveUnion(value, expected) ?: return null
                return MapValueContribution.UnionValue(evaluated.type, MapValueContribution.Scalar(evaluated), value.loc, value.endLoc)
            }
        }
    }

    /**
     * The [MapValueContribution.NestedRecord] of the record body of a map value
     * (`docs/specs/composable-defaults-spec.md` §6.4 and §7), or null after an error. It decomposes each leaf written
     * in the body into a contribution of its own. Two contributors that write different leaves of the record of one key
     * then merge them (`foldRecordValue` in `ContainerFold.kt`). A leaf that is not written in the body
     * contributes nothing.
     *
     * A value that is not a block takes the type error of [evaluateRecordValue], and an unknown leaf the error of an
     * unknown property. It reads a typed record by its body only. At a `[K: Union]` value, [unionContribution] has
     * already selected the branch from its head.
     */
    private fun recordContribution(value: Value, recordType: ResolvedRecord): MapValueContribution? {
        val properties = when (value) {
            is AnonymousBlock -> value.properties
            // TODO: Check the head of a typed record at a `[K: Record]` value. Today this branch reads any head as the
            // body of the declared record. `recs { put [k: Other {…}] }` evaluates clean where the literal
            // `recs [k: Other {…}]` is an error, and the evaluator does not apply a preset that the head names, with no
            // error.
            is NamedBlock -> value.properties
            else -> {
                evaluateRecordValue(value, recordType) // this call is for its type error only
                return null
            }
        }
        val byName = recordType.properties.associateBy { it.name }
        val leaves = ArrayList<RecordLeafContribution>(properties.size)
        for (assignment in properties) {
            val rp = byName[assignment.name.name]
            if (rp == null) {
                val suggestions = registry.unknownPropertySuggestions(assignment.name.name, recordType)
                errors += EvalError(
                    loc = assignment.name.loc, endLoc = assignment.name.endLoc, documentName = CONFIG_DOCUMENT_NAME,
                    message = registry.unknownPropertyMessage(assignment.name.name, recordType),
                    code = if (suggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
                    data = if (suggestions.isNotEmpty()) DiagnosticData.Suggestions(suggestions) else null,
                )
                continue
            }
            val contribution = mapValueContribution(assignment.value, rp.type) ?: continue
            leaves += RecordLeafContribution(assignment.name.name, contribution, assignment.name.loc, assignment.name.endLoc)
        }
        return MapValueContribution.NestedRecord(recordType, leaves, value.loc, value.endLoc)
    }

    /**
     * The checked ops of the map op record [block] (`docs/specs/composable-defaults-spec.md` §4), or null when its
     * structure has an error. It reports every error of its structure. Each name is an op of [MAP_OPS], with at most
     * one of [SEED_OPS]. The payload of `remove` and of `sort` is a list of key literals. The payload of any other op
     * is a map literal, `[:]` included, whose entries [evaluateMapLiteralEntries] reads, a nested container value
     * included. The seed-setting payload and the `put` payload of one record do not both name one key (§12.9).
     *
     * It checks the op records of a configuration and of a rule body (§9) alike, so that both accept the same.
     *
     * TODO: Take no order edge between the keys of two `put`s, or of two `sort`s, of one op record. Today this function
     * joins their payloads into one key sequence. For example, `sort ["a", "b"] sort ["c", "d"]` also orders `a` and
     * `b` before `c` and `d`, and two `put`s of one key each order their keys (`docs/specs/map-ordering-spec.md` §1).
     *
     * TODO: Keep one mention of a key written in two `put`s of one op record
     * (`docs/specs/composable-defaults-spec.md` §6.1). Today this function accepts both. The fold keeps the first
     * value, and the second `put` gives no order edge.
     */
    private fun parseMapOpRecord(block: AnonymousBlock, expected: ResolvedMap): ParsedMapOps? {
        if (block.properties.isEmpty()) {
            errors += EvalError(
                loc = block.loc,
                endLoc = block.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "empty '{ }' is not a valid op record for '${renderTypeName(expected)}'; " +
                    "specify at least one of {${MAP_OPS.joinToString(", ")}}",
            )
            return null
        }

        var seedOp: PropertyAssignment? = null
        var seed: SeedOp? = null
        var seedEntries: List<Pair<EffectiveValue, MapValueContribution>> = emptyList()
        var put: List<Pair<EffectiveValue, MapValueContribution>> = emptyList()
        var removeKeys: List<EffectiveValue> = emptyList()
        var sortKeys: List<EffectiveValue> = emptyList()
        var clean = true
        for (p in block.properties) {
            val opName = p.name.name
            if (opName !in MAP_OPS) {
                val opSuggestions = opSuggestionNames(opName, MAP_OPS)
                errors += EvalError(
                    loc = p.name.loc,
                    endLoc = p.name.endLoc,
                    documentName = CONFIG_DOCUMENT_NAME,
                    message = "unknown op '$opName' for '${renderTypeName(expected)}'; expected one of " +
                        "{${MAP_OPS.joinToString(", ")}}${DidYouMean.formatSuffix(opSuggestions) ?: ""}",
                    code = if (opSuggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
                    data = if (opSuggestions.isNotEmpty()) DiagnosticData.Suggestions(opSuggestions) else null,
                )
                clean = false
                continue
            }
            if (opName in SEED_OPS) {
                val firstSeed = seedOp
                if (firstSeed != null) {
                    errors += EvalError(
                        loc = p.name.loc,
                        endLoc = p.name.endLoc,
                        documentName = CONFIG_DOCUMENT_NAME,
                        message = "'seed' / 'reset' / 'restrict' all set the value — choose one; " +
                            "'${firstSeed.name.name}' already does",
                    )
                    clean = false
                    continue
                }
                seedOp = p
            }
            val payload = p.value
            if (opName == "remove" || opName == "sort") {
                if (payload !is ListValue) {
                    errors += EvalError(
                        loc = payload.loc,
                        endLoc = payload.endLoc,
                        documentName = CONFIG_DOCUMENT_NAME,
                        message = "op '$opName' expects a list of ${renderTypeName(expected.key)} keys, got ${valueKind(payload)}",
                    )
                    clean = false
                    continue
                }
                // `remove` and `sort` can repeat, as in a list op record, and this loop joins their payloads.
                val keys = evaluateListLiteralElements(payload, ResolvedList(expected.key))
                if (opName == "remove") removeKeys = removeKeys + keys else sortKeys = sortKeys + keys
            } else {
                if (payload !is MapValue) {
                    errors += EvalError(
                        loc = payload.loc,
                        endLoc = payload.endLoc,
                        documentName = CONFIG_DOCUMENT_NAME,
                        message = "op '$opName' expects a ${renderTypeName(expected)} map literal, got ${valueKind(payload)}",
                    )
                    clean = false
                    continue
                }
                val entries = evaluateMapLiteralEntries(payload, expected)
                // `put` can repeat (`docs/specs/composable-defaults-spec.md` §4), and this loop joins its payloads.
                when (opName) {
                    "seed" -> { seed = SeedOp.SEED; seedEntries = entries }
                    "reset" -> { seed = SeedOp.RESET; seedEntries = entries }
                    "restrict" -> { seed = SeedOp.RESTRICT; seedEntries = entries }
                    "put" -> put = put + entries
                }
            }
        }
        // The seed-setting payload and the `put` payload of one op record do not both name one key
        // (`docs/specs/composable-defaults-spec.md` §12.9). A seed and a `put` of one key in different descriptors
        // compose (§6.1).
        if (seedEntries.isNotEmpty() && put.isNotEmpty()) {
            val seedKeys = seedEntries.associate { (k, _) -> (k as EffectivePrimitive).value to k }
            for ((k, _) in put) {
                val kp = (k as EffectivePrimitive).value
                if (kp in seedKeys) {
                    errors += EvalError(
                        loc = k.loc,
                        endLoc = k.endLoc,
                        documentName = CONFIG_DOCUMENT_NAME,
                        message = "key ${renderPrimitiveLiteral(kp)} is set by both '${seedOp!!.name.name}' and 'put' in " +
                            "one block — a key may appear in only one of them",
                    )
                    clean = false
                }
            }
        }
        // Key sequences of one op record that contradict each other are an error
        // (`docs/specs/composable-defaults-spec.md` §4), for the sequences that `mapOpSelfContradiction` checks. The
        // fold merges the order edges of different descriptors that contradict instead (§6.1).
        mapOpSelfContradiction(seedEntries, put, sortKeys)?.let { (before, after) ->
            errors += EvalError(
                loc = block.loc,
                endLoc = block.endLoc,
                documentName = CONFIG_DOCUMENT_NAME,
                message = "ordering ops contradict: ${renderPrimitiveLiteral((before as EffectivePrimitive).value)} before " +
                    "${renderPrimitiveLiteral((after as EffectivePrimitive).value)} and " +
                    "${renderPrimitiveLiteral(after.value)} before ${renderPrimitiveLiteral(before.value)} in one block",
            )
            clean = false
        }
        if (!clean) return null
        return ParsedMapOps(seed, seedEntries, put, removeKeys, sortKeys)
    }

    /**
     * The first pair `(before, after)` of keys that the key sequences of one op record order both ways, or null
     * (`docs/specs/composable-defaults-spec.md` §4). Each sequence of [KEYS_PER_ORDER_EDGE] keys or more gives the
     * order edges of [forEachOrderedPair]. The pair is the first edge that closes a cycle with the edges before it.
     *
     * TODO: Report a lone key sequence that contradicts itself. Today this function does not check a lone sequence.
     * The two `sort`s of one op record join into one sequence, and [parseMapOpRecord] reports neither
     * `sort ["a", "b"] sort ["b", "a"]` nor `sort ["b", "a", "b"]`. The same holds for two `put`s. Beside a second
     * sequence, [parseMapOpRecord] reports such a sequence.
     */
    private fun mapOpSelfContradiction(
        seedEntries: List<Pair<EffectiveValue, MapValueContribution>>,
        put: List<Pair<EffectiveValue, MapValueContribution>>,
        sortKeys: List<EffectiveValue>,
    ): Pair<EffectiveValue, EffectiveValue>? {
        val sequences = ArrayList<List<EffectiveValue>>()
        if (seedEntries.size >= KEYS_PER_ORDER_EDGE) sequences += seedEntries.map { it.first }
        if (put.size >= KEYS_PER_ORDER_EDGE) sequences += put.map { it.first }
        if (sortKeys.size >= KEYS_PER_ORDER_EDGE) sequences += sortKeys
        if (sequences.size < 2) return null

        val successors = HashMap<Any, MutableSet<Any>>()
        for (sequence in sequences) {
            forEachOrderedPair(sequence) { before, after ->
                val beforeId = valueKey(before)
                val afterId = valueKey(after)
                if (beforeId == afterId) return@forEachOrderedPair
                if (precedes(successors, afterId, beforeId)) return before to after
                successors.getOrPut(beforeId) { HashSet() }.add(afterId)
            }
        }
        return null
    }

    /**
     * The value of an op record at a map position that no cell reaches, as [evaluateListOpRecord] gives for a list.
     *
     * TODO: Report a required leaf that a record of the value lacks, as [projectMapProperty] should. Today this
     * function reports none.
     */
    private fun evaluateMapOpRecord(block: AnonymousBlock, expected: ResolvedMap): EffectiveValue? {
        val descriptor = extractConfigMapDescriptor(block, expected) ?: return null
        return buildMapValue(listOf(descriptor), listOf(CompositionOrigin.Config), emptyList(), emptyList(), expected, block.loc, block.endLoc)
            ?: error("a single descriptor can never structurally poison the fold")
    }

    override fun extractMapDescriptor(value: Value, expected: ResolvedMap): MapDescriptor? {
        if (value is AnonymousBlock) {
            val parsed = parseMapOpRecord(value, expected) ?: return null
            return MapDescriptor(parsed.seed, parsed.seedEntries, parsed.put, parsed.removeKeys, parsed.sortKeys, isConfigDescriptor = false)
        }
        if (value !is MapValue) {
            typeMismatch(value, renderTypeName(expected))
            return null
        }
        return MapDescriptor(seed = SeedOp.SEED, seedEntries = evaluateMapLiteralEntries(value, expected), isConfigDescriptor = false)
    }

    private fun evaluateMapKey(key: Value, expected: ResolvedType): EffectiveValue? {
        // An identifier key is a `String`, which only a `String` key type or a refinement of one accepts (`README.md`,
        // "Map Types").
        if (key is IdentifierValue) {
            return identifierKeyAdapter(key, expected)
        }
        return evaluateValue(key, expected)
    }

    private fun identifierKeyAdapter(key: IdentifierValue, expected: ResolvedType): EffectiveValue? {
        if (expected is ResolvedRefinement) {
            val promoted = identifierKeyAdapter(key, expected.base) as? EffectivePrimitive
                ?: return null
            return applyRefinement(promoted, expected, key.loc, key.endLoc)
        }
        if (expected is ResolvedPrimitive) {
            when (expected.kind) {
                PrimitiveKind.String ->
                    return EffectivePrimitive(PrimitiveValue.Str(key.name), expected, key.loc, key.endLoc)
                PrimitiveKind.Symbol ->
                    errors += EvalError(
                        loc = key.loc,
                        endLoc = key.endLoc,
                        documentName = CONFIG_DOCUMENT_NAME,
                        message = "map key '${key.name}' is an identifier; this map expects Symbol keys (try ':${key.name}')",
                    )
                else ->
                    errors += EvalError(
                        loc = key.loc,
                        endLoc = key.endLoc,
                        documentName = CONFIG_DOCUMENT_NAME,
                        message = "map key '${key.name}' is an identifier; this map expects ${expected.kind.name} keys",
                    )
            }
            return null
        }
        return typeMismatch(key, renderTypeName(expected))
    }
    // endregion

    // region Primitives and type mismatches
    private fun evaluatePrimitive(value: Value, expected: ResolvedPrimitive): EffectiveValue? {
        // This function does not widen an `Int` to a `Float`.
        val prim = value.toPrimitiveValueOrNull()
        if (prim == null || value.primitiveKindOrNull != expected.kind) {
            return typeMismatch(value, expected.kind.name)
        }
        return EffectivePrimitive(prim, expected, value.loc, value.endLoc)
    }

    private fun typeMismatch(value: Value, expected: String): EffectiveValue? {
        errors += EvalError(
            loc = value.loc,
            endLoc = value.endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "type mismatch: expected $expected, got ${valueKind(value)}",
        )
        return null
    }

    private fun valueKind(value: Value): String = when (value) {
        // `primitiveKindOrNull` is not null for these five kinds. Its name is the spelling that the expected half of
        // the message uses too.
        is BoolValue, is IntValue, is FloatValue, is StringValue, is SymbolValue ->
            value.primitiveKindOrNull!!.name
        is ListValue -> "list"
        is MapValue -> "map"
        is AnonymousBlock, is NamedBlock -> "record"
        is IdentifierValue -> "identifier"
    }

    private fun literalToEffectiveValue(literal: LiteralValue, type: ResolvedType): EffectiveValue {
        // `DefaultLiteral.bind` gives the type of the default, the type that the same literal gets in a configuration.
        // The registry has checked that every default binds (`RegistryBuilder.resolvePropertyList`).
        val target = DefaultLiteral.bind(literal, type)
            ?: error("default literal does not bind to ${renderTypeName(type)} (rejected at registry-build time)")
        return EffectivePrimitive(literal.toPrimitiveValue(), target, -1, -1)
    }
    // endregion
}
