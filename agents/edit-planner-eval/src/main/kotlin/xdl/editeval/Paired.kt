package xdl.editeval

import java.util.Locale
import kotlin.random.Random

/**
 * The paired comparison of the structured-edit skills with the direct-edit skills, per model
 * (`docs/specs/edit-planner-eval.md` §7). The comparison is per task, since each task runs with both variants. The
 * ratio of a task is its median cost, or tokens, with structured edits over its median with direct edits. The median
 * of those ratios says what a typical task costs. The ratio of the totals says what the whole set costs. It is the sum
 * of the means of the tasks with structured edits over the sum of their means with direct edits.
 *
 * [table] makes the comparison over each [Selection] of the runs, since a cheap wrong answer would make a variant
 * look cheaper than it is. The intervals are 95% bootstrap intervals over the tasks, with a fixed seed so that a
 * report is reproducible.
 */
internal object Paired {

    private val FAMILIES_BY_SIZE = listOf("haiku", "sonnet", "fable")

    /**
     * The order in which the reports list models: by size, Haiku, Sonnet, Fable, matched by family in an alias or a
     * full model id, then any other model by name.
     */
    val MODEL_ORDER: Comparator<String> = compareBy<String>(
        { m -> FAMILIES_BY_SIZE.indexOfFirst { m.contains(it) }.let { if (it < 0) FAMILIES_BY_SIZE.size else it } },
    ).thenBy { it }

    /** One run, as the comparison reads it. */
    class Run(val task: String, val variant: String, val model: String, val pass: Boolean, val cost: Double, val tokens: Double)

    /**
     * The comparison over [tasks] tasks of one model and one [Selection], each ratio of structured edits over direct
     * edits. [cheaper] counts the tasks whose ratio is below 1.
     */
    class Comparison(val tasks: Int, val median: Double, val medianLow: Double, val medianHigh: Double, val lowerQuartile: Double,
        val upperQuartile: Double, val cheaper: Int, val totals: Double, val totalsLow: Double, val totalsHigh: Double)

    /** The three selections of runs, in the order the report lists them. */
    enum class Selection(val label: String) {
        ALL("every run"),
        PASSING("passing runs, tasks both variants pass at least once"),
        ALWAYS_PASSING("tasks every run of both variants passes"),
    }

    /**
     * The direct-edit and the structured-edit values of each task of [runs], which are of one model, for [selection]. A
     * task with no run of a variant is left out.
     */
    fun pairs(runs: List<Run>, selection: Selection, value: (Run) -> Double): List<Pair<List<Double>, List<Double>>> =
        runs.groupBy { it.task }.toSortedMap().values.mapNotNull { rs ->
            val direct = rs.filter { it.variant == SkillVariants.DIRECT_EDIT }
            val structured = rs.filter { it.variant == SkillVariants.STRUCTURED_EDIT }
            if (direct.isEmpty() || structured.isEmpty()) return@mapNotNull null
            when (selection) {
                Selection.ALL -> direct to structured
                Selection.PASSING -> (direct.filter { it.pass } to structured.filter { it.pass }).takeIf { it.first.isNotEmpty() && it.second.isNotEmpty() }
                Selection.ALWAYS_PASSING -> (direct to structured).takeIf { rs.all { it.pass } }
            }?.let { (x, y) -> x.map(value) to y.map(value) }
        }

    fun compare(pairs: List<Pair<List<Double>, List<Double>>>, resamples: Int = 4000, seed: Int = 1): Comparison? {
        if (pairs.isEmpty()) return null
        val ratios = pairs.map { (direct, structured) -> median(structured) / median(direct) }.sorted()
        val directMeans = pairs.map { it.first.average() }
        val structuredMeans = pairs.map { it.second.average() }
        val random = Random(seed)
        val medians = DoubleArray(resamples)
        val totals = DoubleArray(resamples)
        repeat(resamples) { i ->
            val picked = IntArray(pairs.size) { random.nextInt(pairs.size) }
            medians[i] = median(picked.map { ratios[it] })
            totals[i] = picked.sumOf { structuredMeans[it] } / picked.sumOf { directMeans[it] }
        }
        medians.sort()
        totals.sort()
        val low = (resamples * 0.025).toInt()
        val high = (resamples * 0.975).toInt() - 1
        return Comparison(
            tasks = pairs.size, median = median(ratios), medianLow = medians[low], medianHigh = medians[high],
            lowerQuartile = quantile(ratios, 0.25), upperQuartile = quantile(ratios, 0.75), cheaper = ratios.count { it < 1.0 },
            totals = structuredMeans.sum() / directMeans.sum(), totalsLow = totals[low], totalsHigh = totals[high],
        )
    }

    /** The comparison of every model in [runs] as a markdown table. */
    fun table(runs: List<Run>): String = buildString {
        append("| model | runs | measure | tasks | structured / direct, median per task (95% CI) | middle half of tasks | structured cheaper | structured / direct, ratio of totals (95% CI) |\n")
        append("|---|---|---|---|---|---|---|---|\n")
        runs.groupBy { it.model }.toSortedMap(MODEL_ORDER).forEach { (model, rs) ->
            Selection.entries.forEach { selection ->
                listOf<Pair<String, (Run) -> Double>>("cost" to { it.cost }, "tokens" to { it.tokens }).forEach { (measure, value) ->
                    val c = compare(pairs(rs, selection, value)) ?: return@forEach
                    append(String.format(Locale.ROOT, "| %s | %s | %s | %d | %.2f (%.2f–%.2f) | %.2f–%.2f | %d/%d | %.2f (%.2f–%.2f) |\n",
                        model, selection.label, measure, c.tasks, c.median, c.medianLow, c.medianHigh, c.lowerQuartile, c.upperQuartile,
                        c.cheaper, c.tasks, c.totals, c.totalsLow, c.totalsHigh))
                }
            }
        }
    }

    private fun median(xs: List<Double>): Double = xs.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }

    /**
     * The [q] quantile of the sorted [xs], by the method Python's `statistics.quantiles` uses by default (exclusive),
     * except that it does not extrapolate past the first and the last value, as Python does for a short list.
     */
    private fun quantile(xs: List<Double>, q: Double): Double {
        if (xs.size < 2) return xs.first()
        val pos = q * (xs.size + 1) - 1
        val i = pos.toInt().coerceIn(0, xs.size - 2)
        val f = (pos - i).coerceIn(0.0, 1.0)
        return xs[i] + (xs[i + 1] - xs[i]) * f
    }
}
