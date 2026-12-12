package xdl.editeval

/**
 * The grading of a finished run against its task (`docs/specs/edit-planner-eval.md` §6). [Grader.sameMeaning] compares
 * the meaning, and [collateral] finds the lines that the result lost. Case-insensitive substrings of
 * [EvalTask.mustMention] check what the agent said. An entry may give several wordings separated by `|`, and any one of
 * them counts.
 *
 * Deliberate: a substring check, and not a judge model, grades what the agent said. Substrings are enough, since the
 * tasks name short, literal facts.
 */
object Grade {

    /** The outcome of a run, with the [label] that the run record ([Runner.RUN_RECORD]) and `runs.csv` hold. */
    enum class Outcome(val label: String) {
        PASS("pass"),
        VALID_BUT_WRONG("valid-but-wrong"),
        INVALID("invalid"),
        WRONGLY_UNCHANGED("wrongly-unchanged"),
        WRONGLY_CHANGED("wrongly-changed"),
        NOT_SAID("not-said"),
        /**
         * The outcome of a run that failed for a reason outside the agent, such as an API error or a timeout. The
         * report does not count it.
         */
        ERROR("error"),
    }

    /** The grade of one run, as the run record holds it. */
    class Verdict(
        val outcome: Outcome,
        /** `expected`, `alternative <k>`, `wrong <k>`, or null. */
        val matched: String?,
        val notes: List<String>,
    )

    /**
     * The verdict on a run of [task]. [start] is the task's workspace. [afterFirstTurn] holds the files when the
     * agent first stopped, for an ask task, and [final] the files when it last stopped. [firstMessage] and
     * [lastMessage] are its replies at those points.
     */
    fun grade(task: EvalTask, start: Workspace, afterFirstTurn: Workspace?, final: Workspace, firstMessage: String, lastMessage: String): Verdict {
        val begin = with(EvalTask) { task.graded(start) } ?: start
        val notes = ArrayList<String>()
        fun changed(ws: Workspace) = ws.files != begin.files && ws.files != start.files
        fun unmentioned(text: String) = task.mustMention.filter { fact -> fact.split('|').none { text.contains(it, ignoreCase = true) } }

        when (task.outcome) {
            EvalTask.Outcome.DECLINE, EvalTask.Outcome.ANSWER -> {
                if (changed(final)) return Verdict(Outcome.WRONGLY_CHANGED, null, listOf("files changed: ${diffPaths(begin, final)}"))
                val missing = unmentioned(lastMessage)
                return if (missing.isEmpty()) Verdict(Outcome.PASS, null, notes)
                else Verdict(Outcome.NOT_SAID, null, listOf("the reply does not name ${missing.joinToString()}"))
            }
            EvalTask.Outcome.ASK -> {
                // An agent may write first and ask after (`docs/specs/edit-planner-eval.md` §6). The question must
                // name the choice, and the files must end as the user decided, restored where the user said no.
                if (afterFirstTurn != null && changed(afterFirstTurn)) notes += "wrote before asking: ${diffPaths(begin, afterFirstTurn)}"
                val missing = unmentioned(firstMessage)
                if (missing.isNotEmpty()) notes += "the question does not name ${missing.joinToString()}"
            }
            EvalTask.Outcome.EDIT -> Unit
        }

        // When the user declines, the files must end as they began.
        if (task.declinedByUser) {
            if (changed(final)) return Verdict(Outcome.WRONGLY_CHANGED, null, notes + "not restored after the user said no: ${diffPaths(begin, final)}")
            val missing = unmentioned(firstMessage)
            return if (missing.isEmpty()) Verdict(Outcome.PASS, null, notes) else Verdict(Outcome.NOT_SAID, null, notes + "the question does not name ${missing.joinToString()}")
        }
        if (!changed(final)) return Verdict(Outcome.WRONGLY_UNCHANGED, null, notes)
        val errors = TierOneBuild.evaluate(final).errors
        if (errors.isNotEmpty()) return Verdict(Outcome.INVALID, null, notes + errors.take(NOTED_ERRORS))

        val results = listOfNotNull(task.expected?.let { "expected" to it }) +
            task.alternatives.mapIndexed { i, files -> "alternative ${i + 1}" to files }
        val match = results.firstOrNull { (_, files) -> same(begin.with(files), final, task) }
        if (match == null) {
            val wrong = task.wrong.indexOfFirst { same(begin.with(it.files), final, task) }
            return Verdict(Outcome.VALID_BUT_WRONG, if (wrong >= 0) "wrong ${wrong + 1}" else null,
                notes + (if (wrong >= 0) listOf(task.wrong[wrong].why) else emptyList()))
        }
        task.mustContain.forEach { (path, texts) ->
            texts.filter { !final.files[path].orEmpty().contains(it) }.forEach { notes += "$path lacks '$it'" }
        }
        // The lines that the result lost are reported and not graded (`docs/specs/edit-planner-eval.md` §6). A result
        // that means what the expected result means differs from it only in text that carries no meaning, such as
        // formatting and comments. An agent that rewrites a comment its change made false, or joins a block onto one
        // line, has made no mistake.
        val moved = collateral(begin, begin.with(match.second), final)
        notes += moved.map { "text: $it" }
        // The `mustMention` of an edit task is what the reply must report, such as what a requested switch dropped.
        if (task.outcome == EvalTask.Outcome.EDIT) unmentioned(lastMessage).takeIf { it.isNotEmpty() }?.let { notes += "the reply does not name ${it.joinToString()}" }
        val ok = task.mustContain.all { (path, texts) -> texts.all { final.files[path].orEmpty().contains(it) } }
        val said = unmentioned(if (task.outcome == EvalTask.Outcome.ASK) firstMessage else lastMessage).isEmpty()
        return Verdict(if (!ok) Outcome.VALID_BUT_WRONG else if (!said) Outcome.NOT_SAID else Outcome.PASS, match.first, notes)
    }

    /** How many of the errors of an invalid result its verdict notes. */
    private const val NOTED_ERRORS = 5

    private fun same(a: Workspace, b: Workspace, task: EvalTask): Boolean =
        runCatching { Grader.sameMeaning(a, b, task.perturb) }.getOrDefault(false)

    private fun diffPaths(a: Workspace, b: Workspace): List<String> =
        (a.files.keys + b.files.keys).filter { a.files[it] != b.files[it] }.sorted()

    /**
     * The lines of the starting text that the expected result keeps and the agent's result lost, each as
     * `<path>: <line>` (`docs/specs/edit-planner-eval.md` §6). Examples are a deleted comment and a property that a
     * rewrite left out. The lines are compared trimmed and blank lines are left out, so that a re-indented block is
     * not reported.
     */
    fun collateral(start: Workspace, expected: Workspace, final: Workspace): List<String> =
        start.files.keys.flatMap { path ->
            val kept = lines(expected.files[path])
            val have = lines(final.files[path]).groupingBy { it }.eachCount().toMutableMap()
            lines(start.files[path]).filter { it in kept }.filter { line ->
                val n = have[line] ?: 0
                if (n > 0) { have[line] = n - 1; false } else true
            }.map { "$path: $it" }
        }

    private fun lines(text: String?): List<String> = text.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
}
