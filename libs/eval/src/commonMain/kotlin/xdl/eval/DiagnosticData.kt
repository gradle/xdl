package xdl.eval

import xdl.annotations.StableContract

/**
 * The payload of a diagnostic, [EvalError.data]. It holds facts that the message names, for a consumer that reads them
 * without parsing the message. `docs/specs/composable-defaults-spec.md` §14 specifies the data of a conflict
 * diagnostic.
 */
@StableContract
sealed interface DiagnosticData {
    /** The payload of [DiagnosticCodes.C_DEFAULT_CONFLICT] and [DiagnosticCodes.C_DEFAULT_CONFLICT_LEAF]. */
    data class ConflictingDefaults(
        val property: String,
        /**
         * The distinct literals that the contributors of the poison set, in the order of the contributors
         * ([PoisonContributor.valueLiteral]). It may be empty:
         *
         * - the error at a scalar cell holds a literal for each contributor whose value is a primitive;
         * - the error at a whole container cell holds a literal for each contributor that writes a bare literal, a
         *   seed. A contributor that writes an op record, such as `{ append [...] }`, writes no whole value, and gives
         *   none;
         * - the error at a poisoned leaf holds none.
         *
         * TODO: Give the error at a poisoned leaf the literals of its contributors, with the path of the leaf that
         * each sets. Today it holds none, since setting the leaf would take an insertion at its path.
         */
        val candidates: List<String>,
        /**
         * The escapes that the detail of this poison names, as [DiagnosticEscapes] tokens, in the order of the
         * detail. It is empty for a scalar poison, whose escape is a witness (`docs/specs/composable-defaults-spec.md`
         * §2) and not a token. It holds tokens only for two conflicts in a container, an incomparable pair and a tie
         * at one specificity.
         */
        val escapes: List<String> = emptyList(),
        /**
         * The names from the root of the definition to the poisoned [property], such as
         * `["javaLib", "toolchain", "version"]`. They are the block name of the root, the name of each enclosing record
         * property or activated extension, and [property]. A reader of the effective view marks the property, which the
         * view leaves out, at [path] (`docs/specs/effective-view.md` §3.6).
         *
         * The two errors of [DiagnosticCodes.C_DEFAULT_CONFLICT] whose property the tree leaves out fill it, at a
         * scalar cell and at a whole container cell. They leave it empty for a poison inside an element of a list or a
         * map, which has no name. An error of [DiagnosticCodes.C_DEFAULT_CONFLICT_LEAF] has none, since its
         * poisoned leaf is a node of the tree, which the render shows.
         */
        val path: List<String> = emptyList(),
        /**
         * The contributors of the poisoned cell, in their order, which the message names by their labels. With them, a
         * caller that marks [path] builds the same poison span ([ProvenanceSpan.Poison]) as the render emits for a
         * poison node. The errors that fill [path] fill it too, and it is empty elsewhere.
         */
        val contributors: List<PoisonContributor> = emptyList(),
        /**
         * The detail clause of the poison, with no parentheses, as a poison node holds it ([EffectivePoison],
         * [PoisonedMapEntry]). A [PoisonedCell.detail] has its parentheses, which the producer strips. A consumer that
         * writes `(<detail>)` then writes the same text for a span that it builds at [path] as for a span of the
         * render. The errors that fill [path] fill it too, and it is empty elsewhere.
         */
        val detail: String = "",
    ) : DiagnosticData

    /**
     * A list of candidates, under one of two codes. Under [DiagnosticCodes.C_DID_YOU_MEAN], the candidates of the "did
     * you mean" suffix, in the order of the message. Under [DiagnosticCodes.C_AMBIGUOUS_TARGET], the qualified names
     * that replace an ambiguous head, in sorted order. At a rule head they are a subset of the qnames the message
     * lists, and at a top-level head the qualified block names it advises. It is never empty, since a producer with no
     * candidate gives no code and no payload.
     */
    data class Suggestions(val suggestions: List<String>) : DiagnosticData

    /**
     * The payload of [DiagnosticCodes.C_MISSING_PROPERTY], `missing required property '[property]' on '[owner]'`: the
     * two names that the message quotes.
     */
    data class MissingProperty(val property: String, val owner: String) : DiagnosticData

    /**
     * The payload of [DiagnosticCodes.C_AMBIGUOUS_UNION_BRANCH], `ambiguous record value matches branches [...]`: the
     * names of the tied branches, in the order of the message. It is the order of the branches of the union.
     */
    data class AmbiguousBranches(val branches: List<String>) : DiagnosticData

    /**
     * The payload of [DiagnosticCodes.R_UNRESOLVED_REFERENCE], `unresolved reference '[name]'`.
     *
     * Deliberate: the suggestions are here and not in a [Suggestions] payload, since the diagnostic keeps its code and
     * its [name]. [name] is enough for an import that resolves the reference, and a replacement of the name is one
     * of [suggestions]. Both apply to one diagnostic.
     */
    data class UnresolvedReference(
        /** The name as the message quotes it, bare or qualified. */
        val name: String,
        /** The candidates of the "did you mean" suffix, in the order of the message. */
        val suggestions: List<String> = emptyList(),
    ) : DiagnosticData
}

/**
 * The tokens of [DiagnosticData.ConflictingDefaults.escapes], one for each escape that the detail of a container poison
 * can name (`docs/specs/composable-defaults-spec.md` §5.4 and §14). A consumer reads which escapes a poison names
 * from them, and not from the detail. They are in this module so that the module that writes them and the module that
 * reads them share one declaration.
 */
object DiagnosticEscapes {
    /**
     * A `reset` at a strictly higher point (`docs/specs/composable-defaults-spec.md` §5.4). The detail names it for
     * every incomparable conflict between two contributors.
     */
    const val RESET_ABOVE = "reset-above"

    /**
     * An authority edge between the two contributors in conflict (`docs/specs/composable-defaults-spec.md` §5.4). The
     * detail names it with [RESET_ABOVE].
     */
    const val AUTHORITY_EDGE = "authority-edge"

    /**
     * The move of one side of a `prepend` or `append` conflict to the opposite plane
     * (`docs/specs/composable-defaults-spec.md` §5.4). The detail names it for such a conflict between two
     * contributors, with [RESET_ABOVE] and [AUTHORITY_EDGE]. It does not name it for seeds or plain values, which have
     * no plane.
     */
    const val OPPOSITE_PLANE = "opposite-plane"

    /**
     * A different specificity rank for one of two rules of one contributor that tie at one specificity
     * (`docs/specs/composable-defaults-spec.md` §5.4). [AUTHORITY_EDGE] does not apply there, since an authority edge
     * joins two contributors. Today the composition names only this escape for such a tie. A [RESET_ABOVE] at a
     * strictly higher point dissolves it too, and so does [OPPOSITE_PLANE] for a tie of prepends or appends.
     */
    const val SPECIFICITY_RANK = "specificity-rank"
}
