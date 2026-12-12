package xdl.editor

import xdl.editor.model.EditOp
import xdl.editor.model.EditOpJson
import xdl.editor.model.EditPlan
import xdl.editor.model.EditorModel
import xdl.editor.model.Node
import xdl.editor.model.NodeState
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.json.Json

/**
 * One document as [EditBatch] plans against it: the model, the plan and the diagnostics of any text of the document,
 * read with the inputs that the document is evaluated with now. The caller of [EditBatch.run] implements it over its
 * build.
 */
interface EditTarget {
    /**
     * The model of [text], or null when [text] does not parse. An implementation may also answer null for a text with
     * no definition.
     */
    fun model(text: String): EditorModel?

    fun plan(text: String, op: EditOp): EditPlan

    fun errors(text: String): Set<String>

    /** The messages of the warnings of [text], or none when it does not parse. */
    fun warnings(text: String): Set<String>
}

/**
 * The structured edit of `docs/specs/edit-planner-for-agents.md` §4.3: one op, or an array of ops, planned in order
 * over one document. [run] plans op `k` against the text that ops 1 to `k-1` produce.
 *
 * [run] refuses the batch in these cases:
 *
 * - the planner refuses an op;
 * - the node of an op does not have what the `expect` of the op names;
 * - the result has an error that the text did not have, other than a missing required property that a step names in
 *   its `added` ([Result.Planned.needs]).
 *
 * [run] keeps a step that drops or retypes what the text writes, and the answer names the loss
 * ([Result.Planned.lost]). The answer gives the node of each step after the change, so that a client runs no
 * `validate` or `effective` afterwards.
 */
object EditBatch {

    /** The outcome of [run]. */
    sealed interface Result {
        /**
         * An op that does not decode, a back-reference to an op that does not come before it, or an empty array. A
         * caller reports it as a failure of the request, not as a refusal.
         */
        data class Invalid(val reason: String) : Result

        /** A batch that cannot be done as asked. In an array, [reason] starts with `op` and the number of the op. */
        data class Refused(val reason: String) : Result

        /** A planned batch, which a caller writes, or reports for a dry run, from [EditBatch.encode]. */
        class Planned(
            /** Whether the request is one op and not an array. The answer then has no `steps` ([EditBatch.encode]). */
            val single: Boolean,
            /** The steps, in the order of the ops. */
            val steps: List<Step>,
            /** The text that the last op produces. */
            val result: String,
            /**
             * What the batch removes of what the text writes. Each entry is an entry of the `dropped` or the `retyped`
             * of a step, followed by the value that its node held before the step. A record or an extension shows at
             * most its branch. An entry that names no node, such as the text of a dropped list, shows no value.
             * Today the loss of a step on the root shows no value either; see the `TODO` at [EditBatch.run].
             */
            val lost: List<String>,
            /**
             * The errors of the result about a missing required property whose name is in the `added` of a step.
             * Today [EditBatch.run] refuses the batch instead for one that `add` or `addElement` leaves unset; see the
             * `TODO`s at `add` in `EditPlanner.kt` and at [ContainerEdits.addElement].
             */
            val needs: List<String>,
            /** The warnings of the result that the text did not have. */
            val warnings: List<String>,
        ) : Result
    }

    /**
     * One planned op. [now] is the node of the `select` of its plan in the model of the result, or null when that model
     * has no such node.
     */
    class Step(val op: EditOp, val plan: EditPlan.Planned, val now: Node?)

    // region Planning

