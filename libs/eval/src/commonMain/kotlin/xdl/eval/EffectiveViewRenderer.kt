package xdl.eval

import xdl.data.ast.headText

/**
 * The indent step of `:xdl-format`, `INDENT` in its `Doc.kt`, so that the formatter leaves the view unchanged.
 *
 * Deliberate: it is a copy and not a reference, since `:xdl-eval` does not depend on `:xdl-format`
 * (`docs/specs/effective-view.md` §3.3).
 */
private const val INDENT_UNIT = 2

/** The line width of `:xdl-format`, `Formatter.DEFAULT_WIDTH`, a copy for the reason at [INDENT_UNIT]. */
private const val WIDTH = 100

/**
 * The effective view: the text of an [EffectiveDefinition] as a `.xdl` document. Each provenance fact is in a
 * [ProvenanceSpan] at its offsets in the text (`docs/specs/effective-view.md` §3, its gates in §3.7).
 */
object EffectiveViewRenderer {
    /**
     * The view of [definition], with [head] as its head. [head] is the spelling of the root's block name that resolves
     * at the top level, which the caller gives (`docs/specs/effective-view.md` §3.1).
     */
    fun render(definition: EffectiveDefinition, head: String = definition.blockName): RenderedEffectiveView {
        val out = Out()
        out.text(head)
        out.text(" ")
        writeRecordBody(out, definition.record, 0)
        out.text("\n")
        return RenderedEffectiveView(out.sb.toString(), out.spans)
    }
}

/**
 * The state of one rendering, to which each writer of the view appends its text and its spans. It tracks the column
 * in [col] as `Renderer` in `:xdl-format` tracks it, for the test of whether a plain container fits in [WIDTH].
 */
private class Out {
    val sb = StringBuilder()
    var col = 0
    val spans = mutableListOf<ProvenanceSpan>()

    val pos: Int get() = sb.length

    fun text(s: String) {
        sb.append(s)
        col += s.length
    }

    /**
     * Writes a line break and [indent] spaces. Every line break of the view is unconditional. Only the form of a plain
     * container, flat or broken, depends on the width. Its writer tests whether the flat form fits before it writes any
     * of the container ([writePlainListLiteral]).
     */
    fun newline(indent: Int) {
        sb.append('\n')
        repeat(indent) { sb.append(' ') }
        col = indent
    }
}

// region Records and properties
private fun EffectiveRecord.liveProperties(): List<EffectiveProperty> = properties.filter { it.value !is EffectivePoison }
private fun EffectiveRecord.poisonedProperties(): List<EffectiveProperty> = properties.filter { it.value is EffectivePoison }
private fun EffectiveRecord.hasVisibleContent(): Boolean = liveProperties().isNotEmpty() || activeExtensions.isNotEmpty()

/**
 * Writes the block of [record] at [indent]. It does not write a poisoned property, and records a
 * [ProvenanceSpan.Poison] for it at this `{` (`docs/specs/effective-view.md` §3.6). It writes every block of the view
 * but the block of a rule, which [writeRulePropertiesBody] writes.
 *
 * For [ambient], see [ambientProvenance].
 */
private fun writeRecordBody(out: Out, record: EffectiveRecord, indent: Int, ambient: CompositionOrigin? = null) {
    val live = record.liveProperties()
    val bracePos = out.pos
    if (!record.hasVisibleContent()) {
        out.text("{}")
    } else {
        out.text("{")
        val childIndent = indent + INDENT_UNIT
        val scope = ScopeLookup(record.type)
        for (p in live) {
            out.newline(childIndent)
            writeProperty(out, p, childIndent, ambient, scope)
        }
        for (ext in record.activeExtensions) {
            out.newline(childIndent)
            writeExtensionActivation(out, ext, childIndent, ambient)
        }
        out.newline(indent)
        out.text("}")
    }
    for (p in record.poisonedProperties()) {
        val poison = p.value as EffectivePoison
        out.spans += ProvenanceSpan.Poison(bracePos, bracePos + 1, p.name, poison.contributors, poison.detail, poison.escapes)
    }
}

/**
 * Writes [ext] as a property whose name is its block name and whose value is its block, the syntax that activates it.
 * Records a [ProvenanceSpan.Extension] at the block name, with config's activation site ([sourceExtensionOffsets]) and
 * the [ActivationOrigin]s of the rules that activate it (`docs/specs/effective-view.md` §3.2). An activation origin is
 * an offset in its rule's document, which [ambient] does not change.
 */
