package xdl.eval

/**
 * The parts of the dump format of a composed value (`docs/specs/composable-defaults-spec.md` §8), each a row or a part
 * of one, with no indentation. [EffectiveDefinitionDumper] puts them into its indented tree. It descends into nested
 * values, and aligns the `removed:` rows. The object is public so that another module writes a composed value with
 * the same code, in each of its views.
 */
object CompositionRendering {

    /**
     * The label of [provenance] in the line of a property, `<name>: <Type> = <value> (<label>)`
     * (`docs/specs/composable-defaults-spec.md` §8).
     */
    fun provenanceLabel(provenance: Provenance): String = when (provenance) {
        Provenance.SchemaDefault -> "default"
        Provenance.Config -> "config"
        is Provenance.UserDefault -> "${provenance.layer} default for ${renderScopeLabel(provenance.source)}"
        Provenance.Composed -> "composed"
        is Provenance.Preset -> "${provenance.layer} preset '${provenance.name}' for ${renderScopeLabel(provenance.source)}"
    }

    /**
     * The suffix of a child of a composed value, `<origin>[, <layer>][ preset '<name>']`, in the grammar of
     * `docs/specs/composable-defaults-spec.md` §8, where config has no layer. It writes the preset clause when
     * [CompositionOrigin.Contribution.preset] is set (`docs/specs/presets-spec.md` §7). Unlike the preset label of
     * [provenanceLabel], it names no scope.
     *
     * [renderDoc] maps the document name of a contribution, for a caller that writes another form of it, such as a
     * base name. The dump writes it unchanged.
     *
     * Deliberate: the map is a parameter, and not a rewrite of the returned text by the caller. Only this function,
     * which writes the grammar of the suffix, then places the document name in the suffix.
     */
    fun originSuffix(origin: CompositionOrigin, renderDoc: (String) -> String = { it }): String = when (origin) {
        CompositionOrigin.Config -> "config"
        is CompositionOrigin.Contribution -> {
            val base = "${renderDoc(origin.documentName)}, ${origin.layer}"
            origin.preset?.let { "$base preset '$it'" } ?: base
        }
    }

    /**
     * The suffix of [entry], a map entry of a composed value: its origin, then the `overrides` and `; also` clauses of
     * `docs/specs/composable-defaults-spec.md` §8 and §12.3. Null when [entry] has no single origin, as when its value
     * is composed. [renderDoc] is that of [originSuffix].
     */
    fun entrySuffix(entry: CleanMapEntry, renderDoc: (String) -> String = { it }): String? {
        val provenance = entry.provenance ?: return null
        return buildString {
            append(originSuffix(provenance.origin, renderDoc))
            if (entry.overrides.isNotEmpty()) {
                append("; overrides ").append(entry.overrides.joinToString(", ") { originSuffix(it, renderDoc) })
            }
            for (agreeing in entry.agrees) {
                append("; also ").append(originSuffix(agreeing, renderDoc))
            }
        }
    }

    /**
     * The `(poisoned: <a> vs <b>)` marker of a poisoned leaf ([EffectivePoison]) or map entry ([PoisonedMapEntry]),
     * which names only the contributors. The detail is in the located error that the poison raises
     * (`docs/specs/composable-defaults-spec.md` §8).
     */
    fun inlinePoison(contributors: List<PoisonContributor>): String =
        "(poisoned: " + contributors.joinToString(" vs ") { it.label } + ")"

    /**
     * The plain [value] in one line. It serves a `removed:` row, and a plain container that is a child of a composed
     * value, such as `kotlin: ["k"]` in `docs/specs/composable-defaults-spec.md` §8. It writes a record as `{...}`.
     *
     * @throws IllegalStateException when [value] is composed, a rule ([EffectiveDefaultsEntry]) or a container written
     *   in a rule body ([EffectiveContainerContribution]). The caller writes a composed value itself.
     */
    fun compactValue(value: EffectiveValue): String = when (value) {
        is EffectivePrimitive -> renderPrimitiveLiteral(value.value)
        is EffectiveList -> "[" + value.elements.joinToString(", ") { compactValue(it) } + "]"
        is EffectiveMap -> "{" + value.entries.joinToString(", ") { "${compactValue(it.key)}: ${compactValue(it.value)}" } + "}"
        is EffectiveRecord -> "{...}"
        is EffectivePoison -> inlinePoison(value.contributors)
        is EffectiveDefaultsEntry -> error("a rule only ever appears as a [default]-list element")
        is EffectiveContainerContribution ->
            error("a written container contribution only ever appears as a rule-body property value, never inside a composed sidecar")
        is EffectiveComposedList, is EffectiveComposedMap ->
            error("compactValue is only ever called on an already-plain (non-composed) value")
    }

