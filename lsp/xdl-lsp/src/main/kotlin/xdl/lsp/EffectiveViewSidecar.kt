package xdl.lsp

import xdl.eval.ActivationOrigin
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.DeclarationSite
import xdl.eval.PoisonContributor
import xdl.eval.Provenance
import xdl.eval.ProvenanceSpan
import xdl.eval.QName
import xdl.eval.RemovedItem
import xdl.eval.ScopeKey
import xdl.eval.TraitMembers
import xdl.eval.WindowClip
import xdl.json.Json
import xdl.lsp.manifest.sha256Hex

/**
 * The header of a sidecar (`docs/specs/effective-view.md` §4). It names the source document, the tree of it that the
 * view renders, the text of the view and the universe of the source.
 */
internal data class EffectiveViewSidecarHeader(
    val sourceUri: String,
    /**
     * The document version of the cached tree that the view renders (`CachedEval.version`). The lens of the view is
     * stale when it differs from the version of the source's cached tree (`docs/specs/effective-view.md` §5).
     */
    val sourceGeneration: Int,
    /** The [EffectiveViewSidecarCodec.sha256] of the text of the view. */
    val renderedSha256: String,
    /**
     * The id of the home `SchemaContext` of the source document (`CachedEval.contextId`). The surfaces of the view
     * resolve a schema name in that universe, since the view is a member of no universe.
     */
    val contextId: String,
    val formatVersion: Int = EffectiveViewSidecarCodec.FORMAT_VERSION,
)

/**
 * A sidecar that [EffectiveViewSidecarCodec.read] accepted: its [header] and its spans of the kinds that the reader
 * has a case for.
 *
 * Deliberate: the reader builds the [ProvenanceSpan]s of the renderer, and no type of its own. No field of a span
 * reads a registry. A branch, for example, is the name of a type and not a [xdl.eval.ResolvedType]
 * ([ProvenanceSpan.Property.branch]).
 */
internal data class EffectiveViewSidecarDocument(
    val header: EffectiveViewSidecarHeader,
    val spans: List<ProvenanceSpan>,
)

/**
 * The codec of the sidecar of an effective view (`docs/specs/effective-view.md` §4), between the [ProvenanceSpan]s of
 * the renderer and the JSON text. It writes through [Json], as the universe files of the manifest do.
 *
 * Every number of the format is an integer: an offset, a rank, a generation or a version. The codec writes each as a
 * [Json.Num] and reads it with [Json.intOrNull]. A fractional number in a corrupt file reads as absent, and never as a
 * truncated offset. An absent optional offset reads as `-1` ([readOffset]). An absent required field drops the
 * object that holds it, except the `omitted` of a poison, and an absent required field of the header drops the sidecar.
 */
internal object EffectiveViewSidecarCodec {
    /**
     * The version of the format, the only one that [read] accepts.
     *
     * Deliberate: a field that reads as a default when it is absent takes no new version. The source range of a span
     * ([readOffset]) and its declaration ([readDeclaration]) are such fields. A sidecar of the same version without
     * such a field reads with the default, which a span with no such fact carries. A new version would make [read]
     * refuse every span of that sidecar. A new kind of span or of provenance takes none either, since [readSpan] skips
     * a span of a kind, or with a provenance of a kind, that it has no case for.
     */
    const val FORMAT_VERSION = 2

    /** The offset of a range that was not recorded, which [readOffset] gives for an absent offset. */
    private const val UNLOCATED = -1