    /**
     * The batch of [ops], one op or a JSON array of ops, planned against [text] of [target]; see [EditBatch].
     *
     * TODO: Give the loss of a step on the root the value that it held (`docs/specs/edit-planner-for-agents.md` §4.3).
     * Today the lookup of the value joins the `select` of the step and the entry with a `.`. An empty `select`, the
     * root's, then gives an id that no node has.
     */
    fun run(target: EditTarget, text: String, ops: Json): Result {
        val batch = ops is Json.Arr
        val items = if (ops is Json.Arr) ops.items else listOf(ops)
        if (items.isEmpty()) return Result.Invalid("no op to plan")

        var current = text
        val errorsBefore = target.errors(text)
        // Only the errors of the last text count. A later step can clear an error that a step leaves, such as by
        // setting the required properties that a switch leaves unset.
        val errorsAfterStep = ArrayList<Set<String>>()
        val steps = ArrayList<PlannedOp>()
        val modelsBefore = ArrayList<EditorModel?>()
        for ((k, item) in items.withIndex()) {
            val prefix = if (batch) "op ${k + 1}: " else ""
            val (expect, plain) = splitExpect(item)
            val resolved = when (val r = resolveBackReference(plain, steps)) {
                is Resolved.Op -> r.json
                is Resolved.Bad -> return Result.Invalid(prefix + r.reason)
            }
            val op = EditOpJson.decode(resolved).getOrElse { return Result.Invalid(prefix + (it.message ?: "invalid op")) }
            val model = target.model(current)
            if (expect != null) checkExpect(model, op.node, expect)?.let { return Result.Refused(prefix + it) }
            when (val plan = target.plan(current, op)) {
                is EditPlan.Refused -> {
                    val label = if (batch) refusalLabel(k, op) else ""
                    return Result.Refused(label + plan.reason + unwrittenRecordHint(plan.reason, model))
                }
                is EditPlan.Planned -> {
                    modelsBefore += model
                    current = applyEdits(current, plan)
                    errorsAfterStep += target.errors(current)
                    steps += PlannedOp(op, plan)
                }
            }
        }

        // The planner writes a value that its type rejects, which an editor shows as an `INVALID` row
        // (`docs/specs/visual-editor-edits.md` §2). The batch has no row to show, and refuses a new error instead,
        // naming the step that brought it (`docs/specs/edit-planner-for-agents.md` §3.2).
        val addedNames = steps.flatMap { it.plan.added.orEmpty() }.toSet()
        val newErrors = errorsAfterStep.last() - errorsBefore
        val needs = newErrors.filter { e -> missingProperty(e) in addedNames }
        (newErrors - needs.toSet()).firstOrNull()?.let { reason ->
            val k = errorsAfterStep.indexOfFirst { reason in it }
            val label = if (batch) refusalLabel(k, steps[k].op) else ""
            return Result.Refused(label + reason)
        }

        val lost = steps.withIndex().flatMap { (k, step) ->
            val planned = step.plan
            (planned.dropped.orEmpty() + planned.retyped.orEmpty()).distinct().map { entry ->
                val held = planned.select?.let { sel -> modelsBefore[k]?.root?.let { find(it, "$sel.$entry") } }
                listOfNotNull(entry, held?.let(::valueOf)).joinToString(" ")
            }
        }
        val after = target.model(current)
        val warnings = (target.warnings(current) - target.warnings(text)).toList()
        return Result.Planned(
            single = !batch,
            steps = steps.map { (op, plan) -> Step(op, plan, plan.select?.let { id -> after?.root?.let { find(it, id) } }) },
            result = current,
            lost = lost,
            needs = needs,
            warnings = warnings,
        )
    }

    /**
     * [text] with the edits of [plan] applied, from the last to the first, so that the offsets of each edit stay those
     * of [text].
     */
    fun applyEdits(text: String, plan: EditPlan.Planned): String =
        plan.edits.sortedByDescending { it.start }.fold(text) { acc, e -> acc.substring(0, e.start) + e.newText + acc.substring(e.end) }

    /** The node whose id is [id] in the tree under [node], [node] included, or null when there is none. */
    fun find(node: Node, id: String): Node? =
        if (node.id == id) node else node.children.firstNotNullOfOrNull { find(it, id) }

    private val MISSING = Regex("^missing required property '([^']+)'")
    private val BACK_REFERENCE = Regex("""^\$(\d+)(.*)$""")
    private val NO_NODE = Regex("^no node '(.+)' in this document")

    /** An op of a batch, and its plan against the text that the ops before it produce. */
    private data class PlannedOp(val op: EditOp, val plan: EditPlan.Planned)

