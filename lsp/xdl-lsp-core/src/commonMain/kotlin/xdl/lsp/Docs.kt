package xdl.lsp

// The Markdown that a hover or a completion item shows for the `///` docs of a schema or a preset. The region
// "Defaults in effect" holds the section of a hover that lists the defaults that reach a scope.

import xdl.eval.CompositionRendering
import xdl.eval.DefaultsCell
import xdl.eval.EffectiveAssociation
import xdl.eval.EffectiveContainerContribution
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectivePoison
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveSequence
import xdl.eval.EffectiveValue
import xdl.eval.ListComposedCell
import xdl.eval.MapComposedCell
import xdl.eval.PoisonedCell
import xdl.eval.RecordPresenceCell
import xdl.eval.ResolvedDefault
import xdl.eval.UnionCell
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderTypeName
import xdl.lsp.protocol.*
import xdl.schema.ast.DocComment

// region Doc comments
fun markdownHover(markdown: String?, range: Range): Hover? =
    markdown?.let { Hover(MarkupContent(MarkupKind.MARKDOWN, it), range) }

/**
 * The Markdown of a hover: [title], then the text of [docs] ([joinDocs]), in which [links] makes a link of each
 * resolved doc reference (`docs/specs/xdls-doc-references.md` §5).
 */
fun formatHover(title: String, docs: List<DocComment>, links: DocLinks? = null): String =
    if (docs.isEmpty()) title else "$title\n\n" + (links?.linkify(joinDocs(docs)) ?: joinDocs(docs))

/**
 * The text of [docs] as a hover or a completion item shows it, with the policy of [sanitizeDocMarkdown] applied. An
 * empty `///` line inside a run stays an empty line, which Markdown shows as a paragraph break.
 */
fun joinDocs(docs: List<DocComment>): String =
    sanitizeDocMarkdown(docs.joinToString("\n") { it.text.trim() })

/**
 * Sets the documentation of this item to the Markdown of [docs] ([joinDocs]), when [docs] is not empty.
 *
 * Deliberate: the documentation has no links, where a hover has them ([formatHover]). See
 * `docs/specs/xdls-doc-references.md` §5.
 */
fun CompletionItem.applyDocs(docs: List<DocComment>) {
    if (docs.isEmpty()) return
    documentation = eitherForRight(MarkupContent(MarkupKind.MARKDOWN, joinDocs(docs)))
}

/**
 * Sets the documentation of this item to the Markdown of [doc], sanitized ([sanitizeDocMarkdown]), when [doc] is not
 * null or empty. [doc] is the text of a doc held as a string, such as the doc of a preset
 * ([xdl.defaults.PresetLayer.doc], `docs/specs/presets-spec.md` §13).
 *
 * TODO: Set no documentation for a [doc] of only whitespace. Today such a doc becomes the documentation of the item,
 * which then shows an empty doc.
 */
fun CompletionItem.applyDoc(doc: String?) {
    if (doc.isNullOrEmpty()) return
    documentation = eitherForRight(MarkupContent(MarkupKind.MARKDOWN, sanitizeDocMarkdown(doc)))
}
// endregion

// region Defaults in effect
/**
 * [base], followed by a "Defaults in effect" section. The section has a line for each cell of [cells] that has a
 * value to show ([renderDefaultsCellLine]), sorted by property name. [cells] are the defaults of the rules of the
 * composed layers that reach the scope of the hover, a root, a record or an extension.
 *
 * A poisoned cell and a composed cell have a line too. Such a cell is what the reader of a hover most needs to see.
 *
 * [layerPreset] is set when [cells] are the cells of one preset before its activation, such as those of
 * [xdl.defaults.PresetLayer.environment]. The activation of a preset stamps the preset's name on its cells
 * (`docs/specs/presets-spec.md` §7), and these cells come before it. They carry no name, but for a cell that a
 * reference to another preset brought in, which carries the name of that preset (§14). A cell with no name takes
 * [layerPreset], and its line names the preset and not the ambient defaults. A cell with a name keeps it, by the rule
 * of §14.
 *
 * Deliberate: the function takes the preset's name from [layerPreset], and does not stamp it on the cells, since a
 * [xdl.eval.DefaultsEnvironment] is immutable.
 */
