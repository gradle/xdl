package xdl.eval

/**
 * One annotation of provenance over the text that [EffectiveViewRenderer] renders, of one of the kinds of
 * `docs/specs/effective-view.md` §4. [start] and [end] are offsets into the rendered text, and never into a document of
 * the configuration or of a rule. A payload with a location in a source document, such as the origin of a contribution,
 * carries the location in its own fields ([CompositionOrigin], [PoisonContributor]).
 *
 * Deliberate: a span is plain data and not JSON, since this module has no serialization. A caller writes the spans into
 * the sidecar of the effective view (§4).
 */
sealed interface ProvenanceSpan {
    val start: Int
    val end: Int

    /** The span of a rendered property name, of the kind `property` in `docs/specs/effective-view.md` §4. */
    data class Property(
        override val start: Int,
        override val end: Int,
        val provenance: Provenance,
        /**
         * The [renderTypeName] of the branch the value resolved to, when the declared type of the property is a
         * [ResolvedUnion], and null otherwise. The text of a union-typed scalar is its literal only, since `.xdl` has
         * no syntax for a branch at a scalar position. The span carries the branch instead. A union-typed record names
         * its branch in the text, such as `Corretto { … }`.
         *
         * Deliberate: it is a rendered string and not the [ResolvedType], so that a span is independent of the
         * registry. The sidecar holds the spans as JSON, and its reader has no registry to build a type from.
         */
        val branch: String? = null,
        /**
         * The start of the property's name in the source document, the document the renderer renders the view from.
         * For a scalar leaf of a merged `[K: Record]` value, it is the start of its value. The renderer sets it only
         * when [provenance] is [Provenance.Config] (`docs/specs/effective-view.md` §3.5), and it is `-1` otherwise.
         */
        val sourceLoc: Int = -1,
        /** The exclusive end of the property's name, or of the leaf's value, or `-1` with [sourceLoc]. */
        val sourceEndLoc: Int = -1,
        /**
         * The declaration of the property in the schema ([DeclarationSite]). It is null when the renderer has no scope
         * to look the property up in. That is the case for a rule whose trait no scope carries
         * (`docs/specs/effective-view.md` §4).
         */
        val declaration: DeclarationSite? = null,
    ) : ProvenanceSpan

    /**
     * The span of an element of an [EffectiveComposedList], at its rendered value, of the kind `element` in
     * `docs/specs/effective-view.md` §4.
     */
    data class Element(
        override val start: Int,
        override val end: Int,
        /** The [ElementProvenance.origin] of the element. */
        val origin: CompositionOrigin,
        /** The [ElementProvenance.op] of the element. */
        val op: CompositionOp,
        /**
         * The start of the element's value in the source document. The renderer sets it only when [origin] is
         * [CompositionOrigin.Config] (`docs/specs/effective-view.md` §3.5), and it is `-1` otherwise.
         */
        val sourceLoc: Int = -1,
        /** The exclusive end of the element's value, or `-1` with [sourceLoc]. */
        val sourceEndLoc: Int = -1,
    ) : ProvenanceSpan

    /**
     * The span of a [CleanMapEntry] of an [EffectiveComposedMap], at its rendered value and not its key, of the kind
     * `entry` in `docs/specs/effective-view.md` §4.
     *
     * There is no span for an entry with no [CleanMapEntry.provenance], a nested fold
     * (`docs/specs/composable-defaults-spec.md` §6.5). The nested [EffectiveComposedList] or [EffectiveComposedMap] has
     * a span for each of its elements.
     */
    data class Entry(
        override val start: Int,
        override val end: Int,
        val origin: CompositionOrigin,
        val op: CompositionOp,
        /** The [CleanMapEntry.overrides] of the entry. */
        val overrides: List<CompositionOrigin> = emptyList(),
        /** The [CleanMapEntry.agrees] of the entry. */
        val agrees: List<CompositionOrigin> = emptyList(),
        /**
         * The start of the value in the source document (`docs/specs/effective-view.md` §3.5). The renderer sets it
         * only when [origin] is [CompositionOrigin.Config] and the value is a scalar, and it is `-1` otherwise.
         */
        val sourceLoc: Int = -1,
        /** The exclusive end of the value, or `-1` with [sourceLoc]. */
        val sourceEndLoc: Int = -1,
    ) : ProvenanceSpan