private fun writeExtensionActivation(out: Out, ext: EffectiveExtension, indent: Int, ambient: CompositionOrigin? = null) {
    val nameStart = out.pos
    out.text(ext.blockName)
    val nameEnd = out.pos
    val (configLoc, configEndLoc) = sourceExtensionOffsets(ext, ambient)
    val declared = (ext.record.type as? ResolvedExtension)
        ?.takeIf { it.declaredNameAt >= 0 && it.declaredIn.isNotEmpty() }
        ?.let { DeclarationSite(it.declaredIn, it.declaredNameAt, it.declaredNameAt + it.qname.last.length) }
    out.spans += ProvenanceSpan.Extension(nameStart, nameEnd, configLoc, configEndLoc, ext.activationOrigins, declared)
    out.text(" ")
    writeRecordBody(out, ext.record, indent, ambient)
}

/**
 * The range of [ext]'s block name in the source document of the view, or `-1 to -1`
 * (`docs/specs/effective-view.md` §3.5).
 */
private fun sourceExtensionOffsets(ext: EffectiveExtension, ambient: CompositionOrigin?): Pair<Int, Int> =
    if (ext.nameLoc >= 0 && (ambient == null || ambient == CompositionOrigin.Config)) ext.nameLoc to ext.nameEndLoc else -1 to -1

/**
 * Writes [property] and records its [ProvenanceSpan.Property], whose provenance [ambientProvenance] gives under
 * [ambient].
 */
private fun writeProperty(
    out: Out,
    property: EffectiveProperty,
    indent: Int,
    ambient: CompositionOrigin? = null,
    scope: ScopeLookup = ScopeLookup(null),
) {
    val nameStart = out.pos
    out.text(property.name)
    val nameEnd = out.pos
    val branch = if (property.type is ResolvedUnion) renderTypeName(property.value.type) else null
    val reframed = ambientProvenance(property.provenance, ambient)
    val (sourceLoc, sourceEndLoc) = sourcePropertyOffsets(property, reframed)
    out.spans += ProvenanceSpan.Property(
        nameStart, nameEnd, reframed, branch, sourceLoc, sourceEndLoc, scope.declarationOf(property.name),
    )
    out.text(" ")
    writePropertyValue(out, property, indent, ambient)
}

/**
 * The range of [property]'s name in the source document of the view, or `-1 to -1`, by the provenance
 * [reframed] of its span (`docs/specs/effective-view.md` §3.5).
 */
private fun sourcePropertyOffsets(property: EffectiveProperty, reframed: Provenance): Pair<Int, Int> =
    if (reframed == Provenance.Config) property.nameLoc to property.nameEndLoc else -1 to -1

/**
 * The provenance in the span of a property, given its provenance in the tree, [provenance], and [ambient]
 * (`docs/specs/effective-view.md` §3.4). [ambient] is the origin of the nearest enclosing element or entry of a
 * composed value, null outside any. [writeComposedListLiteral] and [writeComposedMapLiteral] set it for each child,
 * and the writers of a record, a property or a plain container pass it down.
 *
 * TODO: Give a [Provenance.Preset] under a contribution that carries a preset, as `docs/specs/presets-spec.md` §7
 * requires and as `recordLeafProvenance` should too. Today this function gives such a property the contribution's
 * [Provenance.UserDefault], while the suffix of the element that holds it names the preset.
 */
private fun ambientProvenance(provenance: Provenance, ambient: CompositionOrigin?): Provenance {
    if (provenance != Provenance.Config) return provenance
    val contribution = ambient as? CompositionOrigin.Contribution ?: return provenance
    return contribution.scope
        ?.let { Provenance.UserDefault(it, contribution.documentName, contribution.loc, contribution.endLoc, contribution.layer) }
        ?: Provenance.Composed
}

private fun writePropertyValue(out: Out, property: EffectiveProperty, indent: Int, ambient: CompositionOrigin? = null) {
    val value = property.value
    if (value is EffectiveList && (value.type as? ResolvedList)?.element == ResolvedDefaultRule) {
        writeDefaultsRuleList(out, value, indent)
        return
    }
    if (value is EffectiveMap && (value.type as? ResolvedMap)?.value == ResolvedDefaultRule) {
        writeDefaultsRuleMap(out, value, indent)
        return
    }
    writeValueAt(out, value, indent, unionSlot = property.type is ResolvedUnion, ambient = ambient)
}
// endregion

// region Defaults rules
/**
 * Writes a `[default]` list (`docs/specs/defaults-as-typed-data.md` §3.2), each rule as its head as written and the
 * block of its properties (`docs/specs/effective-view.md` §3.2).
 */
