package xdl.lsp.support

// The fixtures of the specs that run the features of the server over documents with no coordinator. They build a
// registry and a schema index from the `.xdls` documents, read a position as an offset, and give find-references and
// rename their inputs across files, with drivers that call them.

import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.WorkspaceEdit
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.defaults.DefaultsComposer
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveDefinition
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.lsp.DocReferenceIndex
import xdl.lsp.EffectiveValueFinder
import xdl.lsp.FindReferences
import xdl.lsp.FoundNode
import xdl.lsp.NamedElement
import xdl.lsp.NamedElementFinder
import xdl.lsp.ParsedSchema
import xdl.lsp.ParsedXdl
import xdl.lsp.Positions
import xdl.lsp.RefTarget
import xdl.lsp.Rename
import xdl.lsp.RenameInfo
import xdl.lsp.RuleSlots
import xdl.lsp.SchemaIndex
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser
import xdl.text.SourceMap

internal fun buildRegistry(xdlsDocs: List<LspDoc>): SchemaRegistry {
    val named = xdlsDocs.map { NamedSchema(it.uri, it.text) }
    return when (val r = SchemaRegistry.build(named)) {
        is RegistryBuildResult.Built -> r.registry
        is RegistryBuildResult.Errors -> SchemaRegistry.build(emptyList()).let {
            (it as RegistryBuildResult.Built).registry
        }
    }
}

internal fun buildIndex(xdlsDocs: List<LspDoc>): SchemaIndex {
    val parsed = xdlsDocs.mapNotNull { doc ->
        when (val pr = SchemaParser.parse(doc.uri, doc.text)) {
            is SchemaParseResult.Valid -> ParsedSchema(doc.uri, pr.file, pr.sourceMap)
            is SchemaParseResult.Invalid -> null
        }
    }
    return SchemaIndex.build(parsed)
}

/** The inputs that find-references and rename take across the documents of one context, built by [crossFileFixture]. */
internal data class CrossFileFixture(
    val registry: SchemaRegistry,
    val index: SchemaIndex,
    val schemas: List<ParsedSchema>,
    val xdlDocs: List<ParsedXdl>,
    /** The trees of the `.xdl` documents that evaluate, in place of the coordinator's cache of evaluations. */
    val effectiveDefinitions: Map<String, EffectiveDefinition>,
)

/**
 * The [CrossFileFixture] of [docs], each a URI and a text, read as a schema or a configuration by its extension. With
 * [withDefaults], the `[default]` rules of every configuration compose at the layer `settings`, and each configuration
 * is evaluated against the result.
 */
internal fun crossFileFixture(vararg docs: Pair<String, String>, withDefaults: Boolean = false): CrossFileFixture {
    val xdlsDocs = docs.filter { it.first.endsWith(".xdls") }.map { LspDoc(it.first, it.second) }
    val xdlDocs = docs.filter { it.first.endsWith(".xdl") }.map { LspDoc(it.first, it.second) }
    val schemas = xdlsDocs.mapNotNull { doc ->
        (SchemaParser.parse(doc.uri, doc.text) as? SchemaParseResult.Valid)?.let {
            ParsedSchema(doc.uri, it.file, it.sourceMap)
        }
    }
    val parsedXdl = xdlDocs.mapNotNull { doc ->
        (DataParser.parse(doc.uri, doc.text) as? DataParseResult.Valid)?.let {
            ParsedXdl(doc.uri, it.file, it.sourceMap, descriptorRole = null)
        }
    }
    val registry = buildRegistry(xdlsDocs)
    // The effective trees then hold the ghost properties that the rules supply (`EffectiveProperty.isGhost`),
    // which find-references from a rule matches.
    val defaults = if (withDefaults) {
        DefaultsComposer.resolve(
            registry, parsedXdl.flatMap { DefaultsComposer.extract(it.uri, it.file, registry) }, "settings",
        ).environment
    } else {
        DefaultsEnvironment.EMPTY
    }
    val effectiveDefinitions = parsedXdl.mapNotNull { px ->
        Evaluator.evaluate(
            registry, px.file, px.sourceMap, defaults,
            defaultsRuleResolver = DefaultsComposer.ruleResolver,
        ).definition?.let { px.uri to it }
    }.toMap()
    return CrossFileFixture(
        registry = registry,
        index = SchemaIndex.build(schemas),
        schemas = schemas,
        xdlDocs = parsedXdl,
        effectiveDefinitions = effectiveDefinitions,
    )
}

// region Find-references and rename drivers over a CrossFileFixture
// The entry points of find-references and rename, called with the arguments that `Coordinator` passes, so that a
// spec gives only a cursor and its expectation.