    /**
     * The span of the elements or the entries that a `remove` dropped from a container, of the kind `removed` in
     * `docs/specs/effective-view.md` §4. Only this span has them, since `.xdl` has no syntax for a value that a
     * `remove` dropped. It spans the opening `[` of the container, one character, as [Window] does.
     */
    data class Removed(
        override val start: Int,
        override val end: Int,
        val items: List<RemovedItem>,
    ) : ProvenanceSpan

    /**
     * The span of the window of the seals of a container ([WindowClip]), of the kind `window` in
     * `docs/specs/effective-view.md` §4. It spans the opening `[` of the container, as [Removed] does.
     */
    data class Window(
        override val start: Int,
        override val end: Int,
        val clip: WindowClip,
    ) : ProvenanceSpan

    /**
     * The span of the rendered block name of an activated extension, of the kind `extension` in
     * `docs/specs/effective-view.md` §4.
     */
    data class Extension(
        override val start: Int,
        override val end: Int,
        /**
         * The start of the configuration's activation, such as the name `dependencies`, in the source document
         * (`docs/specs/effective-view.md` §3.5). The renderer sets it only when the activation is written in the
         * configuration outside every contribution of a rule, and it is `-1` otherwise.
         */
        val configLoc: Int = -1,
        /** The exclusive end of the configuration's activation, or `-1` with [configLoc]. */
        val configEndLoc: Int = -1,
        /**
         * The rules that activated the extension, several when several rules mention it
         * ([EffectiveExtension.activationOrigins]). It is empty when only the configuration activated it.
         */
        val activators: List<ActivationOrigin> = emptyList(),
        val declaration: DeclarationSite? = null,
    ) : ProvenanceSpan

    /**
     * The span of a property whose value is poisoned, or of a [PoisonedMapEntry], which the text leaves out, of the
     * kind `poison` in `docs/specs/effective-view.md` §4. The span is at the opening `{` of the enclosing record, or at
     * the opening `[` of the enclosing [EffectiveComposedMap] (§3.6).
     */
    data class Poison(
        override val start: Int,
        override val end: Int,
        /** The name of the property, or the literal of the key. */
        val omitted: String,
        val contributors: List<PoisonContributor>,
        val detail: String,
        val escapes: List<String> = emptyList(),
    ) : ProvenanceSpan
}

/**
 * Where the schema declares a rendered name (`docs/specs/effective-view.md` §4). No other payload has it.
 * [Provenance.SchemaDefault] has no location, and the origin of a [Provenance.Config] or a [Provenance.UserDefault]
 * names who set the value, not where the schema declares it. The renderer emits it for each property and activated
 * extension whose declaration it finds, whatever the provenance.
 *
 * [loc] and [endLoc] are the range of the property's name, or of the type name of an extension, such as
 * `HotReloadExtension` ([ResolvedExtension.declaredNameAt]). They are not [ResolvedExtension.declaredAt], the
 * `extension` keyword or the `closed` before it, where the registry reports a collision.
 */
data class DeclarationSite(val documentName: String, val loc: Int, val endLoc: Int)

/**
 * An element or a key that a `remove` dropped; see [ProvenanceSpan.Removed]. [display] is the dropped value of a list,
 * or the dropped key of a map. The renderer writes it as the `removed:` lines of the dump write it
 * ([CompositionRendering.compactValue], [CompositionRendering.mapKeyLiteral]).
 */
data class RemovedItem(val display: String, val removedBy: CompositionOrigin, val addedBy: CompositionOrigin)

/**
 * What [EffectiveViewRenderer.render] returns: the canonical `.xdl` [text] of the effective view, and its [spans],
 * whose offsets are into [text] (`docs/specs/effective-view.md` §3).
 */
data class RenderedEffectiveView(val text: String, val spans: List<ProvenanceSpan>)