fun withDefaultsSection(base: String, cells: Map<String, DefaultsCell>, layerPreset: String? = null): String {
    val rendered = cells.entries
        .sortedBy { it.key }
        .mapNotNull { (name, cell) -> renderDefaultsCellLine(name, cell, layerPreset) }
    if (rendered.isEmpty()) return base
    return "$base\n\n---\nDefaults in effect:\n${rendered.joinToString("\n")}"
}

/**
 * The line of [name]'s [cell] in the section of [withDefaultsSection], or null for a [RecordPresenceCell], which holds
 * no value. The leaves of that record are cells of their own.
 */
private fun renderDefaultsCellLine(name: String, cell: DefaultsCell, layerPreset: String? = null): String? = when (cell) {
    is ResolvedDefault -> {
        val rendered = renderDefaultValueCompact(cell.value)
        valueLine(name, rendered, cell.documentName, cell.layer, cell.preset ?: layerPreset)
    }
    is UnionCell -> {
        val branch = renderTypeName(cell.branch)
        val rendered = cell.scalarValue?.let { "$branch ${renderDefaultValueCompact(it)}" } ?: branch
        valueLine(name, rendered, cell.documentName, cell.layer, cell.preset ?: layerPreset)
    }
    is ListComposedCell -> contributionCountLine(name, cell.origins.size)
    is MapComposedCell -> contributionCountLine(name, cell.origins.size)
    is PoisonedCell ->
        "- `$name` — ⚠ conflicting defaults (${cell.contributors.joinToString(" vs ") { it.label }})"
    is RecordPresenceCell -> null
}

private fun valueLine(name: String, rendered: String, documentName: String, layer: String, preset: String?): String =
    "- `$name = $rendered` — from `${renderOrigin(documentName, layer, preset)}`"

private fun contributionCountLine(name: String, contributions: Int): String =
    "- `$name` = [$contributions ${CompositionRendering.contributionWord(contributions)}]"

/**
 * The name of the file of [documentName], without its path, as a hover names a contributing document. It is public,
 * so that the modules that depend on this one name such a document the same way.
 */
fun docBasename(documentName: String): String = documentName.substringAfterLast('/')

/**
 * The origin of a contribution as a hover names it, such as `checkstyle.xdl (plugin defaults)`. It is the file name of
 * [documentName] ([docBasename]), with a suffix that names [layer] and the preset, if any. With a preset, the suffix
 * reads `(<layer> preset '<preset>')`, as the provenance of a preset does (`docs/specs/presets-spec.md` §7).
 *
 * Deliberate: it takes the three fields, and not a [ResolvedDefault], so that a [UnionCell], which carries the same
 * fields, names its origin the same way.
 */
fun renderOrigin(documentName: String, layer: String, preset: String? = null): String {
    val base = docBasename(documentName)
    return when {
        // Deliberate: a name with a parenthetical is a label, such as `com.example.plugin (plugin defaults)`, and takes
        // no suffix. A suffix would repeat its layer.
        base.contains('(') -> base
        // This branch names a preset in every layer, the settings layer included, since the name says which preset set
        // the value.
        preset != null -> "$base ($layer preset '$preset')"
        // The file name of a settings document reads clearly with no suffix.
        layer == "settings" -> base
        else -> "$base ($layer defaults)"
    }
}

/**
 * The value of a default on one line: the literal of a primitive, or a placeholder for a compound value. The value of
 * a [ResolvedDefault] is a primitive. [UnionCell.scalarValue] is a primitive too, or a list or a map for a list or a
 * map branch of the union. No default holds the other cases of [EffectiveValue], whose arms cover the sealed type.
 */
fun renderDefaultValueCompact(value: EffectiveValue): String = when (value) {
    is EffectivePrimitive -> renderPrimitiveLiteral(value.value)
    is EffectiveSequence, is EffectiveAssociation -> "[…]"
    is EffectiveRecord -> "{…}"
    is EffectiveDefaultsEntry -> "{…}"
    is EffectiveContainerContribution -> "[…]"
    is EffectivePoison -> "(conflict)"
}
// endregion
