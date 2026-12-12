package xdl.lsp

import xdl.eval.PrimitiveKind as EvalPrimitiveKind
import xdl.eval.ResolvedDefaultRule
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedList
import xdl.eval.ResolvedLiteral
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedPrimitive
import xdl.eval.ResolvedRangeMembership
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedSetMembership
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.renderResolvedLiteralBody
import xdl.schema.ast.ListType
import xdl.schema.ast.MapType
import xdl.schema.ast.PrimitiveKind as SchemaPrimitiveKind
import xdl.schema.ast.PrimitiveType
import xdl.schema.ast.TypeExpr
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionType

/**
 * The placeholders of a value in a completion snippet, by type, for the items of a property, of an activation and of a
 * value position. Each gives the value only, and the item of a property or of an activation writes the name and a
 * space before it.
 *
 * The placeholders are those of the type, and a schema default, such as `debug: Bool = true`, does not appear in them.
 * The placeholder of a `Float` is `0.0`, since an `Int` literal is not a `Float` (`README.md`, "Primitive Types"). The
 * placeholder of a `Symbol` keeps the `:` outside the tab stop, so that the author replaces only the name.
 */
object ValueSnippets {

    const val OPEN_BLOCK = "{\n  \$0\n}"

    /**
     * The empty map. It holds no tab stop, since after `[:` the parser accepts only separators and `]` (`README.md`,
     * "Map Types" and "Separators And Newlines").
     */
    const val EMPTY_MAP = "[:]"

    fun listPlaceholder(tabStop: Int = 0): String = "[\$$tabStop]"

    /**
     * The form of a `String` placeholder:
     *
     * - [Filled], `${N:""}`, whose default text `""` the editor selects, so that the first keystroke replaces the
     *   quotes too. It suits the item of a property, where the author can keep the `""` and move to the next tab stop;
     * - [Cursor], `"$N"`, the cursor between empty quotes. It suits an item at a value position, where the author
     *   types the text of the string.
     */
    enum class StringForm { Filled, Cursor }

    /** The placeholder of [t]. A union gives the placeholder of its first branch. */
    fun forResolvedType(t: ResolvedType): String = when (t) {
        is ResolvedPrimitive -> primitivePlaceholder(t.kind)
        is ResolvedList -> listPlaceholder()
        is ResolvedMap -> EMPTY_MAP
        is ResolvedRecord -> OPEN_BLOCK
        is ResolvedUnion -> t.branches.firstOrNull()?.let { forResolvedType(it) } ?: "\$0"
        is ResolvedRefinement -> forRefinement(t)
        // The type of a property is never a root, an extension or `ResolvedDefaultRule`, which stands only in a
        // `[default]` list or a `[String: default]` map.
        is ResolvedRoot, is ResolvedExtension, ResolvedDefaultRule -> "\$0"
    }

    private fun forRefinement(t: ResolvedRefinement): String = when (val p = t.predicate) {
        is ResolvedSetMembership -> setChoicePlaceholder(t.base.kind, p.values)
        is ResolvedRangeMembership -> rangeAwarePlaceholder(t.base.kind, p)
        else -> primitivePlaceholder(t.base.kind)
    }

    fun primitivePlaceholder(
        kind: EvalPrimitiveKind,
        tabStop: Int = 1,
        stringForm: StringForm = StringForm.Filled,
    ): String = when (kind) {
        EvalPrimitiveKind.Int -> "\${$tabStop:0}"
        EvalPrimitiveKind.Float -> "\${$tabStop:0.0}"
        EvalPrimitiveKind.Bool -> "\${$tabStop|true,false|}"
        EvalPrimitiveKind.String -> when (stringForm) {
            StringForm.Filled -> "\${$tabStop:\"\"}"
            StringForm.Cursor -> "\"\$$tabStop\""
        }
        EvalPrimitiveKind.Symbol -> ":\${$tabStop:name}"
    }

