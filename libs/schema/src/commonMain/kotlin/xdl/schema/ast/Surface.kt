package xdl.schema.ast

/**
 * This type in the syntax of the schema language, with `…` for the predicate of a refinement: `Int`, `[Foo]`,
 * `[String: Bar]`, `A | B`, `Base where …`. Other modules show a type of the AST in this form.
 *
 * When [qualified] is false, a [TypeRef] is its last segment (`Name`); otherwise it is the name as written
 * (`pkg.Name`). The flag applies to the nested types too.
 */
fun TypeExpr.surfaceString(qualified: Boolean = true): String = when (this) {
    is PrimitiveType -> kind.name
    is TypeRef -> if (qualified) name.parts.joinToString(".") { it.name } else name.parts.last().name
    is ListType -> "[" + element.surfaceString(qualified) + "]"
    is MapType -> "[" + key.surfaceString(qualified) + ": " + value.surfaceString(qualified) + "]"
    is UnionType -> branches.joinToString(" | ") { it.type.surfaceString(qualified) }
    is RefinedType -> base.surfaceString(qualified) + " where …"
}
