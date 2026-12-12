package xdl.eval

import xdl.annotations.StableContract

/**
 * The codes that a diagnostic carries in its `code` field. A consumer reads the code in place of the message. The
 * producers ([EvalError], [RegistryWarning], [EvalWarning]) and the consumers read the same constants.
 *
 * The message of four codes holds the code too: [W_DEFAULT_REDUNDANT], [W_COMPOSE_NOOP_REMOVE],
 * [W_COMPOSE_NOOP_SORT] and [W_COMPOSE_NONEMPTY_EMPTY_SEED]. Their producers write the constant into the message, so
 * that the two spellings agree. The message of any other code holds no code.
 *
 * Two errors of the registry build have a code, an unresolved reference ([R_UNRESOLVED_REFERENCE]) and a default that
 * violates its refinement ([C_DID_YOU_MEAN]). The build of a defaults environment writes errors of its own as it reads
 * a rule, outside a [BodyEvaluator]. Of those, only a did-you-mean and an ambiguous head have one. Of the warnings of
 * the registry build, a shared root block name has one ([W_ROOT_BLOCK_NAME_SHARED]), and a collision of extension block
 * names in one scope has none.
 */
object DiagnosticCodes {
    /**
     * The error at a use of a poisoned defaults cell, a scalar cell or a whole container cell, not a leaf of one
     * ([C_DEFAULT_CONFLICT_LEAF]). The evaluator reports it where the projection reaches the cell
     * (`docs/specs/composable-defaults-spec.md` §2).
     */
    const val C_DEFAULT_CONFLICT = "C-DEFAULT-CONFLICT"

    /**
     * The error at a poisoned leaf of an entry of a composed map (`docs/specs/composable-defaults-spec.md` §6.4).
     * The evaluator reports it where the projection reaches the leaf.
     */
    const val C_DEFAULT_CONFLICT_LEAF = "C-DEFAULT-CONFLICT-LEAF"

    /**
     * The error of a container cell where a `reset` reaches a `restrict`, an inversion of its window
     * (`docs/specs/composable-defaults-spec.md` §5.4 and §6.4). The evaluator reports it when the inversion appears
     * only with the point of the configuration, in a cell whose composition has no poison.
     */
    const val C_COMPOSE_WINDOW_INVERSION = "C-COMPOSE-WINDOW-INVERSION"

    /**
     * The error of a container cell where the `restrict` of the configuration and a lower `restrict` of a rule have
     * different payloads. It is a restrict collision of two comparable points (`docs/specs/composable-defaults-spec.md`
     * §5.4 and §6.4). The evaluator reports it, since the point of the configuration is not in the composed cell.
     */
    const val C_COMPOSE_RESTRICT_COLLISION = "C-COMPOSE-RESTRICT-COLLISION"

    /**
     * The error of a map property whose cell carries an order conflict, a [MapOrderConflict]
     * (`docs/specs/composable-defaults-spec.md` §6.4). The evaluator reports it where the projection reaches the
     * property. It does so when the fold with the configuration still has an order conflict in the map of the carried
     * one.
     */
    const val C_COMPOSE_ORDER_CONFLICT = "C-COMPOSE-ORDER-CONFLICT"

    /**
     * The warning of the composition of the defaults, for each poisoned cell or leaf, whether a configuration reaches
     * it or not (`docs/specs/composable-defaults-spec.md` §2). A poisoned preset name has it too
     * (`docs/specs/presets-spec.md` §5.1).
     */
    const val W_DEFAULT_CONFLICT = "W-DEFAULT-CONFLICT"

    /**
     * The warning for a default that repeats an equal contribution of its contributor at the same specificity
     * (`docs/specs/composable-defaults-spec.md` §12.6).
     */
    const val W_DEFAULT_REDUNDANT = "W-DEFAULT-REDUNDANT"

    /**
     * The warning for a `remove` of a rule that strikes nothing strictly below its point
     * (`docs/specs/composable-defaults-spec.md` §5.1).
     */
    const val W_COMPOSE_NOOP_REMOVE = "W-COMPOSE-NOOP-REMOVE"

    /**
     * The warning of the composition of the defaults for each order conflict ([MapOrderConflict]) in a map cell or a
     * nested map (`docs/specs/composable-defaults-spec.md` §6.4).
     */
    const val W_COMPOSE_ORDER_CONFLICT = "W-COMPOSE-ORDER-CONFLICT"

    /** The warning for a [NoopSort] (`docs/specs/map-ordering-spec.md` §1). */
    const val W_COMPOSE_NOOP_SORT = "W-COMPOSE-NOOP-SORT"

    /**
     * The warning for an empty literal of the configuration, `[]` or `[:]`, a seed after which contributed elements or
     * entries remain (`docs/specs/composable-defaults-spec.md` §4 and §12.4). The evaluator reports it.
     */
    const val W_COMPOSE_NONEMPTY_EMPTY_SEED = "W-COMPOSE-NONEMPTY-EMPTY-SEED"

