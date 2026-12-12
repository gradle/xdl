package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The text that [configSourceLiteral] writes for hand-built values, with no registry and no parse, as
 * [CompositionRenderingSpec] tests the text of the dump. The rules of the text are at [configSourceLiteral].
 */
class ConfigSourceLiteralSpec : FunSpec({

    val stringType = ResolvedPrimitive(PrimitiveKind.String)
    val intType = ResolvedPrimitive(PrimitiveKind.Int)

    fun str(s: String): EffectiveValue = EffectivePrimitive(PrimitiveValue.Str(s), stringType, -1, -1)
    fun int(i: Long): EffectiveValue = EffectivePrimitive(PrimitiveValue.Int(i), intType, -1, -1)
    fun sym(s: String): EffectiveValue = EffectivePrimitive(PrimitiveValue.Sym(s), stringType, -1, -1)

    test("a primitive renders via renderPrimitiveLiteral, including a symbol's ':name' form") {
        configSourceLiteral(str("a")) shouldBe "\"a\""
        configSourceLiteral(int(5)) shouldBe "5"
        configSourceLiteral(sym("cold")) shouldBe ":cold"
    }

    test("an empty list renders '[]'") {
        configSourceLiteral(EffectiveList(emptyList(), ResolvedList(stringType), -1, -1)) shouldBe "[]"
    }

    test("a non-empty list renders comma-separated elements in brackets") {
        val list = EffectiveList(listOf(str("a"), str("b")), ResolvedList(stringType), -1, -1)
        configSourceLiteral(list) shouldBe "[\"a\", \"b\"]"
    }

    test("an empty map renders '[:]', never '{}' (the dump grammar's brace form)") {
        configSourceLiteral(EffectiveMap(emptyList(), ResolvedMap(stringType, stringType), -1, -1)) shouldBe "[:]"
    }

    test("a non-empty map renders '[k: v, ...]' — config's own map-literal brackets, not dump's braces") {
        val map = EffectiveMap(
            entries = listOf(
                EffectiveMapEntry(str("foo"), str("bar"), -1, -1),
                EffectiveMapEntry(str("baz"), int(1), -1, -1),
            ),
            type = ResolvedMap(stringType, stringType),
            loc = -1,
            endLoc = -1,
        )
        configSourceLiteral(map) shouldBe "[\"foo\": \"bar\", \"baz\": 1]"
    }

    test("a nested list-of-lists/maps recurses") {
        val inner = EffectiveList(listOf(str("x"), str("y")), ResolvedList(stringType), -1, -1)
        val outer = EffectiveList(listOf(inner), ResolvedList(ResolvedList(stringType)), -1, -1)
        configSourceLiteral(outer) shouldBe "[[\"x\", \"y\"]]"

        val nestedMap = EffectiveMap(
            entries = listOf(EffectiveMapEntry(str("k"), inner, -1, -1)),
            type = ResolvedMap(stringType, ResolvedList(stringType)),
            loc = -1,
            endLoc = -1,
        )
        configSourceLiteral(nestedMap) shouldBe "[\"k\": [\"x\", \"y\"]]"
    }

    test("a record child nulls the whole literal (not expressible as a one-line value)") {
        val record = EffectiveRecord(
            properties = emptyList(),
            activeExtensions = emptyList(),
            type = ResolvedRecord(QName(listOf("Pizza"))),
            nameLoc = -1,
            nameEndLoc = -1,
            loc = -1,
            endLoc = -1,
        )
        configSourceLiteral(record) shouldBe null

        val listOfRecords = EffectiveList(listOf(record), ResolvedList(record.type), -1, -1)
        configSourceLiteral(listOfRecords) shouldBe null

        val mapOfRecords = EffectiveMap(
            entries = listOf(EffectiveMapEntry(str("k"), record, -1, -1)),
            type = ResolvedMap(stringType, record.type),
            loc = -1,
            endLoc = -1,
        )
        configSourceLiteral(mapOfRecords) shouldBe null
    }

    test("a poison or an already-composed value renders null") {
        val poison = EffectivePoison(
            contributors = listOf(PoisonContributor("a"), PoisonContributor("b")),
            detail = "(incomparable)",
            type = stringType,
            loc = -1,
            endLoc = -1,
        )
        configSourceLiteral(poison) shouldBe null

        // The declared type is `EffectiveValue`, so that the call takes the overload for an `EffectiveValue`. This spec
        // does not test the overload for an `EffectiveComposedList` in `ConfigSourceLiteral.kt`.
        val composed: EffectiveValue = EffectiveComposedList(
            elements = emptyList(),
            removed = emptyList(),
            type = ResolvedList(stringType),
            loc = -1,
            endLoc = -1,
        )
        configSourceLiteral(composed) shouldBe null
    }
})
