package xdl.lsp

import xdl.eval.ParsedNamedSchema
import xdl.lsp.internal.Uris
import xdl.schema.ParseResult as SchemaParseResult
import xdl.text.SourceMap
import xdl.schema.Parser as SchemaParser

/**
 * What a [DocumentPool.upsert] changed. The caller rebuilds the contexts and publishes the diagnostics of the schemas
 * only for a change that requires it. The server started with `--socket` has no watch of the schema files. A client
 * can edit files on disk between two of its connections, so the server reads every schema of the workspace again at
 * each connection. The rebuild after that read runs only for a document that changed.
 */
internal enum class Upsert {
    /** The same text, flags and spelling of the URI, so nothing that depends on the document changes. */
    Unchanged,

    /**
     * The same text and flags, under another spelling of the URI, such as `file:/tmp/…` from `File.toURI()` and
     * `file:///tmp/…` from `Path.toUri()`, or a symlinked path. The inputs of a registry are keyed by canonical URI
     * and revision, so no universe changes. Diagnostics are published under the spelling of a URI, so the document's
     * diagnostics are published again under the new one.
     */
    Respelled,

    /** The text, or the read-only or provider-ingested flag, changed. Each context that holds the document rebuilds. */
    Changed,
}

/**
 * The store of the `.xdls` documents of the server. It holds the parse of each document, keyed by its canonical URI
 * ([Uris.canonicalUri]), so that a symlinked workspace makes one document of one file. An entry also keeps the URI as
 * a client spells it ([Entry.displayUri]).
 *
 * Every context reads one parse of each revision of a document. An AST and a [SourceMap] are immutable, so any number
 * of registry builds can read them. A context keys its universe by the revisions of its members ([MemberFingerprint]).
 * A discovery that reads the same text again then rebuilds nothing.
 *
 * Only the writer thread mutates the pool, and request threads read [parsedSchemas] with no lock.
 */
internal class DocumentPool {

    /** A document of the pool. */
    internal data class Entry(
        /**
         * The URI with which a client last sent the document. The responses and the diagnostics use it, and no
         * comparison of identity reads it.
         */
        val displayUri: String,
        val source: String,
        val parseResult: SchemaParseResult,
        val readOnly: Boolean = false,
        val revision: Int = 1,
        /**
         * Whether a manifest commit added the document to the pool, as a member outside every workspace folder. The
         * [upsert] that creates the entry sets it, and a later one that passes null keeps it. A commit evicts such a
         * document when no context holds it any longer, unless a scan has found it since
         * (`Coordinator.discoveredOrClaimed`). The flag records only where the document came from.
         */
        val providerIngested: Boolean = false,
    )

    private val byCanonicalUri = LinkedHashMap<String, Entry>()

    /**
     * The last revision of each removed document, from which a document added again counts on. Some pairs of
     * watched-file events delete and create one file, as an atomic save by rename or a `git checkout` sends. They add
     * the URI again with other text. A revision counted again from 1 could give the fingerprint of a universe built
     * before the removal. The cache would then serve a registry built from the old text. A document added again gets a
     * new revision also when its text is the old one. That costs a rebuild, and serves no stale universe.
     *
     * Deliberate: the map has no cap, unlike the cache of [Uris.normalizedPath]. An evicted entry would let a document
     * added again take a revision it had, and the stale universe of that revision.
     */
    private val removedRevisionByCanonicalUri = HashMap<String, Int>()

    /**
     * The last valid parse of each document, kept while a later text does not parse. The declaration index reads it
     * ([lastValidParsedFor]), so completion, hover and goto still find a document's declarations while an edit breaks
     * it. A registry reads only the current text ([currentValidNamedFor]), so that an evaluation reads that text.
     */
    private val lastValidByCanonicalUri = LinkedHashMap<String, ParsedSchema>()

    /** The list that [parsedSchemas] gives, which no later change mutates. */
    @Volatile
    private var parsedSnapshot: List<ParsedSchema> = emptyList()

