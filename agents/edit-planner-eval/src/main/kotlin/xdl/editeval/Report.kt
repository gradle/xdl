package xdl.editeval

import xdl.editeval.Grade.Outcome
import xdl.json.Json
import java.io.File

/**
 * The exit code of `xdl-eval report` with [args]. Writes these files in the directory that [args] names, from every
 * run record ([Runner.RUN_RECORD]) under it, and prints the last two:
 *
 * - `runs.csv`, one row per run record;
 * - `summary.md`, the metrics of `docs/specs/edit-planner-eval.md` §7 per skill variant, model and task class;
 * - `paired.md`, the comparison of the two variants ([Paired]).
 */
internal fun report(args: List<String>): Int {
    val out = File(args.singleOrNull() ?: run { System.err.println("usage: xdl-eval report <out>"); return 2 })
    val rows = out.walkTopDown().filter { it.name == Runner.RUN_RECORD }.map { Json.parse(it.readText()) as Json.Obj }.toList()
    if (rows.isEmpty()) { System.err.println("xdl-eval: no run.json under $out"); return 2 }

    fun str(o: Json.Obj, k: String) = (o[k] as? Json.Str)?.value.orEmpty()
    fun num(o: Json.Obj, k: String): Double = when (val v = (o["total"] as? Json.Obj)?.get(k)) {
        is Json.Num -> v.value.toDouble(); is Json.Real -> v.value; else -> 0.0
    }
    fun tokens(o: Json.Obj) = num(o, "input_tokens") + num(o, "cache_creation_input_tokens") + num(o, "cache_read_input_tokens") + num(o, "output_tokens")

    val columns = listOf("task", "class", "variant", "model", "run", "outcome", "matched", "skill", "skill_used", "input_tokens", "cache_creation_input_tokens",
        "cache_read_input_tokens", "output_tokens", "thinking_tokens", "tokens", "cost_usd", "api_calls", "tool_calls", "duration_ms",
        "client_calls", "client_refusals", "references_read")
    File(out, "runs.csv").writeText(buildString {
        append(columns.joinToString(",")).append('\n')
        rows.sortedWith(compareBy({ str(it, "task") }, { str(it, "variant") }, { str(it, "model") })).forEach { o ->
            val calls = (o["clientCalls"] as? Json.Arr)?.items.orEmpty().filterIsInstance<Json.Obj>()
            val refs = (o["read"] as? Json.Arr)?.items.orEmpty().count { (it as? Json.Str)?.value?.contains("/reference/") == true }
            append(listOf(
                str(o, "task"), str(o, "class"), str(o, "variant"), str(o, "model"), (o["run"] as? Json.Num)?.value.toString(),
                str(o, "outcome"), str(o, "matched"), str(o, "skill"), (o["skillUsed"] as? Json.Bool)?.value ?: false,
                num(o, "input_tokens"), num(o, "cache_creation_input_tokens"), num(o, "cache_read_input_tokens"), num(o, "output_tokens"),
                num(o, "thinking_tokens"), tokens(o), num(o, "cost_usd"), num(o, "api_calls"), num(o, "tool_calls"), num(o, "duration_ms"),
                calls.size, calls.count { (it["exit"] as? Json.Num)?.value == Client.EXIT_REFUSED.toLong() }, refs,
            ).joinToString(",") { v -> v.toString().let { if (it.contains(',')) "\"$it\"" else it } }).append('\n')
        }
    })

    fun median(xs: List<Double>) = xs.sorted().let { if (it.isEmpty()) 0.0 else if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
    val groups = rows.filter { str(it, "outcome") != Outcome.ERROR.label }.groupBy { Triple(str(it, "variant"), str(it, "model"), str(it, "class")) }.toSortedMap(compareBy<Triple<String, String, String>> { it.first }.thenBy(Paired.MODEL_ORDER) { it.second }.thenBy { it.third })
    File(out, "summary.md").writeText(buildString {
        append("| variant | model | class | runs | skill used | pass | valid but wrong | invalid | other | median tokens | median cost | median model calls | median tool calls |\n")
        append("|---|---|---|---|---|---|---|---|---|---|---|---|---|\n")
        groups.forEach { (k, rs) ->
            val n = rs.size
            fun share(outcome: Outcome) = rs.count { str(it, "outcome") == outcome.label } * 100 / n
            val other = 100 - share(Outcome.PASS) - share(Outcome.VALID_BUT_WRONG) - share(Outcome.INVALID)
            val used = rs.count { (it["skillUsed"] as? Json.Bool)?.value == true } * 100 / n
            append("| ${k.first} | ${k.second} | ${k.third} | $n | $used% | ${share(Outcome.PASS)}% | ${share(Outcome.VALID_BUT_WRONG)}% | ${share(Outcome.INVALID)}% | $other% | ")
            append(String.format(java.util.Locale.ROOT, "%.0f | $%.4f | %.0f | %.0f |\n", median(rs.map(::tokens)), median(rs.map { num(it, "cost_usd") }),
                median(rs.map { num(it, "api_calls") }), median(rs.map { num(it, "tool_calls") })))
        }
    })
    rows.count { str(it, "outcome") == Outcome.ERROR.label }.takeIf { it > 0 }?.let {
        File(out, "summary.md").appendText("\n$it run(s) failed outside the agent (outcome `error` in runs.csv) and are not counted.\n")
    }
    fun basis(o: Json.Obj) = ((o["total"] as? Json.Obj)?.get("cost_basis") as? Json.Str)?.value ?: Prices.BASIS_LIST
    rows.filter { basis(it) == Prices.BASIS_EVAL_LIST }.map { str(it, "model") }.distinct().takeIf { it.isNotEmpty() }?.let { models ->
        File(out, "summary.md").appendText("\nThe cost of ${models.joinToString()} is computed from the eval's list price (`Prices.LIST`), " +
            "since Claude Code did not know the model's price.\n")
    }
    rows.count { basis(it) == Prices.BASIS_UNKNOWN }.takeIf { it > 0 }?.let {
        File(out, "summary.md").appendText("\n$it run(s) used a model whose price neither Claude Code nor the eval knows. " +
            "Their cost is Claude Code's guess.\n")
    }
    val paired = rows.filter { str(it, "outcome") != Outcome.ERROR.label }.map {
        Paired.Run(str(it, "task"), str(it, "variant"), str(it, "model"), str(it, "outcome") == Outcome.PASS.label, num(it, "cost_usd"), tokens(it))
    }
    File(out, "paired.md").writeText(Paired.table(paired))
    print(File(out, "summary.md").readText())
    print("\n" + File(out, "paired.md").readText())
    return 0
}