private fun writeDefaultsRuleList(out: Out, list: EffectiveList, indent: Int) {
    if (list.elements.isEmpty()) {
        out.text("[]")
        return
    }
    out.text("[")
    val childIndent = indent + INDENT_UNIT
    for (element in list.elements) {
        val entry = element as EffectiveDefaultsEntry
        writeRuleDoc(out, entry.doc, childIndent)
        out.newline(childIndent)
        out.text(entry.head.headText())
        out.text(" ")
        writeRulePropertiesBody(out, entry.properties, childIndent, ScopeLookup(entry.ownerScope as? ResolvedType))
        out.text(",")
    }
    out.newline(indent)
    out.text("]")
}

/**
 * Writes the `///` doc of a rule above it (`docs/specs/presets-spec.md` §13), as `docComment` in `:xdl-format`'s
 * `XdlPrinter.kt` writes it. Its code is a copy of that code, for the reason at [INDENT_UNIT].
 */
private fun writeRuleDoc(out: Out, doc: String?, indent: Int) {
    if (doc == null) return
    for (line in doc.split('\n')) {
        out.newline(indent)
        out.text(if (line.isEmpty()) "///" else "/// $line")
    }
}

/**
 * Writes a `[String: default]` map of presets as [writeDefaultsRuleList] writes a list, each rule after the literal of
 * its key. It quotes a key written in the configuration as a bare identifier (`docs/specs/effective-view.md` §3.2).
 */
private fun writeDefaultsRuleMap(out: Out, map: EffectiveMap, indent: Int) {
    if (map.entries.isEmpty()) {
        out.text("[:]")
        return
    }
    out.text("[")
    val childIndent = indent + INDENT_UNIT
    for (entry in map.entries) {
        val rule = entry.value as EffectiveDefaultsEntry
        writeRuleDoc(out, rule.doc, childIndent)
        out.newline(childIndent)
        out.text(CompositionRendering.mapKeyLiteral(entry.key))
        out.text(": ")
        out.text(rule.head.headText())
        out.text(" ")
        writeRulePropertiesBody(out, rule.properties, childIndent, ScopeLookup(rule.ownerScope as? ResolvedType))
        out.text(",")
    }
    out.newline(indent)
    out.text("]")
}

/**
 * Writes the block of a rule's [properties] as [writeRecordBody] writes the block of a record, with no ambient.
 *
 * Deliberate: it does not wrap the properties in an [EffectiveRecord] for [writeRecordBody], since a rule carries no
 * activated extensions.
 */
private fun writeRulePropertiesBody(
    out: Out,
    properties: List<EffectiveProperty>,
    indent: Int,
    scope: ScopeLookup = ScopeLookup(null),
) {
    val live = properties.filter { it.value !is EffectivePoison }
    val poisoned = properties.filter { it.value is EffectivePoison }
    val bracePos = out.pos
    if (live.isEmpty()) {
        out.text("{}")
    } else {
        out.text("{")
        val childIndent = indent + INDENT_UNIT
        for (p in live) {
            out.newline(childIndent)
            writeProperty(out, p, childIndent, scope = scope)
        }
        out.newline(indent)
        out.text("}")
    }
    for (p in poisoned) {
        val poison = p.value as EffectivePoison
        out.spans += ProvenanceSpan.Poison(bracePos, bracePos + 1, p.name, poison.contributors, poison.detail, poison.escapes)
    }
}
// endregion

// region Declared-property lookup
/**
 * The declarations of the properties of one body, which give a written property name its [DeclarationSite]. Each writer
 * of a body builds it once, and asks it once for each property written in the body. A null scope, that of a rule whose
 * trait no scope carries, gives no declaration (`docs/specs/effective-view.md` §4).
 *
 * Deliberate: it scans a body of up to [LINEAR_SCAN_MAX] properties, and indexes a wider one, as the evaluator does;
 * see `LINEAR_SCAN_MAX` in `EvaluatorImpl.kt`. On a record of 50 properties, the scan cost more than the rest of its
 * render, and with the index its cost was within noise (measurement not recorded).
 */
private class ScopeLookup(scope: ResolvedType?) {
    private val declared: List<ResolvedProperty>? = when (scope) {
        is ResolvedRoot -> scope.rootProperties
        is ResolvedExtension -> scope.rootProperties
        is ResolvedRecord -> scope.properties
        else -> null
    }
    private val index: Map<String, ResolvedProperty>? =
        if (declared != null && declared.size > LINEAR_SCAN_MAX) declared.associateBy { it.name } else null

    fun declarationOf(name: String): DeclarationSite? {
        val property = (if (index != null) index[name] else declared?.firstOrNull { it.name == name }) ?: return null
        if (property.declaredAt < 0 || property.declaredIn.isEmpty()) return null
        return DeclarationSite(property.declaredIn, property.declaredAt, property.declaredAt + name.length)
    }
}

