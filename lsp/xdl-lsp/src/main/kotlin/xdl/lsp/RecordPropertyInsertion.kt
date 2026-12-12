package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import xdl.data.ast.ConfigFile
import xdl.data.ast.PropertyAssignment
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveList
import xdl.eval.EffectiveMap
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.children
import xdl.text.SourceMap

/**
 * The edits of the quick fixes that insert a property `name value` into a body of the configuration. [ownerFor] finds
 * the record of the tree whose range is that of a diagnostic, and [insertProperty] inserts into its body. It also
 * builds the [WorkspaceEdit] of a range ([replaceSpan]) and the [CodeAction] of an edit ([quickFix]) of every quick
 * fix.
 */
internal object RecordPropertyInsertion {

    /**
     * The record of [value] whose range is [loc] to [endLoc], the range of a diagnostic in this document. It descends
     * the properties and the active extensions of a record. Of a list or a map, it descends only what is written in the
     * configuration (`configOriginOnly = true`). An element of a rule has offsets in the rule's document instead. It
     * does not enter a rule body, the only place of a rule's container as written, and never projects one
     * (`projectContainerContribution = false`).
     *
     * TODO: Skip the value of a ghost property ([isGhost]), as `docs/specs/effective-view.md` §8.2 requires. Today it
     * descends that value. A record that a rule placed there can have offsets in the rule's document equal to the
     * range of the diagnostic. It then matches in place of the written record, and [MissingPropertyQuickFix] offers no
     * fix.
     */
    fun findRecordByRange(value: EffectiveValue, loc: Int, endLoc: Int): EffectiveRecord? = when (value) {
        is EffectiveRecord -> {
            if (value.loc == loc && value.endLoc == endLoc) value
            else value.properties.firstNotNullOfOrNull { findRecordByRange(it.value, loc, endLoc) }
                ?: value.activeExtensions.firstNotNullOfOrNull { findRecordByRange(it.record, loc, endLoc) }
        }
        else -> value.children(projectContainerContribution = false, configOriginOnly = true)
            .firstNotNullOfOrNull { findRecordByRange(it, loc, endLoc) }
    }

    /**
     * The record of [definition] whose range is that of [diagnostic] ([findRecordByRange]), or null when none is. The
     * quick fixes at a use in the configuration start from it.
     */
    fun ownerFor(definition: EffectiveDefinition, diagnostic: Diagnostic, sourceMap: SourceMap): EffectiveRecord? {
        val rangeStart = sourceMap.offsetOfLspPosition(diagnostic.range.start)
        val rangeEnd = sourceMap.offsetOfLspPosition(diagnostic.range.end)
        return findRecordByRange(definition.record, rangeStart, rangeEnd)
    }

    /**
     * The start of the range in which a cursor reaches the record at [loc] to [endLoc]. For the direct value of a
     * property or the body of an extension, it is the start of the name, as in `r {}` or `deps {}`. The `{}` of a
     * record on one line is a small range for a cursor. A record in a list or a map has no head, and its range starts
     * at [loc], apart from its siblings. So does a top-level body.
     *
     * Deliberate: below a record, it descends with [EffectiveValue.children], and not with an arm for each of
     * `EffectiveList` and `EffectiveMap`. Those arms would stop at a composed container or at a rule's container as
     * written. A record in one would then get no fix. It leaves out the elements and entries of a rule, as
     * [findRecordByRange] does.
     */
    fun headStartFor(root: EffectiveValue, loc: Int, endLoc: Int): Int {
        fun isTarget(value: EffectiveValue) = value.loc == loc && value.endLoc == endLoc
        fun search(value: EffectiveValue): Int? {
            if (loc < value.loc || endLoc > value.endLoc) return null
            when (value) {
                is EffectiveRecord -> {
                    for (prop in value.properties) {
                        if (isTarget(prop.value) && prop.loc >= 0) return prop.loc
                        search(prop.value)?.let { return it }
                    }
                    for (ext in value.activeExtensions) {
                        if (isTarget(ext.record) && ext.hasWrittenName) return ext.nameLoc
                        search(ext.record)?.let { return it }
                    }
                }
                else -> value.children(configOriginOnly = true).forEach { child ->
                    search(child)?.let { return it }
                }
            }
            return null
        }
        return search(root) ?: loc
    }

