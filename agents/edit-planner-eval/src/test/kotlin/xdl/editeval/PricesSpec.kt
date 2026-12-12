package xdl.editeval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import xdl.json.Json

/** The cost of a turn, for each source of its price ([Prices]). */
class PricesSpec : FunSpec({

    /**
     * The `result` record of one turn of a Fable 5.2 run, with [model] and [basis] in its usage. Its cost is the price
     * that Claude Code 2.1.314 gave the turn, at the rates of Claude Opus 5.5.
     */
    fun result(model: String, basis: String) = Json.parse(
        """{"type": "result", "total_cost_usd": 0.1779872, "modelUsage": {"$model": {"inputTokens": 8, "outputTokens": 627,
          "cacheReadInputTokens": 152436, "cacheCreationInputTokens": 16866, "cacheCreationEphemeral5mInputTokens": 0,
          "cacheCreationEphemeral1hInputTokens": 16866, "costUSD": 0.1779872, "costBasis": "$basis"}}}""",
    ) as Json.Obj

    test("a model Claude Code does not know is priced from the eval's list") {
        val (cost, basis) = Prices.ofTurn(result("claude-fable-5-2", "unknown"))
        // The token counts of `result` at the rates of `Prices.LIST`.
        cost shouldBe (0.3254872 plusOrMinus 1e-9)
        basis shouldBe "eval-list"
    }

    test("a model Claude Code knows keeps Claude Code's price") {
        Prices.ofTurn(result("claude-fable-5-2", "list")) shouldBe (0.1779872 to "list")
    }

    test("a model neither knows keeps Claude Code's guess, and says so") {
        Prices.ofTurn(result("claude-someday-9", "unknown")) shouldBe (0.1779872 to "unknown")
    }
})
