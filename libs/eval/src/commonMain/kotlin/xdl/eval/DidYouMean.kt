package xdl.eval

import xdl.annotations.StableContract

/**
 * The "did you mean" suffix of a diagnostic of an unknown name. It builds the suffix from the candidates that the
 * caller gives for the position of the name, by the closeness of `docs/specs/schema-registry.md` §5.1.
 *
 * It is public so that another module suggests names at an unknown head or property of a rule as the evaluator does.
 */
object DidYouMean {
    private const val MIN_PREFIX_LEN = 4

    /**
     * The distance of a prefix match, which sorts it before every other match. An exact match is not a candidate, so
     * no edit distance is 0.
     */
    private const val PREFIX_MATCH_DISTANCE = 0

    /**
     * The candidates that the suffix of [suggest] names for [unknown], closest first and then by name. A producer
     * carries them in the [DiagnosticData.Suggestions] of its diagnostic, so that a consumer reads them there, not in
     * the message. The list is empty when no candidate is close enough, and when more than [maxResults] are.
     */
    fun suggestNames(
        unknown: String,
        candidates: Collection<String>,
        maxDistance: Int = 2,
        maxResults: Int = 3,
    ): List<String> {
        if (candidates.isEmpty()) return emptyList()

        data class Match(val name: String, val distance: Int)
        val matches = ArrayList<Match>()
        for (cand in candidates) {
            if (cand == unknown) continue
            if (isPrefixMatch(unknown, cand)) {
                matches += Match(cand, PREFIX_MATCH_DISTANCE)
                continue
            }
            val d = damerauLevenshtein(unknown, cand)
            if (d in 1..maxDistance) matches += Match(cand, d)
        }
        if (matches.isEmpty()) return emptyList()

        val sorted = matches.sortedWith(compareBy({ it.distance }, { it.name }))
        if (sorted.size > maxResults) return emptyList()

        return sorted.map { it.name }
    }

    @StableContract
    fun suggest(
        unknown: String,
        candidates: Collection<String>,
        maxDistance: Int = 2,
        maxResults: Int = 3,
    ): String? = formatSuffix(suggestNames(unknown, candidates, maxDistance, maxResults))

    /**
     * The suffix `; did you mean '…'?` that names [names]. The caller writes [names] as the message shows them, such
     * as the literals that [xdl.eval.internal.RefinementChecker] suggests. The producers of a did-you-mean share it, so
     * that their suffixes read alike.
     */
    fun formatSuffix(names: List<String>): String? = when (names.size) {
        0 -> null
        1 -> "; did you mean '${names[0]}'?"
        else -> "; did you mean one of " + names.joinToString(", ") { "'$it'" } + "?"
    }

    private fun isPrefixMatch(unknown: String, cand: String): Boolean {
        // Both names have `MIN_PREFIX_LEN` characters at least, so that `j` does not match `javaLib`.
        if (unknown.length < MIN_PREFIX_LEN || cand.length < MIN_PREFIX_LEN) return false
        return unknown.startsWith(cand) || cand.startsWith(unknown)
    }

    private fun damerauLevenshtein(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        if (n == 0) return m
        if (m == 0) return n
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) d[i][0] = i
        for (j in 0..m) d[0][j] = j
        for (i in 1..n) {
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                d[i][j] = minOf(
                    d[i - 1][j] + 1,
                    d[i][j - 1] + 1,
                    d[i - 1][j - 1] + cost,
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
                }
            }
        }
        return d[n][m]
    }
}
