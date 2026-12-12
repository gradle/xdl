package xdl.editor.model

import kotlin.math.abs
import kotlin.math.floor
import xdl.json.Json

/**
 * The wire forms of an [EditOp] and of an [EditPlan.Planned] (`docs/specs/visual-editor-edits.md` §1).
 *
 * An operation has `op`, the [EditOpKind.wire] of its kind, `node`, and a field for each other property of [EditOp]
 * that is set. A plan has `label`, `edits` with each edit as `{"range": [start, end], "newText": …}`, and `select`,
 * `dropped`, `added`, `retyped` and `addedLabels` when they are set. [encode] writes neither the `format` marker nor
 * the `textSha` of an answer of `xdl.planEdit`.
 */
object EditOpJson {

    /**
     * The operation of [json], or a failure whose message says what is wrong with it.
     *
     * TODO: Stop cutting an `index` or a `lineWidth` outside `Int`'s range to its low 32 bits. Today `intOrNull`
     * cuts it. For example, `"index": 4294967297` decodes as index 1.
     */
    fun decode(json: Json): Result<EditOp> {
        val o = json.objOrNull() ?: return invalid("the op is not a JSON object")
        val wire = o["op"]?.stringOrNull() ?: return invalid("the op has no 'op' string")
        val kind = EditOpKind.ofWire(wire)
            ?: return invalid("unknown op '$wire'; expected one of ${EditOpKind.entries.joinToString { it.wire }}")
        // `switchRoot` acts on the document; see `EditOp.node`.
        val node = o["node"]?.stringOrNull()
            ?: if (kind == EditOpKind.SWITCH_ROOT && o["node"] == null) Node.ROOT_ID else return invalid("the op has no 'node' string")
        val literal = o["literal"]?.let { it.stringOrNull() ?: return invalid("the op's 'literal' is not a string") }
        val branch = o["branch"]?.let { it.stringOrNull() ?: return invalid("the op's 'branch' is not a string") }
        val root = o["root"]?.let { it.stringOrNull() ?: return invalid("the op's 'root' is not a string") }
        val key = o["key"]?.let { it.stringOrNull() ?: return invalid("the op's 'key' is not a string") }
        val at = o["at"]?.let { it.stringOrNull() ?: return invalid("the op's 'at' is not a string") }
        if (at != null && at != AT_START && at != AT_END) return invalid("the op's 'at' is '$AT_START' or '$AT_END', not '$at'")
        val index = o["index"]?.let { it.integerOrNull() ?: return invalid("the op's 'index' is not an integer") }
        val head = o["head"]?.let { it.stringOrNull() ?: return invalid("the op's 'head' is not a string") }
        if (kind in HEADED && head == null) return invalid("${kind.wire} needs a 'head' string")
        if (kind == EditOpKind.ADD_PRESET && key == null) return invalid("addPreset needs a 'key' string")
        if (kind == EditOpKind.MOVE_RULE && index == null) return invalid("moveRule needs an 'index' integer")
        if (kind == EditOpKind.ADD_RULE && at != null && index != null) return invalid("addRule takes 'at' or 'index', not both")
        val preset = o["preset"]?.let { it.stringOrNull() ?: return invalid("the op's 'preset' is not a string") }
        val lineWidth = o["lineWidth"]?.let { n ->
            n.integerOrNull()?.takeIf { it > 0 } ?: return invalid("the op's 'lineWidth' is not a positive integer")
        }
        val opName = o["opName"]?.let { it.stringOrNull() ?: return invalid("the op's 'opName' is not a string") }
        if (kind == EditOpKind.ADD_OP && opName == null) return invalid("addOp needs an 'opName' string")
        if (kind == EditOpKind.MOVE_OP && index == null) return invalid("moveOp needs an 'index' integer")
        if (kind == EditOpKind.APPLY_PRESET && preset == null) return invalid("applyPreset needs a 'preset' string")
        if (kind == EditOpKind.SWITCH_BRANCH && branch == null) return invalid("switchBranch needs a 'branch' string")
        if (kind == EditOpKind.SWITCH_ROOT && root == null) return invalid("switchRoot needs a 'root' string")
        if (kind == EditOpKind.ADD_ENTRY && key == null) return invalid("addEntry needs a 'key' string")
        if (kind == EditOpKind.RENAME_KEY && key == null) return invalid("renameKey needs a 'key' string")
        if (kind == EditOpKind.ADD_ELEMENT && at != null && index != null) return invalid("addElement takes 'at' or 'index', not both")
        if (kind == EditOpKind.MOVE_ELEMENT && index == null) return invalid("moveElement needs an 'index' integer")
        return Result.success(EditOp(kind, node, literal, branch, root, key, at, index, head, preset, opName, lineWidth))
    }