    fun setChoicePlaceholder(
        kind: EvalPrimitiveKind,
        values: List<ResolvedLiteral>,
        tabStop: Int = 1,
    ): String {
        val rendered = values.joinToString(",") { renderResolvedLiteralBody(it) }
        return when (kind) {
            EvalPrimitiveKind.Symbol -> ":\${$tabStop|$rendered|}"
            EvalPrimitiveKind.String -> "\"\${$tabStop|$rendered|}\""
            else -> "\${$tabStop|$rendered|}"
        }
    }

    fun rangeAwarePlaceholder(
        kind: EvalPrimitiveKind,
        pred: ResolvedRangeMembership,
        tabStop: Int = 1,
    ): String {
        // A `length` range bounds the length of a string, and not its value.
        if (pred.subject == xdl.eval.ResolvedPredicateSubject.Length) return primitivePlaceholder(kind, tabStop)
        val lo = renderResolvedLiteralBody(pred.lo)
        return when (kind) {
            EvalPrimitiveKind.Int, EvalPrimitiveKind.Float -> "\${$tabStop:$lo}"
            else -> primitivePlaceholder(kind, tabStop)
        }
    }

    /**
     * The placeholder of [t], a type of the AST, for the item of a property that completion builds from its
     * declaration in the schema.
     *
     * TODO: Give a [TypeRef] that names an alias of a primitive type the placeholder of that primitive. Today every
     * [TypeRef] gives an open block, whatever it names.
     */
    fun forSurfaceTypeExpr(t: TypeExpr): String = when (t) {
        is PrimitiveType -> schemaPrimitive(t.kind)
        is ListType -> listPlaceholder()
        is MapType -> EMPTY_MAP
        is TypeRef -> OPEN_BLOCK
        is UnionType -> "\$0" // The parser admits a union only in an alias.
        is xdl.schema.ast.RefinedType -> forSurfaceTypeExpr(t.base)
    }

    private fun schemaPrimitive(k: SchemaPrimitiveKind): String = primitivePlaceholder(
        when (k) {
            SchemaPrimitiveKind.Int -> EvalPrimitiveKind.Int
            SchemaPrimitiveKind.Float -> EvalPrimitiveKind.Float
            SchemaPrimitiveKind.Bool -> EvalPrimitiveKind.Bool
            SchemaPrimitiveKind.String -> EvalPrimitiveKind.String
            SchemaPrimitiveKind.Symbol -> EvalPrimitiveKind.Symbol
        }
    )

    /**
     * The text that an editor writes for [snippet] when the author takes the default of each tab stop. `${N:x}` gives
     * `x`, `${N|a,b,…|}` its first choice, and `$N` or `${N}` nothing. It is for an edit that holds no snippet syntax,
     * such as a `WorkspaceEdit`, so that it writes what the completion item writes.
     */
    fun toPlainText(snippet: String): String {
        var s = snippet
        s = CHOICE_PLACEHOLDER.replace(s) { it.groupValues[1].substringBefore(',') }
        s = DEFAULT_PLACEHOLDER.replace(s) { it.groupValues[1] }
        s = BARE_BRACED_PLACEHOLDER.replace(s, "")
        s = BARE_CURSOR.replace(s, "")
        return s.replace("\\$", "$")
    }

    // region Placeholder patterns
    // The `}` that closes a placeholder is escaped. A JVM regex admits a lone `}`, and Kotlin/JS builds a regex in
    // Unicode mode, where a lone `}` is a syntax error.

    private val CHOICE_PLACEHOLDER = Regex("""\$\{\d+\|([^|]*)\|\}""")
    private val DEFAULT_PLACEHOLDER = Regex("""\$\{\d+:([^}]*)\}""")
    private val BARE_BRACED_PLACEHOLDER = Regex("""\$\{\d+\}""")
    private val BARE_CURSOR = Regex("""\$\d+""")
    // endregion
}
