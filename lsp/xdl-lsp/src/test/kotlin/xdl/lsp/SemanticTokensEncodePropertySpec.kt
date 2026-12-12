package xdl.lsp

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import xdl.lsp.support.INTS_PER_TOKEN
import xdl.lsp.support.decodeSemanticTokens
import kotlin.random.Random

/**
 * Properties of the LSP `data` array that [SemanticTokens.encode] writes, which only a client decodes: five integers
 * per token, deltas that decode to the tokens, and no check of the order of the tokens. [tokensArb] builds token
 * lists sorted by position, the precondition of [SemanticTokens.encode].
 */
class SemanticTokensEncodePropertySpec : FunSpec({

    test("output is exactly five ints per token") {
        checkAll(200, tokensArb) { tokens ->
            SemanticTokens.encode(tokens).size shouldBe tokens.size * INTS_PER_TOKEN
        }
    }

    test("deltas are non-negative and same-line deltas reconstruct the original absolute positions") {
        checkAll(200, tokensArb) { tokens ->
            val encoded = SemanticTokens.encode(tokens)
            for (v in encoded) (v >= 0) shouldBe true
            decodeSemanticTokens(encoded) shouldBe tokens
        }
    }

    test("encoding is order-sensitive but total: a shuffled token list still encodes without throwing") {
        // The tokens out of order, which `SemanticTokens.encode` does not check. Their deltas have no meaning, and
        // some are negative.
        checkAll(200, tokensArb, Arb.long()) { tokens, seed ->
            val shuffled = tokens.shuffled(Random(seed))
            val encoded = shouldNotThrowAny { SemanticTokens.encode(shuffled) }
            encoded.size shouldBe shuffled.size * INTS_PER_TOKEN
        }
    }
})

// region Generators
/**
 * One step of [fold]. [deltaLine] advances the line. [deltaCharOrAbsChar] advances the character on the same line,
 * and is the character on a new line. The other fields take any value, since the order of the tokens does not read
 * them.
 */
private data class Step(val deltaLine: Int, val deltaCharOrAbsChar: Int, val length: Int, val type: Int, val modifiers: Int)

private val stepArb: Arb<Step> = Arb.bind(
    Arb.int(0..3),
    Arb.int(0..30),
    Arb.int(1..20),
    Arb.int(0..10),
    Arb.int(0..7),
) { deltaLine, deltaCharOrAbsChar, length, type, modifiers -> Step(deltaLine, deltaCharOrAbsChar, length, type, modifiers) }

/**
 * The tokens of [steps], at absolute lines and characters. The line never decreases, nor the character on one line,
 * so the tokens are sorted by position, as [SemanticTokens.encode] requires.
 */
private fun fold(steps: List<Step>): List<SemanticToken> {
    var line = 0
    var char = 0
    val out = ArrayList<SemanticToken>(steps.size)
    for (s in steps) {
        line += s.deltaLine
        char = if (s.deltaLine > 0) s.deltaCharOrAbsChar else char + s.deltaCharOrAbsChar
        out += SemanticToken(line, char, s.length, s.type, s.modifiers)
    }
    return out
}

private val tokensArb: Arb<List<SemanticToken>> = Arb.list(stepArb, 0..40).map(::fold)
// endregion
