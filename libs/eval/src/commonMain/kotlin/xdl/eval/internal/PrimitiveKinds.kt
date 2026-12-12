package xdl.eval.internal

// The conversions from the primitive kinds and values of the two ASTs to those of `:xdl-eval`, `PrimitiveKind` and
// `PrimitiveValue`. This file holds the five cases once. No classification, check of a default against its type or
// construction of a value repeats them.

import xdl.data.ast.BoolValue
import xdl.data.ast.FloatValue
import xdl.data.ast.IntValue
import xdl.data.ast.StringValue
import xdl.data.ast.SymbolValue
import xdl.data.ast.Value
import xdl.eval.PrimitiveKind
import xdl.eval.PrimitiveValue
import xdl.schema.ast.BoolLiteral
import xdl.schema.ast.FloatLiteral
import xdl.schema.ast.IntLiteral
import xdl.schema.ast.LiteralValue
import xdl.schema.ast.StringLiteral
import xdl.schema.ast.SymbolLiteral
import xdl.schema.ast.PrimitiveKind as AstPrimitiveKind

internal val AstPrimitiveKind.resolved: PrimitiveKind
    get() = when (this) {
        AstPrimitiveKind.Bool -> PrimitiveKind.Bool
        AstPrimitiveKind.Int -> PrimitiveKind.Int
        AstPrimitiveKind.Float -> PrimitiveKind.Float
        AstPrimitiveKind.String -> PrimitiveKind.String
        AstPrimitiveKind.Symbol -> PrimitiveKind.Symbol
    }

internal val LiteralValue.primitiveKind: PrimitiveKind
    get() = when (this) {
        is BoolLiteral -> PrimitiveKind.Bool
        is IntLiteral -> PrimitiveKind.Int
        is FloatLiteral -> PrimitiveKind.Float
        is StringLiteral -> PrimitiveKind.String
        is SymbolLiteral -> PrimitiveKind.Symbol
    }

internal fun LiteralValue.toPrimitiveValue(): PrimitiveValue = when (this) {
    is BoolLiteral -> PrimitiveValue.Bool(value)
    is IntLiteral -> PrimitiveValue.Int(value)
    is FloatLiteral -> PrimitiveValue.Float(value)
    is StringLiteral -> PrimitiveValue.Str(value)
    is SymbolLiteral -> PrimitiveValue.Sym(value)
}

internal val Value.primitiveKindOrNull: PrimitiveKind?
    get() = when (this) {
        is BoolValue -> PrimitiveKind.Bool
        is IntValue -> PrimitiveKind.Int
        is FloatValue -> PrimitiveKind.Float
        is StringValue -> PrimitiveKind.String
        is SymbolValue -> PrimitiveKind.Symbol
        else -> null
    }

internal fun Value.toPrimitiveValueOrNull(): PrimitiveValue? = when (this) {
    is BoolValue -> PrimitiveValue.Bool(value)
    is IntValue -> PrimitiveValue.Int(value)
    is FloatValue -> PrimitiveValue.Float(value)
    is StringValue -> PrimitiveValue.Str(value)
    is SymbolValue -> PrimitiveValue.Sym(value)
    else -> null
}