    /** The lower-case hex SHA-256 of the UTF-8 bytes of [text], the [EffectiveViewSidecarHeader.renderedSha256]. */
    fun sha256(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    /**
     * The `sourceUri` of the sidecar [sidecarText], or null when the text does not parse or has no such string. It
     * checks neither the hash nor the version. [EffectiveViewFiles] reads with it the source of a sidecar whose name a
     * new view may take, of any version.
     */
    fun peekSourceUri(sidecarText: String): String? {
        val root = runCatching { Json.parse(sidecarText) }.getOrNull()?.objOrNull() ?: return null
        return root["sourceUri"]?.stringOrNull()
    }

    fun write(header: EffectiveViewSidecarHeader, spans: List<ProvenanceSpan>): String {
        val obj = Json.Obj(
            listOf(
                "formatVersion" to Json.Num(header.formatVersion.toLong()),
                "sourceUri" to Json.Str(header.sourceUri),
                "sourceGeneration" to Json.Num(header.sourceGeneration.toLong()),
                "renderedSha256" to Json.Str(header.renderedSha256),
                "contextId" to Json.Str(header.contextId),
                "spans" to Json.Arr(spans.map(::writeSpan)),
            ),
        )
        return obj.render()
    }

    /**
     * The sidecar [sidecarText] of the view whose text is [actualRenderedText], or null when [sidecarText] does not
     * parse or lacks a field of the header. It is null too when its version is not [FORMAT_VERSION], or when its
     * [EffectiveViewSidecarHeader.renderedSha256] does not match [actualRenderedText]
     * (`docs/specs/effective-view.md` §2). It skips a span of a kind that it has no case for (§4).
     */
    fun read(sidecarText: String, actualRenderedText: String): EffectiveViewSidecarDocument? {
        val root = runCatching { Json.parse(sidecarText) }.getOrNull()?.objOrNull() ?: return null
        val formatVersion = root["formatVersion"]?.intOrNull() ?: return null
        if (formatVersion != FORMAT_VERSION) return null
        val sourceUri = root["sourceUri"]?.stringOrNull() ?: return null
        val sourceGeneration = root["sourceGeneration"]?.intOrNull() ?: return null
        val renderedSha256 = root["renderedSha256"]?.stringOrNull() ?: return null
        val contextId = root["contextId"]?.stringOrNull() ?: return null
        if (renderedSha256 != sha256(actualRenderedText)) return null
        val spans = root["spans"]?.arrayItems().orEmpty().mapNotNull(::readSpan)
        return EffectiveViewSidecarDocument(
            EffectiveViewSidecarHeader(sourceUri, sourceGeneration, renderedSha256, contextId, formatVersion),
            spans,
        )
    }

    // region Writers
    private fun writeSpan(span: ProvenanceSpan): Json = when (span) {
        is ProvenanceSpan.Property -> span(
            "property", span.start, span.end,
            "provenance" to writeProvenance(span.provenance),
            "branch" to (span.branch?.let { Json.Str(it) } ?: Json.Null),
            *sourceRange(span.sourceLoc, span.sourceEndLoc),
            "declaration" to writeDeclaration(span.declaration),
        )
        is ProvenanceSpan.Element -> span(
            "element", span.start, span.end,
            "origin" to writeOrigin(span.origin),
            "op" to Json.Str(span.op.name),
            *sourceRange(span.sourceLoc, span.sourceEndLoc),
        )
        is ProvenanceSpan.Entry -> span(
            "entry", span.start, span.end,
            "origin" to writeOrigin(span.origin),
            "op" to Json.Str(span.op.name),
            "overrides" to Json.Arr(span.overrides.map(::writeOrigin)),
            "agrees" to Json.Arr(span.agrees.map(::writeOrigin)),
            *sourceRange(span.sourceLoc, span.sourceEndLoc),
        )
        is ProvenanceSpan.Removed -> span(
            "removed", span.start, span.end,
            "items" to Json.Arr(span.items.map(::writeRemovedItem)),
        )
        is ProvenanceSpan.Window -> span(
            "window", span.start, span.end,
            "clip" to writeWindowClip(span.clip),
        )
        is ProvenanceSpan.Poison -> span(
            "poison", span.start, span.end,
            "omitted" to Json.Str(span.omitted),
            "contributors" to Json.Arr(span.contributors.map(::writePoisonContributor)),
            "detail" to Json.Str(span.detail),
            "escapes" to Json.Arr(span.escapes.map { Json.Str(it) }),
        )
        is ProvenanceSpan.Extension -> span(
            "extension", span.start, span.end,
            "configLoc" to Json.Num(span.configLoc.toLong()),
            "configEndLoc" to Json.Num(span.configEndLoc.toLong()),
            "activators" to Json.Arr(span.activators.map(::writeActivationOrigin)),
            "declaration" to writeDeclaration(span.declaration),
        )
    }

    /**
     * The object of a span: its `kind`, [start] and [end], then [extra] in the order given. [Json.Obj] writes its
     * entries in their order, and the tests of this module that edit the text of a sidecar depend on that order.
     */
    private fun span(kind: String, start: Int, end: Int, vararg extra: Pair<String, Json>): Json.Obj =
        Json.Obj(
            listOf(
                "kind" to Json.Str(kind),
                "start" to Json.Num(start.toLong()),
                "end" to Json.Num(end.toLong()),
            ) + extra,
        )

    /** The declaration of a `property` or `extension` span, a nested object (`docs/specs/effective-view.md` §4). */
    private fun writeDeclaration(site: DeclarationSite?): Json =
        if (site == null) {
            Json.Null
        } else {
            Json.Obj(
                listOf(
                    "documentName" to Json.Str(site.documentName),
                    "loc" to Json.Num(site.loc.toLong()),
                    "endLoc" to Json.Num(site.endLoc.toLong()),
                ),
            )
        }

    /**
     * The range in the source document of a `property`, `element` or `entry` span, `-1` when it has none
     * (`docs/specs/effective-view.md` §3.5).
     */
    private fun sourceRange(loc: Int, endLoc: Int): Array<Pair<String, Json>> =
        arrayOf("sourceLoc" to Json.Num(loc.toLong()), "sourceEndLoc" to Json.Num(endLoc.toLong()))

    private fun writeProvenance(p: Provenance): Json = when (p) {
        Provenance.SchemaDefault -> Json.Obj(listOf("kind" to Json.Str("schemaDefault")))
        Provenance.Config -> Json.Obj(listOf("kind" to Json.Str("config")))
        Provenance.Composed -> Json.Obj(listOf("kind" to Json.Str("composed")))
        is Provenance.UserDefault -> Json.Obj(
            listOf(
                "kind" to Json.Str("userDefault"),
                "source" to writeScopeKey(p.source),
                "documentName" to Json.Str(p.documentName),
                "loc" to Json.Num(p.loc.toLong()),
                "endLoc" to Json.Num(p.endLoc.toLong()),
                "layer" to Json.Str(p.layer),
            ),
        )
        is Provenance.Preset -> Json.Obj(
            listOf(
                "kind" to Json.Str("preset"),
                "name" to Json.Str(p.name),
                "source" to writeScopeKey(p.source),
                "documentName" to Json.Str(p.documentName),
                "loc" to Json.Num(p.loc.toLong()),
                "endLoc" to Json.Num(p.endLoc.toLong()),
                "layer" to Json.Str(p.layer),
            ),
        )
    }

    private fun writeOrigin(o: CompositionOrigin): Json = when (o) {
        CompositionOrigin.Config -> Json.Obj(listOf("kind" to Json.Str("config")))
        is CompositionOrigin.Contribution -> Json.Obj(
            listOf(
                "kind" to Json.Str("contribution"),
                "documentName" to Json.Str(o.documentName),
                "layer" to Json.Str(o.layer),
                "rank" to Json.Num(o.rank.toLong()),
                "scope" to (o.scope?.let(::writeScopeKey) ?: Json.Null),
                "loc" to Json.Num(o.loc.toLong()),
                "endLoc" to Json.Num(o.endLoc.toLong()),
                "preset" to (o.preset?.let { Json.Str(it) } ?: Json.Null),
            ),
        )
    }

    private fun writeScopeKey(s: ScopeKey): Json = when (s) {
        is ScopeKey.Root -> Json.Obj(listOf("kind" to Json.Str("root"), "blockName" to Json.Str(s.blockName)))
        is ScopeKey.Extension -> Json.Obj(listOf("kind" to Json.Str("extension"), "blockName" to Json.Str(s.blockName)))
        is ScopeKey.Trait -> Json.Obj(
            listOf("kind" to Json.Str("trait"), "qnames" to Json.Arr(s.members.qnames.map { Json.Str(it.toString()) })),
        )
        is ScopeKey.Record -> Json.Obj(listOf("kind" to Json.Str("record"), "qname" to Json.Str(s.qname.toString())))
    }

    private fun writeWindowClip(c: WindowClip): Json = Json.Obj(
        listOf(
            "floorOrigin" to (c.floorOrigin?.let(::writeOrigin) ?: Json.Null),
            "unobservedBelow" to Json.Num(c.unobservedBelow.toLong()),
            "lockOrigin" to (c.lockOrigin?.let(::writeOrigin) ?: Json.Null),
            "unobservedAbove" to Json.Num(c.unobservedAbove.toLong()),
        ),
    )

    private fun writePoisonContributor(c: PoisonContributor): Json = Json.Obj(
        listOf(
            "label" to Json.Str(c.label),
            "documentName" to (c.documentName?.let { Json.Str(it) } ?: Json.Null),
            "loc" to Json.Num(c.loc.toLong()),
            "endLoc" to Json.Num(c.endLoc.toLong()),
            "valueLiteral" to (c.valueLiteral?.let { Json.Str(it) } ?: Json.Null),
        ),
    )

    private fun writeActivationOrigin(a: ActivationOrigin): Json = Json.Obj(
        listOf(
            "documentName" to Json.Str(a.documentName),
            "loc" to Json.Num(a.loc.toLong()),
            "endLoc" to Json.Num(a.endLoc.toLong()),
            "layer" to Json.Str(a.layer),
        ),
    )

    private fun writeRemovedItem(r: RemovedItem): Json = Json.Obj(
        listOf(
            "display" to Json.Str(r.display),
            "removedBy" to writeOrigin(r.removedBy),
            "addedBy" to writeOrigin(r.addedBy),
        ),
    )
    // endregion

    // region Readers
    private fun readSpan(json: Json): ProvenanceSpan? {
        val obj = json.objOrNull() ?: return null
        val start = obj["start"]?.intOrNull() ?: return null
        val end = obj["end"]?.intOrNull() ?: return null
        return when (obj["kind"]?.stringOrNull()) {
            "property" -> {
                val provenance = obj["provenance"]?.let(::readProvenance) ?: return null
                val sourceLoc = readOffset(obj, "sourceLoc")
                val sourceEndLoc = readOffset(obj, "sourceEndLoc")
                ProvenanceSpan.Property(
                    start, end, provenance, obj["branch"]?.stringOrNull(), sourceLoc, sourceEndLoc,
                    obj["declaration"]?.let(::readDeclaration),
                )
            }
            "element" -> {
                val origin = obj["origin"]?.let(::readOrigin) ?: return null
                val op = obj["op"]?.stringOrNull()?.let(::readOp) ?: return null
                val sourceLoc = readOffset(obj, "sourceLoc")
                val sourceEndLoc = readOffset(obj, "sourceEndLoc")
                ProvenanceSpan.Element(start, end, origin, op, sourceLoc, sourceEndLoc)
            }
            "entry" -> {
                val origin = obj["origin"]?.let(::readOrigin) ?: return null
                val op = obj["op"]?.stringOrNull()?.let(::readOp) ?: return null
                val overrides = obj["overrides"]?.arrayItems().orEmpty().mapNotNull(::readOrigin)
                val agrees = obj["agrees"]?.arrayItems().orEmpty().mapNotNull(::readOrigin)
                val sourceLoc = readOffset(obj, "sourceLoc")
                val sourceEndLoc = readOffset(obj, "sourceEndLoc")
                ProvenanceSpan.Entry(start, end, origin, op, overrides, agrees, sourceLoc, sourceEndLoc)
            }
            "removed" -> {
                val items = obj["items"]?.arrayItems().orEmpty().mapNotNull(::readRemovedItem)
                ProvenanceSpan.Removed(start, end, items)
            }
            "window" -> {
                val clip = obj["clip"]?.let(::readWindowClip) ?: return null
                ProvenanceSpan.Window(start, end, clip)
            }
            "poison" -> {
                // An absent `omitted` reads as an empty name, unlike the other required fields. A sidecar without it
                // then keeps the contributors and the detail of its poison.
                val omitted = obj["omitted"]?.stringOrNull() ?: ""
                val contributors = obj["contributors"]?.arrayItems().orEmpty().mapNotNull(::readPoisonContributor)
                val detail = obj["detail"]?.stringOrNull() ?: return null
                val escapes = obj["escapes"]?.arrayItems().orEmpty().mapNotNull { it.stringOrNull() }
                ProvenanceSpan.Poison(start, end, omitted, contributors, detail, escapes)
            }
            "extension" -> {
                val configLoc = readOffset(obj, "configLoc")
                val configEndLoc = readOffset(obj, "configEndLoc")
                val activators = obj["activators"]?.arrayItems().orEmpty().mapNotNull(::readActivationOrigin)
                ProvenanceSpan.Extension(
                    start, end, configLoc, configEndLoc, activators, obj["declaration"]?.let(::readDeclaration),
                )
            }
            else -> null
        }
    }

    /**
     * The declaration that [writeDeclaration] writes, or null, as for a span with none, when it is `null` or
     * malformed.
     */
    private fun readDeclaration(json: Json): DeclarationSite? {
        val obj = json.objOrNull() ?: return null
        val documentName = obj["documentName"]?.stringOrNull() ?: return null
        val loc = obj["loc"]?.intOrNull() ?: return null
        val endLoc = obj["endLoc"]?.intOrNull() ?: return null
        return DeclarationSite(documentName, loc, endLoc)
    }

    private fun readProvenance(json: Json): Provenance? {
        val obj = json.objOrNull() ?: return null
        return when (obj["kind"]?.stringOrNull()) {
            "schemaDefault" -> Provenance.SchemaDefault
            "config" -> Provenance.Config
            "composed" -> Provenance.Composed
            "userDefault" -> {
                val source = obj["source"]?.let(::readScopeKey) ?: return null
                val documentName = obj["documentName"]?.stringOrNull() ?: return null
                val loc = obj["loc"]?.intOrNull() ?: return null
                val endLoc = obj["endLoc"]?.intOrNull() ?: return null
                val layer = obj["layer"]?.stringOrNull() ?: return null
                Provenance.UserDefault(source, documentName, loc, endLoc, layer)
            }
            "preset" -> {
                val name = obj["name"]?.stringOrNull() ?: return null
                val source = obj["source"]?.let(::readScopeKey) ?: return null
                val documentName = obj["documentName"]?.stringOrNull() ?: return null
                val loc = obj["loc"]?.intOrNull() ?: return null
                val endLoc = obj["endLoc"]?.intOrNull() ?: return null
                val layer = obj["layer"]?.stringOrNull() ?: return null
                Provenance.Preset(name, source, documentName, loc, endLoc, layer)
            }
            else -> null
        }
    }

    private fun readOrigin(json: Json): CompositionOrigin? {
        val obj = json.objOrNull() ?: return null
        return when (obj["kind"]?.stringOrNull()) {
            "config" -> CompositionOrigin.Config
            "contribution" -> {
                val documentName = obj["documentName"]?.stringOrNull() ?: return null
                val layer = obj["layer"]?.stringOrNull() ?: return null
                val rank = obj["rank"]?.intOrNull() ?: return null
                val scope = obj["scope"]?.takeIf { it != Json.Null }?.let(::readScopeKey)
                val loc = readOffset(obj, "loc")
                val endLoc = readOffset(obj, "endLoc")
                val preset = obj["preset"]?.stringOrNull()
                CompositionOrigin.Contribution(documentName, layer, rank, scope, loc, endLoc, preset)
            }
            else -> null
        }
    }

    private fun readScopeKey(json: Json): ScopeKey? {
        val obj = json.objOrNull() ?: return null
        return when (obj["kind"]?.stringOrNull()) {
            "root" -> obj["blockName"]?.stringOrNull()?.let(ScopeKey::Root)
            "extension" -> obj["blockName"]?.stringOrNull()?.let(ScopeKey::Extension)
            "trait" -> (obj["qnames"] as? Json.Arr)?.items
                ?.mapNotNull { it.stringOrNull()?.let(::parseQName) }
                // The writer never repeats a member; dropping one keeps a hand-edited file readable.
                ?.let { ScopeKey.Trait(TraitMembers.of(it.distinct())) }
            "record" -> obj["qname"]?.stringOrNull()?.let(::parseQName)?.let(ScopeKey::Record)
            else -> null
        }
    }

    private fun parseQName(s: String): QName = QName(s.split("."))

    private fun readWindowClip(json: Json): WindowClip? {
        val obj = json.objOrNull() ?: return null
        val unobservedBelow = obj["unobservedBelow"]?.intOrNull() ?: return null
        val unobservedAbove = obj["unobservedAbove"]?.intOrNull() ?: return null
        val floorOrigin = obj["floorOrigin"]?.takeIf { it != Json.Null }?.let(::readOrigin)
        val lockOrigin = obj["lockOrigin"]?.takeIf { it != Json.Null }?.let(::readOrigin)
        return WindowClip(floorOrigin, unobservedBelow, lockOrigin, unobservedAbove)
    }

    private fun readPoisonContributor(json: Json): PoisonContributor? {
        val obj = json.objOrNull() ?: return null
        val label = obj["label"]?.stringOrNull() ?: return null
        val documentName = obj["documentName"]?.stringOrNull()
        val loc = readOffset(obj, "loc")
        val endLoc = readOffset(obj, "endLoc")
        val valueLiteral = obj["valueLiteral"]?.stringOrNull()
        return PoisonContributor(label, documentName, loc, endLoc, valueLiteral)
    }

    private fun readRemovedItem(json: Json): RemovedItem? {
        val obj = json.objOrNull() ?: return null
        val display = obj["display"]?.stringOrNull() ?: return null
        val removedBy = obj["removedBy"]?.let(::readOrigin) ?: return null
        val addedBy = obj["addedBy"]?.let(::readOrigin) ?: return null
        return RemovedItem(display, removedBy, addedBy)
    }

    private fun readActivationOrigin(json: Json): ActivationOrigin? {
        val obj = json.objOrNull() ?: return null
        val documentName = obj["documentName"]?.stringOrNull() ?: return null
        val loc = obj["loc"]?.intOrNull() ?: return null
        val endLoc = obj["endLoc"]?.intOrNull() ?: return null
        val layer = obj["layer"]?.stringOrNull() ?: return null
        return ActivationOrigin(documentName, loc, endLoc, layer)
    }

    private fun readOp(s: String): CompositionOp? = runCatching { CompositionOp.valueOf(s) }.getOrNull()

    /** The optional offset at [key] of [obj], or [UNLOCATED] when it is absent or not an integer. */
    private fun readOffset(obj: Json.Obj, key: String): Int = obj[key]?.intOrNull() ?: UNLOCATED
    // endregion
}