    fun encode(op: EditOp): Json.Obj = Json.Obj(
        listOfNotNull(
            "op" to Json.Str(op.kind.wire),
            "node" to Json.Str(op.node),
            op.literal?.let { "literal" to Json.Str(it) },
            op.branch?.let { "branch" to Json.Str(it) },
            op.root?.let { "root" to Json.Str(it) },
            op.key?.let { "key" to Json.Str(it) },
            op.at?.let { "at" to Json.Str(it) },
            op.index?.let { "index" to Json.Num(it.toLong()) },
            op.head?.let { "head" to Json.Str(it) },
            op.preset?.let { "preset" to Json.Str(it) },
            op.opName?.let { "opName" to Json.Str(it) },
            op.lineWidth?.let { "lineWidth" to Json.Num(it.toLong()) },
        ),
    )

    fun encode(plan: EditPlan.Planned): Json.Obj = Json.Obj(
        listOfNotNull(
            "label" to Json.Str(plan.label),
            "edits" to Json.Arr(
                plan.edits.map { e ->
                    Json.Obj(
                        listOf(
                            "range" to Json.Arr(listOf(Json.Num(e.start.toLong()), Json.Num(e.end.toLong()))),
                            "newText" to Json.Str(e.newText),
                        ),
                    )
                },
            ),
            plan.select?.let { "select" to Json.Str(it) },
            plan.dropped?.let { d -> "dropped" to Json.Arr(d.map(Json::Str)) },
            plan.added?.let { a -> "added" to Json.Arr(a.map(Json::Str)) },
            plan.retyped?.let { r -> "retyped" to Json.Arr(r.map(Json::Str)) },
            plan.addedLabels?.let { l -> "addedLabels" to Json.Arr(l.map(Json::Str)) },
        ),
    )

    /**
     * The plan of [json], an answer in the form that [encode] writes. It ignores every other field, such as the
     * `format` and the `textSha` of an answer of `xdl.planEdit`.
     *
     * TODO: Stop cutting a bound of a range outside `Int`'s range to its low 32 bits. Today `intOrNull` reads the
     * range `[4294967297, 4294967298]` as the range from 1 to 2.
     *
     * @throws IllegalStateException when [json] departs from the form of [encode] in one of these ways:
     *   - it is not an object, or has no string `label`;
     *   - an edit is not an object, or has no `range` or no string `newText`;
     *   - a name of `dropped`, `added`, `retyped` or `addedLabels` is not a string.
     * @throws NullPointerException when a bound of a `range` is not a [Json.Num].
     * @throws IndexOutOfBoundsException when a `range` is not an array of at least two items.
     */
    fun decodePlan(json: Json): EditPlan.Planned {
        val o = json.objOrNull() ?: error("expected an object")
        return EditPlan.Planned(
            label = o["label"]?.stringOrNull() ?: error("missing label"),
            edits = o["edits"]?.arrayItems().orEmpty().map { e ->
                val eo = e.objOrNull() ?: error("expected an edit object")
                val range = eo["range"]?.arrayItems() ?: error("missing range")
                TextEdit(range[0].intOrNull()!!, range[1].intOrNull()!!, eo["newText"]?.stringOrNull() ?: error("missing newText"))
            },
            select = o["select"]?.stringOrNull(),
            dropped = o["dropped"]?.arrayItems()?.map { it.stringOrNull() ?: error("expected a dropped name") },
            added = o["added"]?.arrayItems()?.map { it.stringOrNull() ?: error("expected an added name") },
            retyped = o["retyped"]?.arrayItems()?.map { it.stringOrNull() ?: error("expected a retyped name") },
            addedLabels = o["addedLabels"]?.arrayItems()?.map { it.stringOrNull() ?: error("expected an added label") },
        )
    }

    private val HEADED = setOf(EditOpKind.ADD_RULE, EditOpKind.ADD_PRESET, EditOpKind.SET_HEAD)

    const val AT_START = "start"

    const val AT_END = "end"

    private fun invalid(message: String): Result<EditOp> = Result.failure(IllegalArgumentException(message))

    /**
     * This value as an `Int`, also when it is a floating-point number with no fraction, such as `1.0`.
     *
     * Deliberate: it does not read only a [Json.Num], as [Json.intOrNull] does. A client that passes the operation in
     * process, as a decoded map, can give an integer as a floating-point number.
     */
    private fun Json.integerOrNull(): Int? =
        intOrNull() ?: doubleOrNull()?.takeIf { it == floor(it) && abs(it) <= Int.MAX_VALUE }?.toInt()
}