    /**
     * The edit that inserts `propName value` into the body of [owner], or null when its braces are not found in [text].
     * The edit depends on the shape of the body:
     *
     * - for an empty body, it replaces the braces with a body of one indented line, and leaves no stray space, as in
     *   `t { dependencies { } }`;
     * - for a body on several lines, it inserts a line before the `}`;
     * - for a body on one line, as `c { name "x" }`, it appends `, propName value` after the last item, and the body
     *   stays on one line. A comma separates two properties in a body.
     */
    fun insertProperty(
        uri: String,
        owner: EffectiveRecord,
        propName: String,
        value: String,
        text: String,
        sourceMap: SourceMap,
    ): WorkspaceEdit? {
        val closeBraceOffset = owner.endLoc - 1
        if (closeBraceOffset !in text.indices || text[closeBraceOffset] != '}') return null
        val openBraceOffset = openBraceOffsetOf(owner, text) ?: return null
        val braceIndent = indentOfLineContaining(text, closeBraceOffset)
        val propIndent = "$braceIndent  "

        // Deliberate: this test reads the text between the braces, and not `owner.properties`, which holds the ghosts
        // of defaults in a body written `{}`.
        val bodyIsEmpty = text.substring(openBraceOffset + 1, closeBraceOffset).isBlank()

        return if (bodyIsEmpty) {
            replaceSpan(
                uri, openBraceOffset, closeBraceOffset + 1,
                "{\n$propIndent$propName $value\n$braceIndent}",
                sourceMap,
            )
        } else {
            val lineStart = (text.lastIndexOf('\n', closeBraceOffset - 1) + 1).coerceAtLeast(0)
            val linePrefix = text.substring(lineStart, closeBraceOffset)
            if (linePrefix.any { it != ' ' && it != '\t' }) {
                var i = closeBraceOffset - 1
                while (i > openBraceOffset && (text[i] == ' ' || text[i] == '\t')) i--
                replaceSpan(uri, i + 1, i + 1, ", $propName $value", sourceMap)
            } else {
                replaceSpan(uri, lineStart, lineStart, "$propIndent$propName $value\n", sourceMap)
            }
        }
    }

    private fun openBraceOffsetOf(owner: EffectiveRecord, text: String): Int? {
        if (!owner.hasWrittenName) return owner.loc.takeIf { it in text.indices && text[it] == '{' }
        val found = text.indexOf('{', owner.nameEndLoc)
        return found.takeIf { it in 0..<owner.endLoc }
    }

    private fun indentOfLineContaining(text: String, offset: Int): String {
        val lineStart = (text.lastIndexOf('\n', offset - 1) + 1).coerceAtLeast(0)
        return text.substring(lineStart, offset).takeWhile { it == ' ' || it == '\t' }
    }

    /** The [WorkspaceEdit] that replaces [startOffset] to [endOffset] of [uri] with [newText]. */
    internal fun replaceSpan(
        uri: String,
        startOffset: Int,
        endOffset: Int,
        newText: String,
        sourceMap: SourceMap,
    ): WorkspaceEdit {
        val start = Positions.toLspPosition(sourceMap.resolve(startOffset))
        val end = Positions.toLspPosition(sourceMap.resolve(endOffset))
        return WorkspaceEdit(mapOf(uri to mutableListOf(TextEdit(Range(start, end), newText))))
    }

    /** The quick fix [title] of [diagnostic], whose only edit is [edit] in [uri]. */
    fun quickFix(title: String, diagnostic: Diagnostic, uri: String, edit: TextEdit): CodeAction =
        quickFix(title, diagnostic, WorkspaceEdit(mapOf(uri to mutableListOf(edit))))

    /** The quick fix [title] of [diagnostic], whose edit is [edit]. */
    fun quickFix(title: String, diagnostic: Diagnostic, edit: WorkspaceEdit): CodeAction =
        CodeAction(title).apply {
            kind = CodeActionKind.QuickFix
            diagnostics = mutableListOf(diagnostic)
            this.edit = edit
        }

    /**
     * The [PropertyAssignment] named [propName] directly in the block of [file] at [ownerLoc] to [ownerEndLoc]. It is
     * null when it is not written in the block, or when no block has that range. The evaluator gives a record
     * the range of its block, and the range of an owner of the tree then names its block.
     *
     * A property whose whole cell is poisoned is not in the tree, whether it is written in the configuration or not
     * (`docs/specs/effective-view.md` §3.6). A fix that depends on what is written in the configuration reads it here.
     * An extension activation is a property with a block value in the AST, which this function reads with no walk of
     * its own.
     */
    fun findWrittenProperty(file: ConfigFile, ownerLoc: Int, ownerEndLoc: Int, propName: String): PropertyAssignment? {
        val block = AstWalk.findBlock(file.bodies) { it.loc == ownerLoc && it.endLoc == ownerEndLoc } ?: return null
        return block.properties.firstOrNull { it.name.name == propName }
    }
}
