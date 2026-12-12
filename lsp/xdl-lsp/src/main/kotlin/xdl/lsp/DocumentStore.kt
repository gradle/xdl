package xdl.lsp

import xdl.lsp.internal.Uris
import java.util.concurrent.ConcurrentHashMap

/**
 * One text of an open document, as the client sent it, with its parses. Each `didChange` makes a new [Document], so
 * that a parse belongs to one text.
 */
internal data class Document(
    val uri: String,
    val languageId: String,
    val version: Int,
    val text: String,
) {
    /** The parse of the text as a configuration, computed at most once, and shared by every request and evaluation. */
    val xdlParse: xdl.data.ParseResult by lazy { xdl.data.Parser.parse(uri, text) }

    @Volatile
    private var cachedXdlsParse: xdl.schema.ParseResult? = null

    /**
     * The parse of the text as a schema, computed at most once as [xdlParse] is, unless a parse of this text is handed
     * in first ([adoptXdlsParse]). The request threads and the writer read it.
     */
    val xdlsParse: xdl.schema.ParseResult
        get() = cachedXdlsParse ?: synchronized(this) {
            cachedXdlsParse ?: xdl.schema.Parser.parse(uri, text).also { cachedXdlsParse = it }
        }

    /**
     * Makes [parse], a parse of this text, the document's schema parse, unless the document has parsed it already.
     * `handleUpsert` in `Coordinator.kt` hands in the parse of the document pool when the pool already held this
     * text, so that the two do not keep one tree each.
     */
    fun adoptXdlsParse(parse: xdl.schema.ParseResult) {
        synchronized(this) { if (cachedXdlsParse == null) cachedXdlsParse = parse }
    }
}

/**
 * The open documents, which the writer of the [Coordinator] keeps, with a lookup of a document by the canonical form
 * of its URI ([Uris.canonicalUri]). [SentDocuments] holds the same [Document]s.
 */
internal class DocumentStore {
    private val byUri = ConcurrentHashMap<String, Document>()

    /**
     * An open spelling of the file of each canonical URI. Two spellings of one file can be open at once, such as a
     * path that a watcher and a client encode differently. The map names one of them, and keeps the file until its
     * last open spelling closes. Only [put] and [remove] write it, in step with [byUri], on the writer.
     */
    private val canonicalToUri = ConcurrentHashMap<String, String>()

    fun put(doc: Document) {
        byUri[doc.uri] = doc
        canonicalToUri[Uris.canonicalUri(doc.uri)] = doc.uri
    }

    fun remove(uri: String): Document? {
        val removed = byUri.remove(uri) ?: return null
        val canonical = Uris.canonicalUri(uri)
        // The entry changes only when it names the removed spelling, so that the removal of one spelling keeps the
        // entry of another one still open. It then names another open spelling of the file, or goes when none is
        // left.
        if (canonicalToUri[canonical] == uri) {
            val survivor = byUri.keys.firstOrNull { Uris.canonicalUri(it) == canonical }
            if (survivor != null) canonicalToUri[canonical] = survivor else canonicalToUri.remove(canonical)
        }
        return removed
    }

    fun get(uri: String): Document? = byUri[uri]

    fun openUris(): Set<String> = byUri.keys.toSet()

    /**
     * The version of every open document, read from the store at one time. A caller that stamps a version on an edit
     * takes it beside the texts it reads, and never reads the store again for the stamp ([DocumentVersions]).
     *
     * It holds each open spelling and its canonical form. Another spelling of the same file then finds the version
     * that the client sent, such as a pool's `displayUri` or a watcher's URI with a `/./` segment. A canonical form is
     * written only when absent, so that each of two open spellings of one file keeps its version.
     */
    fun versionSnapshot(): DocumentVersions {
        val versions = HashMap<String, Int>(byUri.size * 2)
        for ((uri, doc) in byUri) {
            versions[uri] = doc.version
            versions.putIfAbsent(Uris.canonicalUri(uri), doc.version)
        }
        return DocumentVersions(versions)
    }

    /** The open URI whose canonical form is [canonical], or null if nothing open matches. */
    fun byCanonical(canonical: String): String? = canonicalToUri[canonical]

    /** The canonical URIs of the open documents. */
    fun canonicalOpenUris(): Set<String> = canonicalToUri.keys.toSet()
}

/**
 * The versions of the open documents at one time ([DocumentStore.versionSnapshot]), from which every
 * `VersionedTextDocumentIdentifier` is stamped.
 *
 * A rename computes its offsets against the texts it read, and stamps each edited file with the version of those
 * texts. The client then refuses an edit whose document changed since.
 *
 * Deliberate: the version is not read from the store at the stamp. It could then be newer than the text, since a
 * `didChange` applies on the writer while the request runs on another thread. The client would then apply the edit
 * at the wrong places. A version read with the texts is as old as the text or older. With an older one, the client
 * refuses the edit, and the user asks again.
 */
internal class DocumentVersions(private val byUriOrCanonical: Map<String, Int>) {
    /**
     * The version of [uri] in the snapshot, or null when it named no open document. Such a document is a file on
     * disk, whose edit the client applies with no version check (LSP 3.17).
     *
     * A spelling that is not in the snapshot is looked up again in its canonical form, which the snapshot also holds
     * for each open document. Both halves are needed for a URI that the client never sent, such as a pool's
     * `displayUri`.
     */
    fun versionOf(uri: String): Int? = byUriOrCanonical[uri] ?: byUriOrCanonical[Uris.canonicalUri(uri)]
}
