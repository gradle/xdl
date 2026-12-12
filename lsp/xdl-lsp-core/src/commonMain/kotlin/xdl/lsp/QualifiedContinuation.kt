package xdl.lsp

import xdl.lsp.protocol.*
import xdl.text.SourceMap

/**
 * The items of a dotted partial ([CompletionContext.QualifiedPartial]), `p1.….pk.seg|`, at a position where an author
 * may write a head qualified:
 *
 * - a member for each declaration of the package `p1.….pk` that resolves at the position by its qualified name,
 *   labeled by its segment after the dot;
 * - a segment `q` for each package `p1.….pk.q…` below it that holds such a declaration. The item inserts `q.` and asks
 *   the client to re-open the popup ([ClientCommands.TRIGGER_SUGGEST]), so that the author goes down a package by
 *   accepting an item.
 *
 * Each caller gives the candidates that resolve at its position, by the test of its resolver, and this object splits
 * them by package. A package segment then always leads to a declaration that resolves. No item offers the first
 * segment of a package, since a partial with no dot never reaches this object.
 *
 * With a [SourceMap], each item writes its text with a `textEdit` over the cursor's segment and the segments after it
 * ([CompletionContext.QualifiedPartial]). Its `filterText` is its label, the segment that it writes. The package typed
 * before the cursor stays as written.
 */
internal object QualifiedContinuation {

    /**
     * A declaration that resolves at the position when written [spelling], its package segments and then the segment
     * that its item writes. [member] builds that item, which [items] offers when the package of [spelling] is the
     * package typed.
     */
    class Candidate(val spelling: List<String>, val member: () -> CompletionItem)

    /** The items of [partial] among [candidates], sorted by label, each with its range when [sourceMap] is given. */
    fun items(
        partial: CompletionContext.QualifiedPartial,
        candidates: List<Candidate>,
        sourceMap: SourceMap?,
    ): List<CompletionItem> {
        val typed = partial.qualifier
        val members = ArrayList<CompletionItem>()
        val subPackages = LinkedHashSet<String>()
        for (candidate in candidates) {
            val packageSize = candidate.spelling.size - 1
            if (packageSize < typed.size || candidate.spelling.subList(0, typed.size) != typed) continue
            if (packageSize == typed.size) members += candidate.member()
            else subPackages += candidate.spelling[typed.size]
        }
        val items = members + subPackages.map { subPackageItem(typed, it) }
        if (sourceMap != null) {
            for (item in items) {
                item.filterText = item.label
                item.textEdit = eitherForLeft(TextEdit(partial.rangeIn(sourceMap), item.insertText ?: item.label))
            }
        }
        return items.sortedBy { it.label }
    }

    /** The item of the package segment [segment] below the package [typed], which inserts `segment.`. */
    private fun subPackageItem(typed: List<String>, segment: String): CompletionItem =
        CompletionItem(segment).apply {
            kind = CompletionItemKind.Module
            detail = "package " + (typed + segment).joinToString(".")
            insertText = "$segment."
            insertTextFormat = InsertTextFormat.PlainText
            command = ClientCommands.triggerSuggest("Suggest member")
        }
}
