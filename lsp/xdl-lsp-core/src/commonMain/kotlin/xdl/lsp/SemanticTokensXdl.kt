package xdl.lsp

import xdl.data.ast.AnonymousBlock
import xdl.data.ast.ConfigFile
import xdl.data.ast.IdentifierValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.Value
import xdl.text.SourceMap

/**
 * The refinement pass of [SemanticTokens] over the AST of a configuration. This pass reads only the syntax, with no
 * schema. A rule of a `[default]` list or a `[String: default]` map is then an ordinary block at a value position.
 */
object SemanticTokensXdl {

    /**
     * The tokens of the names of [file], keyed by offset.
     *
     * @throws IllegalArgumentException when a token starts outside the text of [sm].
     */
    fun refine(file: ConfigFile, sm: SourceMap): Map<Int, SemanticToken> {
        val out = HashMap<Int, SemanticToken>()
        for (body in file.bodies) visitTopLevelBody(body, sm, out)
        return out
    }

    private fun visitTopLevelBody(body: NamedBlock, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        // A top-level head names a root by its block name, or a root-headed preset. It takes the token type of a
        // body's block name in a schema.
        for (component in body.head) out.putQualified(component.parts, sm, SemanticTokensLegend.TYPE_PROPERTY)
        for (prop in body.properties) visitPropertyAssignment(prop, sm, out)
    }

    private fun visitPropertyAssignment(prop: PropertyAssignment, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        out.put(prop.name.loc, sm, prop.name.name.length, SemanticTokensLegend.TYPE_PROPERTY)
        visitValue(prop.value, sm, out)
    }

    private fun visitValue(value: Value, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        when (value) {
            is NamedBlock -> {
                // A typed record, or a rule of a `[default]` list or a `[String: default]` map, whose head names a
                // declaration or a preset.
                for (component in value.head) out.putQualified(component.parts, sm, SemanticTokensLegend.TYPE_TYPE)
                for (p in value.properties) visitPropertyAssignment(p, sm, out)
            }
            is AnonymousBlock -> {
                for (p in value.properties) visitPropertyAssignment(p, sm, out)
            }
            is ListValue -> for (e in value.elements) visitValue(e, sm, out)
            is MapValue -> for (entry in value.entries) {
                visitValue(entry.key, sm, out)
                visitValue(entry.value, sm, out)
            }
            is IdentifierValue -> {
                // A map key written as an identifier, the short form of a string, takes the token of a property
                // name.
                out.put(value.loc, sm, value.name.length, SemanticTokensLegend.TYPE_PROPERTY)
            }
            else -> Unit  // a literal, which the base pass types
        }
    }
}