    /**
     * What changed when the document [uri] got the text [source] ([Upsert]). Adds or replaces the document.
     *
     * [readOnly] marks a schema that the editor must not write, such as a schema extracted from a dependency jar. A
     * null [readOnly] keeps the document's flag. The open of a read-only schema, after a goto into it, then does not
     * clear the flag and let a rename edit it. A null [providerIngested] keeps the document's flag too.
     *
     * [parse] runs only when [source] is new to the entry. The upsert of an open buffer passes the document's lazy
     * parse. Each version of a buffer is then parsed once, whether a request or the pool reads it first. When the entry
     * holds the text already, the document takes the entry's parse instead (`Coordinator.handleUpsert`).
     */
    fun upsert(
        uri: String,
        source: String,
        readOnly: Boolean? = null,
        providerIngested: Boolean? = null,
        parse: () -> SchemaParseResult = { SchemaParser.parse(uri, source) },
    ): Upsert {
        val key = Uris.canonicalUri(uri)
        val existing = byCanonicalUri[key]
        val effectiveReadOnly = readOnly ?: existing?.readOnly ?: false
        val effectiveProvider = providerIngested ?: existing?.providerIngested ?: false
        val sameContent = existing != null && existing.source == source
        if (sameContent && existing.readOnly == effectiveReadOnly && existing.providerIngested == effectiveProvider) {
            // The revision stays, so that no fingerprint of a universe changes, as at a read of the disk after a
            // close.
            if (existing.displayUri != uri) {
                byCanonicalUri[key] = existing.copy(displayUri = uri)
                // The cross-file walks and the index compare a client's URI with the spelling in these lists.
                lastValidByCanonicalUri[key]?.let { sticky ->
                    if (sticky.uri != uri) lastValidByCanonicalUri[key] = sticky.copy(uri = uri)
                }
                refreshParsedSnapshot()
                return Upsert.Respelled
            }
            return Upsert.Unchanged
        }
        val revision = if (sameContent) {
            existing.revision
        } else {
            (existing?.revision ?: removedRevisionByCanonicalUri.remove(key) ?: 0) + 1
        }
        val parsed = if (sameContent) existing.parseResult else parse()
        byCanonicalUri[key] = Entry(uri, source, parsed, effectiveReadOnly, revision, effectiveProvider)
        if (parsed is SchemaParseResult.Valid) {
            lastValidByCanonicalUri[key] = ParsedSchema(uri, parsed.file, parsed.sourceMap, effectiveReadOnly)
        } else {
            // The last valid parse takes the current read-only flag, so that an edit that breaks a read-only document
            // does not let a rename edit it.
            lastValidByCanonicalUri[key]?.let { sticky ->
                if (sticky.readOnly != effectiveReadOnly) {
                    lastValidByCanonicalUri[key] = sticky.copy(readOnly = effectiveReadOnly)
                }
            }
        }
        refreshParsedSnapshot()
        return Upsert.Changed
    }

    /**
     * Whether the read-only flag of the pooled document [uri] changed. Marks the document read-only. The suppression of
     * diagnostics reads the flag, so its caller rebuilds on a change, and not for a flag that was set already.
     */
    fun markReadOnly(uri: String): Boolean {
        val key = Uris.canonicalUri(uri)
        val entry = byCanonicalUri[key] ?: return false
        if (entry.readOnly) return false
        byCanonicalUri[key] = entry.copy(readOnly = true)
        lastValidByCanonicalUri[key]?.let { lastValidByCanonicalUri[key] = it.copy(readOnly = true) }
        refreshParsedSnapshot()
        return true
    }

    fun isProviderIngested(uri: String): Boolean = entry(uri)?.providerIngested == true

    fun remove(uri: String) {
        val key = Uris.canonicalUri(uri)
        byCanonicalUri.remove(key)?.let { removedRevisionByCanonicalUri[key] = it.revision }
        lastValidByCanonicalUri.remove(key)
        refreshParsedSnapshot()
    }

    private fun refreshParsedSnapshot() {
        parsedSnapshot = byCanonicalUri.values.mapNotNull { entry ->
            (entry.parseResult as? SchemaParseResult.Valid)?.let {
                ParsedSchema(entry.displayUri, it.file, it.sourceMap, entry.readOnly)
            }
        }
    }

    /** The URIs of the documents, spelled as their clients last sent them, in the order the documents were added. */
    fun knownUris(): Set<String> = byCanonicalUri.values.mapTo(LinkedHashSet()) { it.displayUri }

    /** The canonical URIs of the documents, in the order they were added. */
    fun knownCanonicalUris(): List<String> = byCanonicalUri.keys.toList()

    fun contains(uri: String): Boolean = byCanonicalUri.containsKey(Uris.canonicalUri(uri))

    fun entry(uri: String): Entry? = byCanonicalUri[Uris.canonicalUri(uri)]

    /**
     * The revision of the text of [uri], or 0 when the pool does not hold it. It changes when the text changes, and
     * when a removed document is added again.
     */
    fun revisionOf(uri: String): Int = entry(uri)?.revision ?: 0

    /** The source map of the current text of [uri], or null when the pool does not hold it or it does not parse. */
    fun validSourceMapOf(uri: String): SourceMap? =
        (entry(uri)?.parseResult as? SchemaParseResult.Valid)?.sourceMap

    /**
     * The valid parses of the current texts, for the cross-file walks of find-references and rename. They are published
     * at each change, and not at a rebuild of a universe. The offsets of a walk then match the current texts, also
     * while the rebuild waits for the edits to stop.
     */
    fun parsedSchemas(): List<ParsedSchema> = parsedSnapshot

    /** The inputs of a registry of the members [uris], the valid parse of each current text, in the order of [uris]. */
    fun currentValidNamedFor(uris: Collection<String>): List<ParsedNamedSchema> =
        uris.mapNotNull { uri ->
            val entry = byCanonicalUri[Uris.canonicalUri(uri)] ?: return@mapNotNull null
            (entry.parseResult as? SchemaParseResult.Valid)?.let {
                ParsedNamedSchema(entry.displayUri, it.file, it.sourceMap)
            }
        }

    /** The inputs of a [SchemaIndex] of the members [uris], in the order of [uris] ([lastValidByCanonicalUri]). */
    fun lastValidParsedFor(uris: Collection<String>): List<ParsedSchema> =
        uris.mapNotNull { lastValidByCanonicalUri[Uris.canonicalUri(it)] }
}
