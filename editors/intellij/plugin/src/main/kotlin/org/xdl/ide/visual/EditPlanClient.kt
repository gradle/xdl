package org.xdl.ide.visual

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import org.xdl.ide.LineWidth
import com.redhat.devtools.lsp4ij.LSPIJUtils
import org.eclipse.lsp4j.ExecuteCommandParams
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.json.Json
import java.util.concurrent.CompletableFuture

/**
 * The `xdl.planEdit` request of the Visual tab, which asks the server for the plan of an operation on a node of the
 * model (`docs/specs/visual-editor-edits.md` §1). [apply] applies the plan to the document as one named command, so
 * that one operation is one undo step. The edit changes only the text of the document, and the tab then fetches the
 * model of the new text.
 */
internal object EditPlanClient {

    const val COMMAND = "xdl.planEdit"

    /**
     * One operation on a node, in the JSON shape of `docs/specs/visual-editor-edits.md` §1. [literal] is for `set`,
     * `addElement`, `addEntry` and `switchBranch`, and [branch] for `switchBranch`, `addElement` and `addEntry`.
     * [root] is for `switchRoot`, whose node is the root's node, `""`.
     *
     * - [key] is the key of `addEntry`, `addPreset` or `renameKey`, as `.xdl` text.
     * - [at] is the end of `addElement` or `addRule`, `"start"` or `"end"`.
     * - [index] is the index of `moveElement`, `moveRule`, `moveOp`, `addElement`, `addRule` or `addOp`.
     */
    data class Op(
        val kind: String, val node: String, val literal: String? = null, val branch: String? = null, val root: String? = null,
        val key: String? = null, val at: String? = null, val index: Int? = null,
        /** The head of a rule as written, for `addRule`, `addPreset` and `setHead`. */
        val head: String? = null,
        /** The preset `applyPreset` applies, by name. */
        val preset: String? = null,
        /** The op that `addOp` adds to a container of a rule body, such as `append` or `put`. */
        val opName: String? = null,
    ) {
        /**
         * The operation as the [EditOp] of the shared editor model, or null for a kind that [EditOpKind] does not
         * name.
         */
        fun toEditOp(): EditOp? = EditOpKind.ofWire(kind)?.let { k ->
            EditOp(k, node, literal = literal, branch = branch, root = root, key = key, at = at, index = index, head = head, preset = preset, opName = opName)
        }

        /** The JSON of the operation. [lineWidth] is the line width of the IDE, which the planner lays lines out to. */
        fun toJson(lineWidth: Int? = null): String = Json.Obj(listOfNotNull(
            "op" to Json.Str(kind),
            "node" to Json.Str(node),
            literal?.let { "literal" to Json.Str(it) },
            branch?.let { "branch" to Json.Str(it) },
            root?.let { "root" to Json.Str(it) },
            key?.let { "key" to Json.Str(it) },
            at?.let { "at" to Json.Str(it) },
            index?.let { "index" to Json.Num(it.toLong()) },
            head?.let { "head" to Json.Str(it) },
            preset?.let { "preset" to Json.Str(it) },
            opName?.let { "opName" to Json.Str(it) },
            lineWidth?.let { "lineWidth" to Json.Num(it.toLong()) },
        )).render()
    }

    /**
     * The plan of an operation, for the text with the hash [textSha]. [dropped] names what the edit deletes, and
     * [added] the required properties that it leaves for the user to fill in. The client shows both before it
     * applies a plan that drops something, and before it applies a root switch (`docs/specs/visual-editor-edits.md`
     * §6.2).
     */
    data class Plan(
        val textSha: String,
        val label: String,
        val edits: List<PlannedEdits.Edit>,
        val select: String?,
        val dropped: List<String> = emptyList(),
        val added: List<String> = emptyList(),
        /** Of [dropped], the names whose new type does not take the value written. */
        val retyped: List<String> = emptyList(),
        /** The display names of [added], in its order, or empty when the server sends none. */
        val addedLabels: List<String> = emptyList(),
    )