    /**
     * The literal of the map key [key].
     *
     * @throws ClassCastException when [key] is not an [EffectivePrimitive], which every evaluated map key is
     *   (`docs/specs/map-key-types.md` §1).
     */
    fun mapKeyLiteral(key: EffectiveValue): String = renderPrimitiveLiteral((key as EffectivePrimitive).value)

    /**
     * The rest of the line of [value], a child of a composed value, after its `<label>: `
     * (`docs/specs/composable-defaults-spec.md` §8). A composed value takes no [suffix], since a fold has no single
     * origin.
     *
     * No arm ends the line. The caller ends it, and writes the children of a composed value or a record below it,
     * indented.
     *
     * [showType] is whether the container shows the branch of each child ([showsBranchForChildren]). Only a primitive
     * and a plain container read it, since the header of a composed value and the line of a record name the type.
     *
     * @throws IllegalStateException when [value] is a rule ([EffectiveDefaultsEntry]) or a container written in a rule
     *   body ([EffectiveContainerContribution]).
     */
    fun composedValueTail(value: EffectiveValue, suffix: String?, showType: Boolean = false): String = when {
        value is EffectiveComposedList || value is EffectiveComposedMap ->
            "${renderTypeName(value.type)} (composed)"
        value is EffectivePrimitive -> buildString {
            if (showType) append(renderTypeName(value.type)).append(" = ")
            append(renderPrimitiveLiteral(value.value))
            appendParenSuffix(suffix)
        }
        value is EffectiveList || value is EffectiveMap -> buildString {
            if (showType) append(renderTypeName(value.type)).append(" = ")
            append(compactValue(value))
            appendParenSuffix(suffix)
        }
        value is EffectiveRecord -> buildString {
            append(renderTypeName(value.type))
            appendParenSuffix(suffix)
        }
        value is EffectivePoison -> inlinePoison(value.contributors)
        else -> error("a rule only ever appears as a [default]-list element")
    }

    private fun StringBuilder.appendParenSuffix(suffix: String?) {
        if (suffix != null) append(" (").append(suffix).append(")")
    }

    /**
     * The `window:` rows of the [WindowClip] of a fold, a `floored at` row then a `locked at` row
     * (`docs/specs/composable-defaults-spec.md` §12.13). It writes both when a `restrict` sits above a `reset`, a
     * clean resolution of §5.4 that clips contributions on both sides.
     * [renderDoc] is that of [originSuffix].
     */
    fun windowClipLines(clip: WindowClip, renderDoc: (String) -> String = { it }): List<String> {
        val rows = mutableListOf<String>()
        clip.floorOrigin?.let {
            rows += "window: floored at ${originSuffix(it, renderDoc)} ('reset') — " +
                "${clip.unobservedBelow} ${contributionWord(clip.unobservedBelow)} below unobserved"
        }
        clip.lockOrigin?.let {
            rows += "window: locked at ${originSuffix(it, renderDoc)} ('restrict') — " +
                "${clip.unobservedAbove} ${contributionWord(clip.unobservedAbove)} above unobserved"
        }
        return rows
    }

    /** The noun after a count of contributions to a composed value. */
    fun contributionWord(count: Int): String = if (count == 1) "contribution" else "contributions"

    /**
     * Whether the children of a container of [containerType] show the branch each resolved to
     * (`docs/specs/composable-defaults-spec.md` §8).
     */
    fun showsBranchForChildren(containerType: ResolvedType?): Boolean = when (containerType) {
        is ResolvedList -> containerType.element is ResolvedUnion
        is ResolvedMap -> containerType.value is ResolvedUnion
        else -> false
    }
}
