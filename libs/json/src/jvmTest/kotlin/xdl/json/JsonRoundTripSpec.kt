package xdl.json

import io.kotest.assertions.withClue
import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.numericDouble
import io.kotest.property.arbitrary.of
import io.kotest.property.arbitrary.printableAscii
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll

/**
 * Two laws of [Json] over generated values: `parse(render(v))` reproduces `v`, and [Json.parse] fails with
 * [JsonParseException] and no other exception. Neither direction of the codec has a test oracle outside the
 * codec. A drift between them, a value whose text parses to another value, would reach every consumer with nothing
 * to detect it. A generated tree of every value kind covers the recursive shape and costs nothing but the
 * generator.
 *
 * The round-trip does not return an equal value in one case, the collapse `formatReal` in `Json.kt`
 * describes. [normalize] applies that rule to the expected side, so a failure is a drift.
 */
@OptIn(ExperimentalKotest::class) // The constructor of `PropTestConfig` takes the experimental `LabelsReporter`.
class JsonRoundTripSpec : FunSpec({

    test("parse(render(v)) reproduces v, modulo the whole-valued-Real collapse") {
        checkAll(PropTestConfig(seed = SEED, iterations = 300), arbJsonValue) { v ->
            val text = v.render()
            withClue("rendered: $text") { sameBits(Json.parse(text), normalize(v)) shouldBe true }
        }
    }

    test("a whole-valued Real re-parses as a Num — the one node-identity collapse") {
        // See `formatReal` in `Json.kt`.
        Json.Real(1.0).render() shouldBe "1"
        Json.parse(Json.Real(1.0).render()) shouldBe Json.Num(1)
        Json.parse(Json.Real(0.0).render()) shouldBe Json.Num(0)
        normalize(Json.Real(1.0)) shouldBe Json.Num(1)
    }

    test("negative zero round-trips exactly as -0.0, by raw bits") {
        val reparsed = Json.parse(Json.Real(-0.0).render())
        (reparsed as Json.Real).value.toRawBits() shouldBe (-0.0).toRawBits()
        normalize(Json.Real(-0.0)) shouldBe Json.Real(-0.0)
    }

    test("a Num round-trips as itself at both ends of Long's range") {
        Json.parse(Json.Num(Long.MAX_VALUE).render()) shouldBe Json.Num(Long.MAX_VALUE)
        Json.parse(Json.Num(Long.MIN_VALUE).render()) shouldBe Json.Num(Long.MIN_VALUE)
    }

    test("parse either succeeds or throws JsonParseException, never any other exception type") {
        // The contract is at `Json.parse`.
        checkAll(PropTestConfig(seed = SEED, iterations = 300), arbJsonIshString) { s ->
            runCatching { Json.parse(s) }.onFailure { it.shouldBeInstanceOf<JsonParseException>() }
        }
    }
})

// region Round-trip semantics

/**
 * The expected side of the round-trip. It replaces each [Json.Real] that `formatReal` in `Json.kt` collapses
 * with the [Json.Num] it parses back to. The test is the same raw-bits comparison as there. The two then agree
 * on which values collapse.
 */
private fun normalize(v: Json): Json = when (v) {
    is Json.Real -> {
        val long = v.value.toLong()
        if (long.toDouble().toRawBits() == v.value.toRawBits()) Json.Num(long) else v
    }
    is Json.Arr -> Json.Arr(v.items.map(::normalize))
    is Json.Obj -> Json.Obj(v.entries.map { (k, e) -> k to normalize(e) })
    else -> v
}

/** Whether [a] and [b] are structurally equal, where two [Json.Real]s are equal when their raw bits are. */
private fun sameBits(a: Json, b: Json): Boolean = when {
    a is Json.Real && b is Json.Real -> a.value.toRawBits() == b.value.toRawBits()
    a is Json.Arr && b is Json.Arr ->
        a.items.size == b.items.size && a.items.indices.all { sameBits(a.items[it], b.items[it]) }
    a is Json.Obj && b is Json.Obj ->
        a.entries.size == b.entries.size &&
            a.entries.indices.all { i ->
                a.entries[i].first == b.entries[i].first && sameBits(a.entries[i].second, b.entries[i].second)
            }
    else -> a == b
}