/**
 * The width of a body up to which [ScopeLookup] scans, a copy of `LINEAR_SCAN_MAX` in `EvaluatorImpl.kt`, which is
 * private to that file.
 */
private const val LINEAR_SCAN_MAX = 16
// endregion

// region Value dispatch
/**
 * Writes [value] at a value position: a property's value, a list element, a map entry's value, or a child of a
 * composed value. [writeDefaultsRuleList] or [writeDefaultsRuleMap] writes a `[default]` list or a `[String: default]`
 * map instead.
 *
 * [unionSlot] is whether the declared type at this position is a union (`docs/specs/effective-view.md` §3.2). [value]
 * does not carry it, since its type is the branch it resolved to.
 *
 * For [ambient], see [ambientProvenance].
 */
private fun writeValueAt(out: Out, value: EffectiveValue, indent: Int, unionSlot: Boolean, ambient: CompositionOrigin? = null) {
    when (value) {
        is EffectivePrimitive -> out.text(renderPrimitiveLiteral(value.value))
        is EffectiveRecord -> {
            if (unionSlot) {
                out.text((value.type as ResolvedRecord).qname.last)
                out.text(" ")
            }
            writeRecordBody(out, value, indent, ambient)
        }
        is EffectiveList -> writePlainListLiteral(out, value, indent, ambient)
        is EffectiveMap -> writePlainMapLiteral(out, value, indent, ambient)
        is EffectiveComposedList -> {
            val bracketPos = out.pos
            writeComposedListLiteral(out, value, indent)
            attachContainerSidecars(
                out, bracketPos,
                value.removed.map { RemovedItem(CompositionRendering.compactValue(it.value), it.removedBy, it.addedBy) },
                value.windowClip,
            )
        }
        is EffectiveComposedMap -> {
            val bracketPos = out.pos
            writeComposedMapLiteral(out, value, indent)
            attachContainerSidecars(
                out, bracketPos,
                value.removed.map { RemovedItem(CompositionRendering.mapKeyLiteral(it.key), it.removedBy, it.addedBy) },
                value.windowClip,
            )
        }
        is EffectivePoison -> error("a poison value must be filtered by the caller (writeRecordBody / writeComposedMapLiteral) before writeValueAt")
        is EffectiveDefaultsEntry -> error("a rule only ever appears as a [default]-list element, rendered by writeDefaultsRuleList")
        is EffectiveContainerContribution -> writeValueAt(out, value.project(), indent, unionSlot, ambient)
    }
}

private fun attachContainerSidecars(out: Out, bracketPos: Int, removed: List<RemovedItem>, windowClip: WindowClip?) {
    if (removed.isNotEmpty()) out.spans += ProvenanceSpan.Removed(bracketPos, bracketPos + 1, removed)
    if (windowClip != null) out.spans += ProvenanceSpan.Window(bracketPos, bracketPos + 1, windowClip)
}
// endregion

// region Plain lists and maps
/**
 * Writes a plain list, flat when its flat form fits in [WIDTH], else one element per line
 * (`docs/specs/effective-view.md` §3.3).
 *
 * It writes the flat form with no ambient, since the flat form holds no record ([configSourceLiteral]), whose
 * properties are the only ones [ambientProvenance] reframes.
 */
private fun writePlainListLiteral(out: Out, list: EffectiveList, indent: Int, ambient: CompositionOrigin? = null) {
    if (list.elements.isEmpty()) {
        out.text("[]")
        return
    }
    val candidate = configSourceLiteral(list)
    if (candidate != null && out.col + candidate.length <= WIDTH) {
        out.text(candidate)
        return
    }
    val showBranch = CompositionRendering.showsBranchForChildren(list.type)
    out.text("[")
    val childIndent = indent + INDENT_UNIT
    for (element in list.elements) {
        out.newline(childIndent)
        writeValueAt(out, element, childIndent, showBranch, ambient)
        out.text(",")
    }
    out.newline(indent)
    out.text("]")
}

/** The same as [writePlainListLiteral], for a map. */
private fun writePlainMapLiteral(out: Out, map: EffectiveMap, indent: Int, ambient: CompositionOrigin? = null) {
    if (map.entries.isEmpty()) {
        out.text("[:]")
        return
    }
    val candidate = configSourceLiteral(map)
    if (candidate != null && out.col + candidate.length <= WIDTH) {
        out.text(candidate)
        return
    }
    val showBranch = CompositionRendering.showsBranchForChildren(map.type)
    out.text("[")
    val childIndent = indent + INDENT_UNIT
    for (entry in map.entries) {
        out.newline(childIndent)
        out.text(CompositionRendering.mapKeyLiteral(entry.key))
        out.text(": ")
        writeValueAt(out, entry.value, childIndent, showBranch, ambient)
        out.text(",")
    }
    out.newline(indent)
    out.text("]")
}
// endregion

