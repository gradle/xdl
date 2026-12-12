package xdl.lsp.support

import xdl.lsp.SemanticToken
import xdl.lsp.SemanticTokens

/** The integers one token takes in the `data` array that [SemanticTokens.encode] writes. */
internal const val INTS_PER_TOKEN = 5

/**
 * The tokens of [data] with absolute positions, as a client decodes the array that [SemanticTokens.encode] writes.
 * It is written apart from the encoder, since the server has no decoder.
 */
internal fun decodeSemanticTokens(data: IntArray): List<SemanticToken> {
    val out = ArrayList<SemanticToken>(data.size / INTS_PER_TOKEN)
    var line = 0
    var char = 0
    var i = 0
    while (i < data.size) {
        val deltaLine = data[i]
        val deltaStart = data[i + 1]
        line += deltaLine
        char = if (deltaLine == 0) char + deltaStart else deltaStart
        out.add(SemanticToken(line, char, data[i + 2], data[i + 3], data[i + 4]))
        i += INTS_PER_TOKEN
    }
    return out
}