// endregion

// region Generators

/** A fixed seed, so that every run reproduces a failure of a law. */
private const val SEED = 20260812L

/**
 * The characters that exercise the escape table of [Json.render] and the unescaping of [Json.parse]:
 *
 * - the two structural characters of a string, `"` and `\`;
 * - the three control characters with a short escape;
 * - a control character without one;
 * - a non-ASCII character.
 */
private val hostileCodepoints: Arb<Codepoint> = Arb.of(
    listOf('"', '\\', '\n', '\r', '\t', '\u0000', 'é').map { Codepoint(it.code) },
)
private val arbHostileString: Arb<String> = Arb.string(0..10, Arb.choice(Codepoint.printableAscii(), hostileCodepoints))

/**
 * The three number paths: a [Json.Num], a whole-valued [Json.Real], the case [normalize] rewrites, and a
 * fractional [Json.Real], which [Json.render] writes with `Double.toString`. Every draw is finite, as [Json.Real]
 * requires. [JsonSpec] covers a non-finite number where it can arrive, as a literal that overflows at parse time.
 *
 * Deliberate: `Arb.numericDouble` draws finite values only. `Arb.double()` has `NaN` and the infinities among
 * its edge cases, and a draw of one would fail at construction instead of in the round-trip.
 */
private val arbJsonNum: Arb<Json> = Arb.choice(
    Arb.long(-1_000_000L..1_000_000L).map { Json.Num(it) },
    Arb.long(-1_000_000L..1_000_000L).map { Json.Real(it.toDouble()) },
    Arb.numericDouble(-1_000_000.0, 1_000_000.0).map { Json.Real(it) },
    Arb.of(Json.Num(0), Json.Num(Long.MAX_VALUE), Json.Num(Long.MIN_VALUE), Json.Real(-0.0), Json.Real(0.0)),
)

/**
 * A value nested at most [depth] levels deep. The keys of an object are independent draws, so duplicate keys
 * occur.
 *
 * Deliberate: kotest-property 6.1.11 has no depth-bounded recursive combinator (no `Arb.recursive`), so this
 * function passes the depth down.
 */
private fun arbJson(depth: Int): Arb<Json> {
    val leaves: List<Arb<Json>> = listOf(
        arbHostileString.map { Json.Str(it) },
        arbJsonNum,
        Arb.boolean().map { Json.Bool(it) },
        Arb.constant(Json.Null),
    )
    if (depth <= 0) return Arb.choice(leaves)
    val containers: List<Arb<Json>> = listOf(
        Arb.list(Arb.bind(arbHostileString, arbJson(depth - 1)) { k, v -> k to v }, 0..4).map { Json.Obj(it) },
        Arb.list(arbJson(depth - 1), 0..4).map { Json.Arr(it) },
    )
    return Arb.choice(leaves + containers)
}

private val arbJsonValue: Arb<Json> = arbJson(3)

/**
 * The alphabet of [arbJsonIshString]:
 *
 * - the six structural characters of JSON;
 * - `"` and `\`, the string delimiter and the escape character;
 * - space and newline;
 * - the digits and the lowercase letters;
 * - the other characters of a number, `.`, `+`, `-` and `E`.
 *
 * Of the 300 strings the test draws from [SEED] with kotest-property 6.1.11, 299 are malformed JSON, and the
 * parser rejects 85 after their first character. Those reach the parser's number, string and bracket paths.
 */
private val jsonIshAlphabet: List<Char> =
    ('0'..'9').toList() + ('a'..'z').toList() +
        listOf('{', '}', '[', ']', '"', ',', ':', '\\', ' ', '.', '\n', '+', '-', 'E')

private val arbJsonIshString: Arb<String> = Arb.list(Arb.element(jsonIshAlphabet), 0..80).map { it.joinToString("") }

// endregion