/**
 * The offset of [part] in the first occurrence of [needle] in this text. A spec names a position by a phrase, so
 * that the position follows the text when the fixture is reformatted.
 */
internal fun String.offsetOf(needle: String, part: String = needle): Int {
    val start = indexOf(needle)
    check(start >= 0) { "'$needle' not found" }
    val within = needle.indexOf(part)
    check(within >= 0) { "'$part' is not in '$needle'" }
    return start + within
}

/** The range of [part] in the first occurrence of [needle] in this text. */
internal fun String.rangeOf(needle: String, part: String = needle): Range {
    val start = offsetOf(needle, part)
    return Positions.rangeFor(start, start + part.length, SourceMap.build(this))
}

internal fun loc(uri: String, sl: Int, sc: Int, el: Int, ec: Int): Location =
    Location(uri, Range(Position(sl, sc), Position(el, ec)))

/**
 * The target of [FindReferences.targetAt] at [offset] of [uri]. With [cached], it reads the fixture's effective tree
 * first, as the coordinator does, and otherwise only the AST.
 */
internal fun CrossFileFixture.targetAt(uri: String, offset: Int, cached: Boolean = true): RefTarget? {
    val xdl = xdlDocs.firstOrNull { it.uri == uri }
    val found = if (cached) effectiveDefinitions[uri]?.let { EffectiveValueFinder.find(it, offset) } else null
    return FindReferences.targetAt(
        uri, offset, registry, index, schemas, xdl?.file, xdl?.sourceMap, xdl?.descriptorRole, found, DocReferenceIndex.of(registry),
    )
}

/** The references of [FindReferences.referencesTo] to the target that [targetAt] finds at [offset] of [uri]. */
internal fun CrossFileFixture.referencesAt(
    uri: String,
    offset: Int,
    includeDeclaration: Boolean = true,
    cached: Boolean = true,
): List<Location> {
    val target = targetAt(uri, offset, cached) ?: return emptyList()
    return FindReferences.referencesTo(
        target, schemas, xdlDocs, effectiveDefinitions, includeDeclaration, registry, { registry },
        DocReferenceIndex.of(registry), { index },
    )
}

/** The result of [Rename.prepareAt] at [offset] of [uri], with [cached] read as for [targetAt]. */
internal fun CrossFileFixture.prepareRenameAt(uri: String, offset: Int, cached: Boolean = true): RenameInfo? {
    val xdl = xdlDocs.firstOrNull { it.uri == uri }
    return Rename.prepareAt(
        uri, offset, registry, index, schemas, xdl?.file, xdl?.sourceMap, xdl?.descriptorRole,
        if (cached) effectiveDefinitions[uri] else null,
        docRefs = DocReferenceIndex.of(registry),
    )
}

/** The edit of a rename from [offset] of [uri] to [newName], with no change when nothing there is renamed. */
internal fun CrossFileFixture.renameAt(uri: String, offset: Int, newName: String): WorkspaceEdit {
    val info = prepareRenameAt(uri, offset) ?: return WorkspaceEdit(emptyMap())
    return Rename.computeEdits(
        info, newName, schemas, xdlDocs, effectiveDefinitions, { registry }, DocReferenceIndex.of(registry),
    ) { index }
}
// endregion

/**
 * The result of a request at [cursorOffset] read as `cacheFirstXdl` in `Coordinator.kt` reads it: [fromCache] on the
 * node that [EffectiveValueFinder] finds in the effective tree, then [fromLive] on the element that
 * [NamedElementFinder] finds in the AST. The tree is the evaluation of [parsed], with no defaults.
 */
internal fun <T> cacheFirstXdl(
    registry: SchemaRegistry,
    index: SchemaIndex,
    parsed: DataParseResult.Valid,
    cursorOffset: Int,
    fromCache: (FoundNode, SourceMap, SchemaIndex) -> T?,
    fromLive: (NamedElement, SchemaIndex) -> T?,
): T? {
    val cached = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap).definition
    cached?.let { def ->
        EffectiveValueFinder.find(def, cursorOffset)?.let { found ->
            fromCache(found, parsed.sourceMap, index)?.let { return it }
        }
    }
    val slots = RuleSlots.of(parsed.file, registry, role = null)
    val element = NamedElementFinder.find(parsed.file, cursorOffset, parsed.sourceMap, slots) ?: return null
    return fromLive(element, index)
}

internal fun positionToOffset(text: String, line: Int, character: Int): Int {
    var i = 0
    var l = 0
    while (i < text.length && l < line) {
        if (text[i] == '\n') l++
        i++
    }
    return (i + character).coerceAtMost(text.length)
}
