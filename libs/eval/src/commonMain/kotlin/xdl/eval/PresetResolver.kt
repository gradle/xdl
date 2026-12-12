package xdl.eval

import xdl.annotations.StableContract

/**
 * The view of the preset table through which the evaluator resolves a head that names no schema declaration at its
 * position (`docs/specs/presets-spec.md` §6.1). It keeps the preset table out of this module, as
 * [DefaultsRuleResolver] keeps the resolution of rules out. The evaluator takes a resolver, [NoPresets] by default.
 *
 * The evaluator calls the resolver for a name when the lookup of a schema name at the position finds nothing. When
 * defaults reach a body, the evaluator also calls a resolver other than [NoPresets] for each name of the body that no
 * declared property takes. Extension block names are among them. These calls come before the evaluator activates
 * extensions from defaults (`presetActivatedExtensionTargets` in `EvaluatorImpl`). It also calls the resolver to word
 * the error of a name written twice in a body.
 *
 * Each position of §6.2 has a member that resolves a name there, and a member that gives the names of its presets for a
 * did-you-mean. [resolveRuleHead] resolves the head of a named rule (§17.3).
 *
 * Every member must be safe to call from several threads, since evaluations run in parallel and share a resolver. An
 * implementation holds no mutable state that is not thread-safe.
 */
@StableContract
interface PresetResolver {
    /**
     * The resolution of [name], a bare top-level head that names no root, or null when the table has no such preset.
     * The evaluator then reports the unknown root. The target of a [PresetResolution.Found] is a [ResolvedRoot] here,
     * and a preset of another kind is a [PresetResolution.WrongKind] (`docs/specs/presets-spec.md` §6.2).
     */
    fun resolveTopLevel(name: String): PresetResolution?

    /**
     * The names of the root-headed presets, which the did-you-mean of an unknown top-level head adds to its candidates
     * (`docs/specs/presets-spec.md` §6.1).
     */
    fun topLevelNames(): List<String>

    /**
     * The resolution of [name], the head of a block at a value position (`docs/specs/presets-spec.md` §6.2). The
     * position is a value whose type is a record, or a union with a record branch, such as a property or a list
     * element. It is null when the table has no such preset. The target of a [PresetResolution.Found] is a
     * [ResolvedRecord] here, and a preset of another kind is a [PresetResolution.WrongKind].
     *
     * [current] is the environment that the evaluator projects at the position, which may hold the layer of an outer
     * activation. The environment of a [PresetResolution.Found] is the merge of the preset's layer over [current], at
     * the layer of the invoking document (§6.3). A clean cell of [current] at a strictly higher layer stays, and a
     * container cell folds the points of both. The merge replaces a poisoned cell today, whatever its layer
     * ([PoisonedCell.layer]).
     *
     * The evaluator projects that environment for the subtree of the value only, then goes back to [current]. With
     * that, the innermost activation wins at a cell it shares with an outer one, and does not reach a sibling subtree
     * (§6.4).
     */
    fun resolveValue(name: String, current: DefaultsEnvironment): PresetResolution?

    /** The names of the record-headed presets, for the did-you-mean of a value position. */
    fun valueNames(): List<String>

    /**
     * The resolution of [name], an activation in a body (`docs/specs/presets-spec.md` §6.2), against [current] as for
     * [resolveValue]. It is null when the table has no such preset. The target of a [PresetResolution.Found] is a
     * [ResolvedExtension] here, and a preset of another kind is a [PresetResolution.WrongKind].
     */
    fun resolveActivation(name: String, current: DefaultsEnvironment): PresetResolution?

    /** The names of the extension-headed presets, for the did-you-mean of an activation. */
    fun activationNames(): List<String>