    /**
     * A diagnostic whose message ends in a "did you mean" suffix. Its [DiagnosticData.Suggestions] holds the candidates
     * of the suffix. One code serves every producer and every class of error, since for each, a candidate replaces the
     * range of the diagnostic. An unresolved reference keeps a code of its own, [R_UNRESOLVED_REFERENCE] or
     * [W_DOC_UNRESOLVED_REFERENCE], also when its message ends in the suffix.
     *
     * It marks an unknown name, whose suffix [DidYouMean] writes, and a value that violates a refinement, whose
     * candidates [xdl.eval.internal.RefinementChecker] suggests. The registry build reports the second at a default of
     * the schema, and the evaluator at a value of the configuration.
     */
    const val C_DID_YOU_MEAN = "C-DID-YOU-MEAN"

    /**
     * A head that names several declarations, from one of two producers. The resolution of a defaults rule reports a
     * component of one segment of its head that names several declarations (`docs/specs/defaults-as-typed-data.md`
     * §3.1). The evaluator reports a top-level head written as a block name that several roots share
     * (`docs/specs/root-block-names.md` §4.2).
     *
     * Its [DiagnosticData.Suggestions] holds the qualified names that replace the head and resolve there. They are
     * declared qnames at a rule head, and qualified block names at the top level. The producer leaves out a name that
     * would only lead to another error, and gives no code and no payload when none is left.
     *
     * It is not [C_DID_YOU_MEAN], since every candidate is a name that the head already matches. The author chooses
     * among them, and does not accept a correction.
     */
    const val C_AMBIGUOUS_TARGET = "C-AMBIGUOUS-TARGET"

    /**
     * A required property that no value of the configuration and no default sets. Its [DiagnosticData.MissingProperty]
     * names the property and its body.
     */
    const val C_MISSING_PROPERTY = "C-MISSING-PROPERTY"

    /**
     * An anonymous block that structural inference matches to several record branches of a union. Its
     * [DiagnosticData.AmbiguousBranches] names them.
     */
    const val C_AMBIGUOUS_UNION_BRANCH = "C-AMBIGUOUS-UNION-BRANCH"

    /**
     * The error of the registry build at a type reference of a schema that resolves to no declaration. Its
     * [DiagnosticData.UnresolvedReference] holds the name as the message quotes it, bare or qualified.
     */
    const val R_UNRESOLVED_REFERENCE = "R-UNRESOLVED-REFERENCE"

    /**
     * The error at an invocation of a preset whose name is poisoned whole, not in a leaf. It names the conflicting
     * contributors (`docs/specs/presets-spec.md` §5.1 and §8). The conflict is about the name, where
     * [C_DEFAULT_CONFLICT] marks a conflict about a value. The evaluator reports it.
     */
    const val C_PRESET_CONFLICT = "C-PRESET-CONFLICT"

    /**
     * The error at an invocation of a preset whose head names a scope that its position does not take
     * (`docs/specs/presets-spec.md` §6.2). An example is a record-headed preset that a top-level body invokes.
     */
    const val C_PRESET_KIND_MISMATCH = "C-PRESET-KIND-MISMATCH"

    /**
     * A `///` reference that names no declaration, such as `[Foo]` or `[text][pkg.Decl.prop]`
     * (`docs/specs/xdls-doc-references.md` §3). It is a warning, since a doc must never break a build (§1). It covers
     * the range of the reference, and not the rest of the doc.
     */
    const val W_DOC_UNRESOLVED_REFERENCE = "W-DOC-UNRESOLVED-REFERENCE"

    /**
     * A `///` reference that names several declarations (`docs/specs/xdls-doc-references.md` §3). It is a name that two
     * imported packages declare, or a `root:` or `extension:` block name that several declarations share. Its message
     * names each of them. Its code is not [W_DOC_UNRESOLVED_REFERENCE], so that a consumer handles a reference that
     * names too much apart from one that names nothing.
     */
    const val W_DOC_AMBIGUOUS_REFERENCE = "W-DOC-AMBIGUOUS-REFERENCE"

    /**
     * The warning of the composition of the presets when a preset reference resolves through a contribution at a layer
     * above the referencing point (`docs/specs/presets-spec.md` §15.3). That contribution may merge into the referenced
     * preset, or redefine its head (§15.2 and §17.3).
     */
    const val W_PRESET_INTERPOSITION = "W-PRESET-INTERPOSITION"

    /**
     * The warning of the evaluation that a configuration names a position by something less specific than the preset
     * applied there: the record type, the extension's block name, or a preset the applied one refines or replaced
     * (`docs/specs/presets-spec.md` §6.4). The applied preset stays applied either way, and the warning names the one to
     * write.
     */
    const val W_PRESET_RESPECIFIED = "W-PRESET-RESPECIFIED"

    /**
     * The warning of the registry build that several roots declare one block name, which then selects none of them at a
     * top-level body (`docs/specs/root-block-names.md` §4.1). Each declarer gets one, at its block name
     * ([xdl.eval.internal.BlockNames]). With the code, a caller picks out the warnings of the roots it declares.
     */
    @StableContract
    const val W_ROOT_BLOCK_NAME_SHARED = "W-ROOT-BLOCK-NAME-SHARED"
}
