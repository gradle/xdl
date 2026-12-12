package xdl.lsp

import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.FoldingRange
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.format.Formatter
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The requests that need nothing but a document's text: formatting, on-type formatting, folding, and the outline and
 * semantic tokens of a `.xdl`. Each is answered at once from the text last sent by the client, with no wait for the
 * writer. Why such an answer is as exact as one given after the wait is `docs/specs/language-server.md` §3.2.
 *
 * None of the writer's state is reachable from a [SentText]. It holds only the sent texts, and whether a document may
 * be edited, which formatting and on-type formatting read to decline a document whose [DocClass] is not editable. A
 * schema's outline and semantic tokens are read from its universe. [Answers] answers them, and they are empty here.
 */
internal interface SentText {
    /**
     * The edit that replaces the whole of [uri] with its canonical form, laid out to [lineWidth]
     * ([XdlTextDocumentService.LINE_WIDTH_OPTION]). The edit covers the whole document, so that the client applies it
     * as one change. It is empty when [uri] is not open, is neither a schema nor a configuration, or may not be
     * edited. It is empty too when the canonical form is the text, as for a text that does not parse
     * ([Formatter.format]).
     *
     * Today this function formats a read-only member of a universe and a generated copy; see the `TODO`s of
     * [DocClass.editable].
     */
    fun computeFormatting(uri: String, lineWidth: Int = Formatter.DEFAULT_WIDTH): List<TextEdit>

    /**
     * The folding ranges of the `{}` and `[]` blocks of [uri], read from its tokens, so that a text that does not
     * parse still folds ([FoldingRanges]). Empty when [uri] is not open or is neither a schema nor a configuration.
     */
    fun computeFoldingRanges(uri: String): List<FoldingRange>

    /**
     * The edits that indent the line at [position] in [uri] after [typed] went in, by [OnTypeIndent]. Empty when
     * [uri] is not open, is neither a schema nor a configuration, or may not be edited ([computeFormatting]).
     */
    fun computeOnTypeFormatting(uri: String, position: Position, typed: String): List<TextEdit>

    /**
     * The outline of the configuration [uri] ([XdlDocumentSymbols]). Empty for any other document, for one that is
     * not open, and for a text that does not parse.
     */
    fun computeDocumentSymbols(uri: String): List<DocumentSymbol>

    /**
     * The semantic tokens of the configuration [uri], in the encoding of LSP 3.17 ([SemanticTokens.encode]). Empty
     * for any other document and for one that is not open.
     */
    fun computeSemanticTokens(uri: String): IntArray
}

/**
 * The text that each open document was last sent with, and the [SentText] answered from it. [opened], [changed] and
 * [closed] write it on the thread that hands the notifications in, before the coordinator queues their writer task.
 * The two share each text and its parse, since the writer's store ([DocumentStore]) holds the same [Document]
 * instances.
 * [editable] is whether the document of a URI may be edited ([DocClass.editable]).
 */
internal class SentDocuments(private val editable: (uri: String) -> Boolean) : SentText {
    private val documents = ConcurrentHashMap<String, Document>()

    fun opened(doc: Document) {
        documents[doc.uri] = doc
    }

    /** The document [uri] is changed to, or null when it is not open. */
    fun changed(uri: String, version: Int, newText: String): Document? =
        documents[uri]?.let { Document(it.uri, it.languageId, version, newText) }?.also { documents[uri] = it }

    fun closed(uri: String) {
        documents.remove(uri)
        semanticTokensCache.remove(uri)
    }

    override fun computeFormatting(uri: String, lineWidth: Int): List<TextEdit> {
        // Deliberate: a document that may not be edited is declined here, and not left to the formatter giving no
        // edit. An effective view is written in canonical form, but a local edit can have changed its buffer since
        // (`docs/specs/effective-view.md` §3.7 and §5).
        if (!editable(uri)) return emptyList()
        val doc = documents[uri] ?: return emptyList()
        val (language, sourceMap) = when {
            uri.endsWith(".xdls") -> Formatter.Language.Xdls to doc.xdlsParse.sourceMap
            uri.endsWith(".xdl") -> Formatter.Language.Xdl to doc.xdlParse.sourceMap
            else -> return emptyList()
        }
        val original = doc.text
        val formatted = Formatter.format(original, language, lineWidth)
        if (formatted == original) return emptyList()
        val end = Positions.toLspPosition(sourceMap.resolve(original.length))
        return listOf(TextEdit(Range(Position(0, 0), end), formatted))
    }

    override fun computeOnTypeFormatting(uri: String, position: Position, typed: String): List<TextEdit> {
        if (!editable(uri) || !(uri.endsWith(".xdl") || uri.endsWith(".xdls"))) return emptyList()
        val doc = documents[uri] ?: return emptyList()
        return OnTypeIndent.edits(doc.text, position, typed)
    }

    override fun computeFoldingRanges(uri: String): List<FoldingRange> {
        val doc = documents[uri] ?: return emptyList()
        return when {
            uri.endsWith(".xdls") -> FoldingRanges.forXdls(doc.text, doc.xdlsParse.sourceMap)
            uri.endsWith(".xdl") -> FoldingRanges.forXdl(doc.text, doc.xdlParse.sourceMap)
            else -> emptyList()
        }
    }

    override fun computeDocumentSymbols(uri: String): List<DocumentSymbol> {
        if (!uri.endsWith(".xdl")) return emptyList()
        val doc = documents[uri] ?: return emptyList()
        val parsed = doc.xdlParse as? xdl.data.ParseResult.Valid ?: return emptyList()
        return XdlDocumentSymbols.build(parsed.file, parsed.sourceMap)
    }

    override fun computeSemanticTokens(uri: String): IntArray {
        if (!uri.endsWith(".xdl")) return IntArray(0)
        val doc = documents[uri] ?: return IntArray(0)
        semanticTokensCache[uri]?.takeIf { it.isFor(doc) }?.let { return it.data }
        val parsed = doc.xdlParse as? xdl.data.ParseResult.Valid
        val tokens = SemanticTokens.forXdl(doc.text, doc.xdlParse.sourceMap, parsed)
        semanticTokensComputed.incrementAndGet()
        return SemanticTokens.encode(tokens).also { semanticTokensCache[uri] = CachedTokens(doc, it) }
    }

    /**
     * The semantic tokens last computed for each open `.xdl`, with the text they were computed from, held weakly. A
     * request for a document whose text is still that text is answered from them. At a refresh, the client asks for
     * the tokens of every visible document, the configurations that a rebuild left unchanged included. The entry of a
     * document is dropped at its close.
     */
    private val semanticTokensCache = ConcurrentHashMap<String, CachedTokens>()

    private class CachedTokens(doc: Document, val data: IntArray) {
        private val doc = WeakReference(doc)

        fun isFor(doc: Document): Boolean = this.doc.get() === doc
    }

    /** The semantic tokens computed so far, and not answered from [semanticTokensCache], for the tests. */
    private val semanticTokensComputed = AtomicInteger(0)

    val semanticTokensComputedCount: Int get() = semanticTokensComputed.get()
}
