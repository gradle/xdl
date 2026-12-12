package xdl.playground

// The session of the facade, the state that its functions keep from one call to the next. The facade is not
// thread-safe, since the state is in top-level variables with no lock.

import xdl.eval.ParsedNamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.json.Json
import xdl.lsp.ParsedSchema
import xdl.lsp.SchemaIndex

/**
 * The parse, the registry and the index of a schema text. The session keeps them for its last schema text
 * ([schemaArtifacts]), so that an edit of the configuration builds no registry. The functions of the facade share the
 * registry across calls (see the immutability of [SchemaRegistry]).
 *
 * Deliberate: the session keeps the artifacts of one schema text, and not a cache of several, since the playground has
 * one schema.
 */
internal class SchemaArtifacts(
    val parse: xdl.schema.ParseResult,
    /** Null when [parse] is invalid. */
    val build: RegistryBuildResult?,
    /** The index of [parse], or the last valid index of the session when [parse] is invalid ([lastValidIndex]). */
    val index: SchemaIndex,
) {
    val registry: SchemaRegistry? get() = (build as? RegistryBuildResult.Built)?.registry
}

private var sessionKey: String? = null
private var sessionArtifacts: SchemaArtifacts? = null
private var cacheHits = 0
private var cacheMisses = 0
private var lastWasHit = false

/**
 * The resolution of the last configuration that parsed, which completion reads while the configuration does not
 * parse. Without it, completion would offer no preset while the author types a partial name, which leaves the
 * configuration unparsed.
 *
 * It serves only the schema artifacts that it was resolved against, compared by identity
 * ([lastGoodConfigResolution]). A resolution holds the resolved scopes of one registry, which another registry does not
 * hold.
 */
private var lastGoodResolution: RememberedResolution? = null

/** A configuration's resolution, with the schema artifacts whose registry it was resolved against. */
private class RememberedResolution(val artifacts: SchemaArtifacts, val resolution: xdl.defaults.DefaultsResolution)

/**
 * The index of the last schema text that parsed, which [SchemaArtifacts.index] holds while the schema does not parse.
 * Completion in the schema then still offers the declared names while the author types a partial name. It is null in
 * a session where no schema has parsed, and the index is then [SchemaIndex.EMPTY].
 *
 * Deliberate: the session keeps the last valid index, and not the last valid registry. An evaluation reads only the
 * registry of the current schema text, so that its diagnostics and its definition are those of that text. A
 * configuration then completes nothing while the schema does not parse.
 */
private var lastValidIndex: SchemaIndex? = null

internal fun rememberConfigResolution(artifacts: SchemaArtifacts, resolution: xdl.defaults.DefaultsResolution) {
    lastGoodResolution = RememberedResolution(artifacts, resolution)
}

internal fun lastGoodConfigResolution(artifacts: SchemaArtifacts): xdl.defaults.DefaultsResolution? =
    lastGoodResolution?.takeIf { it.artifacts === artifacts }?.resolution

/**
 * The artifacts of [schemaSource], the session's when [schemaSource] is the text that they were built from. Builds new
 * artifacts in their place otherwise. Counts the call as a hit or a miss of [registryCacheStats].
 */
internal fun schemaArtifacts(schemaSource: String): SchemaArtifacts {
    val cached = sessionArtifacts
    if (cached != null && sessionKey == schemaSource) {
        cacheHits++
        lastWasHit = true
        return cached
    }
    cacheMisses++
    lastWasHit = false
    val parse = xdl.schema.Parser.parse(SCHEMA_DOC, schemaSource)
    val artifacts = when (parse) {
        is xdl.schema.ParseResult.Valid -> {
            val index = SchemaIndex.build(listOf(ParsedSchema(SCHEMA_DOC, parse.file, parse.sourceMap)))
            lastValidIndex = index
            SchemaArtifacts(
                parse,
                SchemaRegistry.buildFromParsed(listOf(ParsedNamedSchema(SCHEMA_DOC, parse.file, parse.sourceMap))),
                index,
            )
        }
        is xdl.schema.ParseResult.Invalid ->
            SchemaArtifacts(parse, null, lastValidIndex ?: SchemaIndex.EMPTY)
    }
    sessionKey = schemaSource
    sessionArtifacts = artifacts
    return artifacts
}

/**
 * The counts of the calls of [schemaArtifacts] in the session. [hits] counts those that returned the session's
 * artifacts, [misses] those that built new ones, and [lastWasHit] is whether the last call returned the session's.
 */
data class CacheStats(val hits: Int, val misses: Int, val lastWasHit: Boolean)

fun registryCacheStats(): CacheStats = CacheStats(cacheHits, cacheMisses, lastWasHit)

fun registryCacheStatsJson(): String = Json.Obj(
    listOf(
        "hits" to Json.Num(cacheHits.toLong()),
        "misses" to Json.Num(cacheMisses.toLong()),
        "last" to Json.Str(if (lastWasHit) "hit" else "miss"),
    ),
).render()

/**
 * Clears the session, as at the start of a process. A caller that runs unrelated cases in one process calls it before
 * each case. Otherwise [lastValidIndex] and [lastGoodResolution] carry the schema or the configuration of a case into
 * the next.
 */
fun resetSession() {
    sessionKey = null
    sessionArtifacts = null
    cacheHits = 0
    cacheMisses = 0
    lastWasHit = false
    lastGoodResolution = null
    lastValidIndex = null
}