    /**
     * The resolution of [name], the head of a named rule that names nothing in the schema's namespace of rule heads
     * (`docs/specs/presets-spec.md` §17.3). It is the only member that takes a preset of any kind, since the kind of
     * the base becomes the kind of the refining rule. [PresetResolution.WrongKind] does not occur, and the target of a
     * [PresetResolution.Found] is any [ExtensibleScope]. Its environment is the merge of the base's layer over the
     * resolver's environment, which is empty during the composition of the rules. The refining rule folds its cells as
     * inherited points (§17.2).
     *
     * It returns null by default, so that a resolver that composes no named rules keeps the head of a rule concrete
     * (§4), with no flag. The fold of every ambient rule takes [NoPresets]. The head of the settings document resolves
     * against roots only in the same way, with no resolver (§6.2).
     */
    fun resolveRuleHead(name: String): PresetResolution? = null

    /**
     * The presets that the head of [name] refines, transitively (`docs/specs/presets-spec.md` §17.3), without [name].
     * They are applied wherever [name] is applied, so a configuration that names one of them at such a position names
     * it less specifically than the preset applied there (§6.4). It is empty for an unknown or a poisoned name. The
     * default implementation returns none.
     */
    fun presetsIncludedBy(name: String): Set<String> = emptySet()

    /**
     * The reason why the preset [name] cannot be invoked at the position under evaluation, or null when [name] is not a
     * preset or the position may invoke it. A caller reads it only for a name that did not resolve, so that its error
     * gives the reason, in place of the error of an unknown name. For example, an ambient `defaults` rule body invokes
     * no preset (`docs/specs/presets-spec.md` §14). The default implementation returns null.
     */
    fun unavailableReason(name: String): String? = null
}

/**
 * The resolver that resolves no name, the default of the evaluator, since the preset table is not in this module. The
 * evaluation of an ambient rule body takes it, so that a preset name in it is an unknown name
 * (`docs/specs/presets-spec.md` §14). The restriction has no check of its own.
 */
@StableContract
val NoPresets: PresetResolver = object : PresetResolver {
    override fun resolveTopLevel(name: String): PresetResolution? = null
    override fun topLevelNames(): List<String> = emptyList()
    override fun resolveValue(name: String, current: DefaultsEnvironment): PresetResolution? = null
    override fun valueNames(): List<String> = emptyList()
    override fun resolveActivation(name: String, current: DefaultsEnvironment): PresetResolution? = null
    override fun activationNames(): List<String> = emptyList()
}

/**
 * What a member of [PresetResolver] resolves a name to (`docs/specs/presets-spec.md` §5.1 and §6.2): a usable preset, a
 * poisoned one, or one of a wrong kind. A poisoned name, or a name of the wrong kind, is the same fact at each position
 * that returns it. A usable one differs only in the kind of its [Found.target].
 */
sealed interface PresetResolution {
    data class Found(
        /**
         * The scope of the preset's head, of the kind that the position of the member takes
         * (`docs/specs/presets-spec.md` §6.2). A caller narrows it with `as`, since a preset of another kind is a
         * [WrongKind].
         */
        val target: ExtensibleScope,
        /**
         * The environment to evaluate the subtree of the invocation against, which holds the preset's layer
         * (`docs/specs/presets-spec.md` §6.3 and §6.4).
         */
        val environment: DefaultsEnvironment,
        /** The invoked name, for provenance and messages. */
        val presetName: String,
    ) : PresetResolution

    /**
     * A poisoned preset name. Its poison comes from incomparable heads that differ (`docs/specs/presets-spec.md` §5.1),
     * from a cycle of references, or from a reference to a poisoned preset (§14). A poisoned leaf of a usable preset is
     * not one. The evaluator reports a located error at the invocation that names the [contributors], with the [detail]
     * of the warning.
     */
    data class Poisoned(
        val contributors: List<PoisonContributor>,
        val detail: String,
    ) : PresetResolution

    /**
     * A preset of a kind that the position does not take (`docs/specs/presets-spec.md` §6.2). It names its target, so
     * that the error names both sides.
     */
    data class WrongKind(
        /** The kind of the target, `"root"`, `"record"` or `"extension"`. */
        val kindLabel: String,
        val scopeName: String,
    ) : PresetResolution
}