    /** The prefix of a batch's refusal that names op [k], counted from 0, by its number, its kind and its node. */
    private fun refusalLabel(k: Int, op: EditOp): String = "op ${k + 1} (${op.kind.wire} ${op.node}): "

    /** The property that the error [message] names as missing, or null when it is another error. */
    private fun missingProperty(message: String): String? = MISSING.find(message)?.groupValues?.get(1)

    private sealed interface Resolved {
        class Op(val json: Json) : Resolved
        class Bad(val reason: String) : Resolved
    }

    /** The `expect` of [op], when it has one, and [op] without it. */
    private fun splitExpect(op: Json): Pair<Json.Obj?, Json> {
        val obj = op as? Json.Obj ?: return null to op
        val expect = obj["expect"] as? Json.Obj
        return expect to Json.Obj(obj.entries.filter { it.first != "expect" })
    }

    /**
     * [op] with the back-reference of its `node` resolved against [steps], or the reason why it cannot be. A `$2` is
     * the `select` of op 2, and `$2.version` appends a path to it (`docs/specs/edit-planner-for-agents.md` §4.3).
     */
    private fun resolveBackReference(op: Json, steps: List<PlannedOp>): Resolved {
        val obj = op as? Json.Obj ?: return Resolved.Op(op)
        val node = (obj["node"] as? Json.Str)?.value ?: return Resolved.Op(op)
        val m = BACK_REFERENCE.find(node) ?: return Resolved.Op(op)
        val k = m.groupValues[1].toInt()
        val step = steps.getOrNull(k - 1) ?: return Resolved.Bad("'$node' refers to op $k, which does not come before it")
        val select = step.plan.select ?: step.op.node
        val rest = m.groupValues[2]
        val resolved = if (rest.isEmpty()) select else if (select.isEmpty()) rest.removePrefix(".") else select + rest
        return Resolved.Op(Json.Obj(obj.entries.map { if (it.first == "node") "node" to Json.Str(resolved) else it }))
    }

    /** Why the node [id] of [model] does not have the fields that [expect] names, or null when it has them. */
    private fun checkExpect(model: EditorModel?, id: String, expect: Json.Obj): String? {
        val node = model?.root?.let { find(it, id) } ?: return "no node '$id' to check"
        for ((k, v) in expect.entries) {
            val want = (v as? Json.Str)?.value ?: v.render()
            val have = when (k) {
                "value" -> node.value
                "state" -> node.state.name
                "branch" -> node.branch
                else -> return "unknown expect field '$k'"
            }
            if (have != want) return "node '$id' is ${have ?: "unset"} ($k), expected $want"
        }
        return null
    }

    /**
     * The hint after the refusal [reason] when the node that it misses is inside a record that the text does not
     * write, else an empty string. The model shows the properties of such a record only one level deep
     * (`docs/specs/visual-editor-edits.md` §7.6).
     */
    private fun unwrittenRecordHint(reason: String, model: EditorModel?): String {
        val id = NO_NODE.find(reason)?.groupValues?.get(1) ?: return ""
        val root = model?.root ?: return ""
        var prefix = id
        while (true) {
            val cut = maxOf(prefix.lastIndexOf('.'), prefix.lastIndexOf('['))
            if (cut <= 0) return ""
            prefix = prefix.substring(0, cut)
            val node = find(root, prefix) ?: continue
            return if (node.state == NodeState.NOT_SET || node.state == NodeState.MISSING) {
                "; '$prefix' is not written: add it first ({\"op\": \"add\", \"node\": \"$prefix\"}), in the same array"
            } else {
                ""
            }
        }
    }

    /** The value of [node] as the answer gives it: its branch and its value, or null when it has neither. */
    private fun valueOf(node: Node): String? = listOfNotNull(node.branch, node.value).joinToString(" ").ifEmpty { null }

    // endregion

    // region The answer