    /** The outcome of [apply]. A refused operation has no outcome, since it is a failed result of [plan]. */
    sealed interface Outcome {
        /** The plan, applied. [select] is the id of the node that the plan selects. */
        data class Applied(val select: String?) : Outcome
        /**
         * The text changed after the server built the model, and the plan was not applied. The caller fetches the
         * model again.
         */
        data object Stale : Outcome
    }

    /**
     * The plan of [op] on [file], whose text has the hash [textSha]. A refusal of the server, with its reason, and
     * a server that is not running are a failed [Result].
     */
    fun plan(project: Project, file: VirtualFile, textSha: String, op: Op): CompletableFuture<Result<Plan>> {
        val uri = LSPIJUtils.toUri(file).toASCIIString()
        // The planner wraps a container that would go past the right margin of the IDE for the file.
        val lineWidth = ReadAction.compute<Int, RuntimeException> {
            PsiManager.getInstance(project).findFile(file)?.let(LineWidth::of) ?: LineWidth.of(project)
        }
        return XdlServerAccess.forFile(project, file)
            .thenCompose { item ->
                VisualTiming.mark("plan.server")
                if (item == null) CompletableFuture.completedFuture(Result.failure(IllegalStateException("the XDL language server is not running")))
                else item.initializedServer
                    .thenCompose { VisualTiming.mark("plan.sent"); it.workspaceService.executeCommand(ExecuteCommandParams(COMMAND, listOf<Any>(uri, textSha, op.toJson(lineWidth)))) }
                    .thenApply { Result.success(decode(commandResultText(it))) }
            }
            .exceptionally { Result.failure(it) }
    }

    /**
     * Applies [plan] to [document] when the document still holds the text that the plan is for. It runs on the EDT.
     * [groupId] merges consecutive operations on one node into one undo step.
     */
    fun apply(project: Project, document: Document, plan: Plan, groupId: String): Outcome {
        if (PlannedEdits.sha256(document.text) != plan.textSha) return Outcome.Stale
        val edits = PlannedEdits.sortedFromLast(plan.edits)
        WriteCommandAction.writeCommandAction(project).withName(plan.label).withGroupId(groupId).run<RuntimeException> {
            edits.forEach { document.replaceString(it.start, it.end, it.newText) }
        }
        return Outcome.Applied(plan.select)
    }

    /**
     * The plan in [text], the JSON of the server's answer.
     *
     * @throws xdl.json.JsonParseException when [text] is not JSON.
     * @throws IllegalStateException when [text] is not an object, has no `textSha`, or holds an edit that is not an
     *   object.
     * @throws IndexOutOfBoundsException when the `range` of an edit has fewer than two items.
     * @throws NullPointerException when a bound of the `range` of an edit is not an integer.
     */
    fun decode(text: String): Plan {
        val o = Json.parse(text).objOrNull() ?: error("expected an object")
        return Plan(
            textSha = o["textSha"]?.stringOrNull() ?: error("missing textSha"),
            label = o["label"]?.stringOrNull() ?: "Edit",
            edits = o["edits"]?.arrayItems().orEmpty().map { e ->
                val eo = e.objOrNull() ?: error("expected an edit object")
                val range = eo["range"]?.arrayItems().orEmpty()
                PlannedEdits.Edit(range[0].intOrNull()!!, range[1].intOrNull()!!, eo["newText"]?.stringOrNull() ?: "")
            },
            select = o["select"]?.stringOrNull(),
            dropped = o["dropped"]?.arrayItems().orEmpty().mapNotNull { it.stringOrNull() },
            added = o["added"]?.arrayItems().orEmpty().mapNotNull { it.stringOrNull() },
            retyped = o["retyped"]?.arrayItems().orEmpty().mapNotNull { it.stringOrNull() },
            addedLabels = o["addedLabels"]?.arrayItems().orEmpty().mapNotNull { it.stringOrNull() },
        )
    }
}
