package xdl.editeval

import xdl.json.Json
import java.io.File

/**
 * The cost of a turn. Claude Code prices each model of a turn in the `modelUsage` of its `result` record. The source
 * of the price is in `costBasis`, which is [BASIS_LIST] when Claude Code has the list price of the model. A Claude
 * Code release that predates a model reports [BASIS_UNKNOWN] and prices it as another model. For example,
 * version 2.1.314 priced `claude-fable-5-2` at the rates of Claude Opus 5.5, half of its input and output price.
 *
 * For such a model of [LIST], this object computes the cost from the token counts, with the basis [BASIS_EVAL_LIST]. A
 * model with no list price in either keeps the cost of Claude Code, with the basis [BASIS_UNKNOWN].
 */
object Prices {

    /** A list price in dollars per million tokens. */
    class Price(val input: Double, val output: Double, val cacheRead: Double)

    private const val TOKENS_PER_PRICE = 1_000_000

    /** The price of a cache write held for 5 minutes, as a multiple of [Price.input]. */
    private const val CACHE_WRITE_5M_FACTOR = 1.25

    /** The price of a cache write held for 1 hour, as a multiple of [Price.input]. */
    private const val CACHE_WRITE_1H_FACTOR = 2.0

    const val BASIS_LIST = "list"
    const val BASIS_EVAL_LIST = "eval-list"
    const val BASIS_UNKNOWN = "unknown"

    /**
     * The list prices of the models that a Claude Code release may have no price for (Anthropic's price list of
     * 2026-11-03).
     */
    val LIST: Map<String, Price> = mapOf(
        "claude-fable-5-2" to Price(input = 8.0, output = 40.0, cacheRead = 0.20),
    )

    /** The cost of one turn and its basis: `list`, `eval-list` or `unknown`, the least certain of its models. */
    fun ofTurn(result: Json.Obj?): Pair<Double, String> {
        val models = (result?.get("modelUsage") as? Json.Obj)?.entries.orEmpty()
        if (models.isEmpty()) return num(result, "total_cost_usd") to BASIS_LIST
        var basis = BASIS_LIST
        val cost = models.sumOf { (model, u) ->
            val usage = u as? Json.Obj
            val price = LIST[model]
            when {
                (usage?.get("costBasis") as? Json.Str)?.value != BASIS_UNKNOWN -> num(usage, "costUSD")
                price != null -> {
                    if (basis == BASIS_LIST) basis = BASIS_EVAL_LIST
                    (num(usage, "inputTokens") * price.input + num(usage, "outputTokens") * price.output +
                        num(usage, "cacheReadInputTokens") * price.cacheRead +
                        num(usage, "cacheCreationEphemeral5mInputTokens") * price.input * CACHE_WRITE_5M_FACTOR +
                        num(usage, "cacheCreationEphemeral1hInputTokens") * price.input * CACHE_WRITE_1H_FACTOR) / TOKENS_PER_PRICE
                }
                else -> { basis = BASIS_UNKNOWN; num(usage, "costUSD") }
            }
        }
        return cost to basis
    }

    /** The cost of every turn of [runDir], from its streams ([Runner.turnStream]), in turn order. */
    fun ofRun(runDir: File): List<Pair<Double, String>> =
        runDir.listFiles { f -> Runner.TURN_STREAM.matches(f.name) }.orEmpty()
            .sortedBy { Runner.TURN_STREAM.matchEntire(it.name)!!.groupValues[1].toInt() }
            .map { stream ->
                val result = stream.readLines().asReversed().firstNotNullOfOrNull { line ->
                    (runCatching { Json.parse(line) }.getOrNull() as? Json.Obj)?.takeIf { (it["type"] as? Json.Str)?.value == "result" }
                }
                ofTurn(result)
            }

    /** The least certain of [bases]. */
    fun basis(bases: List<String>): String = when {
        BASIS_UNKNOWN in bases -> BASIS_UNKNOWN
        BASIS_EVAL_LIST in bases -> BASIS_EVAL_LIST
        else -> BASIS_LIST
    }

    private fun num(o: Json.Obj?, key: String): Double = when (val v = o?.get(key)) {
        is Json.Num -> v.value.toDouble(); is Json.Real -> v.value; else -> 0.0
    }
}