    /**
     * The fields of the answer to [planned] (`docs/specs/edit-planner-for-agents.md` §4.3), for a write when [write]
     * is true, else for a dry run. [textSha] and [resultSha] are the hashes of [before] and of the result. The answer
     * always has `edits`, the batch as one replacement of [before], from which a client writes the file.
     */
    fun encode(planned: Result.Planned, before: String, textSha: String, resultSha: String, write: Boolean): List<Pair<String, Json?>> {
        fun step(s: Step): List<Pair<String, Json>> =
            EditOpJson.encode(s.plan).entries.filter { it.first != "edits" && (write || it.first != "select") } +
                listOfNotNull(if (write) s.now?.let { "now" to nowOf(it) } else null)
        val fields = ArrayList<Pair<String, Json?>>()
        fields += "written" to Json.Bool(write)
        fields += "textSha" to Json.Str(textSha)
        if (write) fields += "resultSha" to Json.Str(resultSha)
        if (planned.single) fields += step(planned.steps.single())
        else fields += "steps" to Json.Arr(planned.steps.map { Json.Obj(step(it)) })
        fields += "edits" to Json.Arr(listOf(composedEdit(before, planned.result)))
        if (write) fields += "changed" to changedLines(before, planned.result)
        if (planned.lost.isNotEmpty()) fields += "lost" to Json.Arr(planned.lost.map(Json::Str))
        if (planned.needs.isNotEmpty()) fields += "needs" to Json.Arr(planned.needs.map(Json::Str))
        if (write) {
            fields += "warnings" to Json.Arr(planned.warnings.map(Json::Str))
            fields += "checked" to Json.Str(CHECKED)
        }
        return fields
    }

    /** The sentence of a written answer's `checked`, which tells an agent that the result requires no other check. */
    const val CHECKED = "evaluated before it was written; no validate, effective or sync run is needed"

    /** The number of lines of each side that `changed` gives at most. */
    private const val MAX_CHANGED_LINES = 20

    private fun nowOf(node: Node): Json = Json.Obj(
        listOfNotNull(
            "node" to Json.Str(node.id),
            "state" to Json.Str(node.state.name),
            valueOf(node)?.let { "value" to Json.Str(it) },
            node.source?.let { "source" to Json.Str(sourceLabel(it)) },
        ),
    )

    private fun sourceLabel(source: Source): String = when (source.kind) {
        SourceKind.CONFIG -> "config"
        SourceKind.SCHEMA_DEFAULT -> "schema default"
        SourceKind.USER_DEFAULT -> "${source.layer} default"
        SourceKind.PRESET -> "${source.layer} preset '${source.preset}'"
        SourceKind.COMPOSED -> "composed"
    }

    /** The batch's edits as one replacement of the span where [before] and [after] differ. */
    private fun composedEdit(before: String, after: String): Json {
        var start = 0
        while (start < before.length && start < after.length && before[start] == after[start]) start++
        var endBefore = before.length
        var endAfter = after.length
        while (endBefore > start && endAfter > start && before[endBefore - 1] == after[endAfter - 1]) {
            endBefore--
            endAfter--
        }
        return Json.Obj(
            listOf(
                "range" to Json.Arr(listOf(Json.Num(start.toLong()), Json.Num(endBefore.toLong()))),
                "newText" to Json.Str(after.substring(start, endAfter)),
            ),
        )
    }

    /**
     * The `changed` of a written answer (`docs/specs/edit-planner-for-agents.md` §4.3): the lines that the batch
     * changed, before and after, at most [MAX_CHANGED_LINES] of each.
     */
    private fun changedLines(before: String, after: String): Json {
        val a = before.lines()
        val b = after.lines()
        var head = 0
        while (head < a.size && head < b.size && a[head] == b[head]) head++
        var tail = 0
        while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
        fun span(lines: List<String>) = lines.subList(head, lines.size - tail).let {
            if (it.size > MAX_CHANGED_LINES) it.take(MAX_CHANGED_LINES) + "…" else it
        }
        return Json.Obj(
            listOf(
                "line" to Json.Num(head + 1L),
                "before" to Json.Arr(span(a).map(Json::Str)),
                "after" to Json.Arr(span(b).map(Json::Str)),
            ),
        )
    }

    // endregion
}
