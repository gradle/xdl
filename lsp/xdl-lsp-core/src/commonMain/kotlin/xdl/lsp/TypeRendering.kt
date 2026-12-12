package xdl.lsp

// The text of a `TypeExpr` as the editor features show it: the form of `surfaceString`, with each type reference by
// its last segment. `renderTypeName` in `:xdl-eval` gives the text of a resolved type.

import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.TypeExpr
import xdl.schema.ast.surfaceString

fun renderTypeExpr(t: TypeExpr): String = t.surfaceString(qualified = false)

fun renderPropertyType(prop: PropertyDecl): String =
    renderTypeExpr(prop.type) + if (prop.optional) "?" else ""
