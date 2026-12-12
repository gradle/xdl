package xdl.playground

// The semantic tokens of a schema and of a configuration (`SemanticTokens` in `:xdl-lsp-core`), as spans of offsets
// and not as LSP lines and characters.

import xdl.eval.XdlsDocResolver
import xdl.json.Json
import xdl.lsp.SemanticToken
import xdl.lsp.SemanticTokens
import xdl.lsp.SemanticTokensLegend
import xdl.text.SourceMap

/**
 * A semantic token, from offset [start] to before offset [end] of its text, in UTF-16 code units. [type] is the name of
 * its type in [SemanticTokensLegend.tokenTypes], and [mods] is the bit set of its modifiers in that legend.
 */
data class SemanticTokenSpan(val start: Int, val end: Int, val type: String, val mods: Int)

fun semanticSchemaTokens(source: String): List<SemanticTokenSpan> {
    // The registry of the session resolves the `///` doc references, which `SemanticTokens.forXdls` highlights as the
    // names they spell (`docs/specs/xdls-doc-references.md` §5).
    val artifacts = schemaArtifacts(source)
    val parse = artifacts.parse
    val valid = parse as? xdl.schema.ParseResult.Valid
    val registry = artifacts.registry
    val docReferences =
        if (valid == null || registry == null) emptyList()
        else XdlsDocResolver(registry).resolveDocument(SCHEMA_DOC, valid.file, valid.sourceMap)
    return spansOf(SemanticTokens.forXdls(source, parse.sourceMap, valid, docReferences), parse.sourceMap)
}

fun semanticConfigTokens(source: String): List<SemanticTokenSpan> {
    val parse = xdl.data.Parser.parse(CONFIG_DOC, source)
    return spansOf(SemanticTokens.forXdl(source, parse.sourceMap, parse as? xdl.data.ParseResult.Valid), parse.sourceMap)
}

fun semanticSchemaToJson(source: String): String = renderSemantic(semanticSchemaTokens(source))

fun semanticConfigToJson(source: String): String = renderSemantic(semanticConfigTokens(source))

private fun spansOf(tokens: List<SemanticToken>, sm: SourceMap): List<SemanticTokenSpan> =
    tokens.map { t ->
        val start = sm.offsetOf(t.line + 1, t.character + 1)
        SemanticTokenSpan(start, start + t.length, SemanticTokensLegend.tokenTypes[t.type], t.modifiers)
    }

private fun renderSemantic(tokens: List<SemanticTokenSpan>): String =
    Json.Obj(
        listOf(
            "tokens" to Json.Arr(
                tokens.map { t ->
                    val entries = mutableListOf<Pair<String, Json>>(
                        "start" to Json.Num(t.start.toLong()),
                        "end" to Json.Num(t.end.toLong()),
                        "type" to Json.Str(t.type),
                    )
                    if (t.mods != 0) entries += "mods" to Json.Num(t.mods.toLong())
                    Json.Obj(entries)
                },
            ),
        ),
    ).render()