// region Composed lists and maps
/**
 * Writes a composed list as the plain list of its elements after the fold, and records a [ProvenanceSpan.Element] for
 * each element (`docs/specs/effective-view.md` §3.2). It does not write a removed element, and
 * [attachContainerSidecars] reports it.
 *
 * Deliberate: it breaks a list with elements, one element per line with a trailing comma, whatever the width. A plain
 * container is flat when it fits (§3.3).
 *
 * It writes each element with its origin as the ambient, so that the properties of a record a rule contributed report
 * that rule ([ambientProvenance]).
 */
private fun writeComposedListLiteral(out: Out, list: EffectiveComposedList, indent: Int) {
    if (list.elements.isEmpty()) {
        out.text("[]")
        return
    }
    val showBranch = CompositionRendering.showsBranchForChildren(list.type)
    out.text("[")
    val childIndent = indent + INDENT_UNIT
    for (element in list.elements) {
        out.newline(childIndent)
        val start = out.pos
        writeValueAt(out, element.value, childIndent, showBranch, element.provenance.origin)
        val end = out.pos
        out.text(",")
        val (sourceLoc, sourceEndLoc) = sourceElementOffsets(element.value, element.provenance.origin)
        out.spans += ProvenanceSpan.Element(start, end, element.provenance.origin, element.provenance.op, sourceLoc, sourceEndLoc)
    }
    out.newline(indent)
    out.text("]")
}

/**
 * The range of the list element [value] in the source document of the view, or `-1 to -1`
 * (`docs/specs/effective-view.md` §3.5).
 */
private fun sourceElementOffsets(value: EffectiveValue, origin: CompositionOrigin): Pair<Int, Int> =
    if (origin == CompositionOrigin.Config) value.loc to value.endLoc else -1 to -1

/**
 * The range of the value of a map entry, as [sourceElementOffsets] gives a list element's, but only for a primitive
 * [value] (`docs/specs/effective-view.md` §3.5).
 */
private fun sourceEntryOffsets(value: EffectiveValue, origin: CompositionOrigin): Pair<Int, Int> =
    if (origin == CompositionOrigin.Config && value is EffectivePrimitive) value.loc to value.endLoc else -1 to -1

/**
 * The same as [writeComposedListLiteral], for a map, with a [ProvenanceSpan.Entry] for each entry. It does not write a
 * [PoisonedMapEntry], and records a [ProvenanceSpan.Poison] for it at this map's `[` (`docs/specs/effective-view.md`
 * §3.6).
 *
 * An entry with no single origin, whose value is composed (`docs/specs/composable-defaults-spec.md` §6.5), gets no
 * [ProvenanceSpan.Entry], and this function writes its value with no ambient. That value records the spans of its
 * children, and passes each of them its origin.
 */
private fun writeComposedMapLiteral(out: Out, map: EffectiveComposedMap, indent: Int) {
    val clean = map.entries.filterIsInstance<CleanMapEntry>()
    val poisoned = map.entries.filterIsInstance<PoisonedMapEntry>()
    val bracketPos = out.pos
    if (clean.isEmpty()) {
        out.text("[:]")
    } else {
        val showBranch = CompositionRendering.showsBranchForChildren(map.type)
        out.text("[")
        val childIndent = indent + INDENT_UNIT
        for (entry in clean) {
            out.newline(childIndent)
            out.text(CompositionRendering.mapKeyLiteral(entry.key))
            out.text(": ")
            val start = out.pos
            writeValueAt(out, entry.value, childIndent, showBranch, entry.provenance?.origin)
            val end = out.pos
            out.text(",")
            val provenance = entry.provenance
            if (provenance != null) {
                val (sourceLoc, sourceEndLoc) = sourceEntryOffsets(entry.value, provenance.origin)
                out.spans += ProvenanceSpan.Entry(start, end, provenance.origin, provenance.op, entry.overrides, entry.agrees, sourceLoc, sourceEndLoc)
            }
        }
        out.newline(indent)
        out.text("]")
    }
    for (p in poisoned) {
        out.spans += ProvenanceSpan.Poison(bracketPos, bracketPos + 1, CompositionRendering.mapKeyLiteral(p.key), p.contributors, p.detail, p.escapes)
    }
}
// endregion

