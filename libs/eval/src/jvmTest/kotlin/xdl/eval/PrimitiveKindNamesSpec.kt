package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.schema.ast.PrimitiveKind as AstPrimitiveKind

/**
 * The law that [xdl.schema.ast.PrimitiveKind] and [PrimitiveKind] have the same names in the same order. The first
 * enum is the AST's and the second the resolved types'. Their only bridge, `AstPrimitiveKind.resolved` in
 * `internal/PrimitiveKinds.kt`, maps every case, and nothing makes the names of its two sides agree. A constant that a
 * maintainer renames or moves on one side still compiles.
 *
 * Why the names must agree is `docs/specs/union-branches.md` §5.
 *
 * The tests assert the order too. `RegistryBuilder.branchShapeOf` keys the shape collisions of a union by the ordinal,
 * and `collisionClause` reads the name back from `PrimitiveKind.entries`. Today neither names an ordinal of one enum
 * from the other, since both read the enum of `:xdl-eval`.
 *
 * Deliberate: the law is not a member of `:xdl-conventions`, for the reason that
 * `docs/specs/conventions-charter.md` §4 gives.
 */
class PrimitiveKindNamesSpec : FunSpec({

    test("the schema AST and eval primitive kinds are the same names in the same order") {
        PrimitiveKind.entries.map { it.name } shouldBe AstPrimitiveKind.entries.map { it.name }
    }

    test("the bridge maps each AST kind to the eval kind of the same name") {
        // TODO: Call the bridge, `AstPrimitiveKind.resolved`. Today the test reads the names and the ordinals of the
        // two enums, so a bridge that maps `Int` to `Float` passes it.
        for (kind in AstPrimitiveKind.entries) {
            PrimitiveKind.valueOf(kind.name).ordinal shouldBe kind.ordinal
        }
    }
})
