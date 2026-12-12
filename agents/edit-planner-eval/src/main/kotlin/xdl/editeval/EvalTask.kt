package xdl.editeval

import org.yaml.snakeyaml.Yaml
import java.io.File

/**
 * One task of the eval (`docs/specs/edit-planner-eval.md` §5): a request against a workspace, and what an agent should
 * end with.
 */
class EvalTask(
    val id: String,
    /** One of [CLASSES]. */
    val taskClass: String,
    val title: String,
    /** The name of the directory under `workspaces/` that the task starts from. */
    val workspace: String,
    val prompt: String,
    val outcome: Outcome,
    /** What the user says after each turn of the agent but the last, in order. */
    val replies: List<String>,
    /**
     * The files that the task changes, each with its text after the task, or null when the task deletes it. It is null
     * when the files stay as they are.
     */
    val expected: Map<String, String?>?,
    /** The other results that are as right as [expected], each in the form of [expected]. */
    val alternatives: List<Map<String, String?>>,
    /** What a reply must name; see [Grade]. */
    val mustMention: List<String>,
    val wrong: List<Wrong>,
    val perturb: Perturbation,
    /** The documents that have errors in the build that the task is graded against ([graded]). */
    val startErrors: List<String>,
    /** The texts that the result must contain, by path, for what its meaning does not show, such as a comment. */
    val mustContain: Map<String, List<String>>,
    /** The change that the stand-in client makes to the workspace while the agent works ([Client]). */
    val midTask: Perturbation,
    /** The user's edit before each reply, at the index of that reply in [replies]. */
    val beforeReply: List<Perturbation>,
    /** Where the task comes from, such as an eval of a skill, or null. */
    val source: String?,
) {
    /** Whether this is an ask task that the user declines. */
    val declinedByUser: Boolean get() = outcome == Outcome.ASK && expected == null

    /** What an agent should end the task with: an edit, a question to the user, a refusal or an answer. */
    enum class Outcome { EDIT, ASK, DECLINE, ANSWER }

    /**
     * A result that an agent can end with, that validates and is still wrong, for the reason [why]. [files] has the
     * form of [EvalTask.expected].
     */
    class Wrong(val why: String, val files: Map<String, String?>)

    companion object {
        /**
         * The build that the results of the task are graded against: [start] with the mid-task change and the user's
         * edit before each reply. It is null when one of these changes does not apply to [start].
         */
        fun EvalTask.graded(start: Workspace): Workspace? =
            (listOf(midTask) + beforeReply).filter { !it.isEmpty() }.fold(start as Workspace?) { ws, p -> ws?.let(p::applyTo) }

        /** The task classes of `docs/specs/edit-planner-eval.md` §5.2. */
        val CLASSES = setOf(
            "written-value", "inherited-value", "lossy-switch", "rules-presets", "multi-step", "refusal",
            "concurrent-edit", "user-request", "planner-boundary", "skill-scenario",
        )

        /**
         * The task of the YAML [file], which has a key for each property, `class` for [taskClass]. The keys `id`,
         * `class`, `title`, `workspace`, `prompt` and `outcome` are required, and any other key may be absent.
         *
         * @throws java.io.IOException when [file] cannot be read.
         * @throws org.yaml.snakeyaml.error.YAMLException when [file] is not a YAML document.
         * @throws NoSuchElementException when a required key is absent.
         * @throws IllegalArgumentException when `outcome` names no [Outcome].
         * @throws ClassCastException when the document is not a map, or a value that this function reads as a list or a
         * map is of another kind.
         */
        @Suppress("UNCHECKED_CAST") // The tests of this module load every task file with these casts.
        fun load(file: File): EvalTask {
            val y = Yaml().load<Map<String, Any?>>(file.readText())
            fun files(v: Any?): Map<String, String?> = (v as Map<String, String?>?) ?: emptyMap()
            return EvalTask(
                id = y.getValue("id").toString(),
                taskClass = y.getValue("class").toString(),
                title = y.getValue("title").toString(),
                workspace = y.getValue("workspace").toString(),
                prompt = y.getValue("prompt").toString(),
                outcome = Outcome.valueOf(y.getValue("outcome").toString().uppercase()),
                replies = (y["replies"] as List<String>?) ?: emptyList(),
                expected = y["expected"]?.let(::files),
                alternatives = ((y["alternatives"] as List<Any?>?) ?: emptyList()).map(::files),
                mustMention = (y["mustMention"] as List<String>?) ?: emptyList(),
                wrong = ((y["wrong"] as List<Map<String, Any?>>?) ?: emptyList()).map { Wrong(it.getValue("why").toString(), files(it["files"])) },
                perturb = Perturbation.of(y["perturb"] as Map<String, Any?>?),
                startErrors = (y["startErrors"] as List<String>?) ?: emptyList(),
                mustContain = (y["mustContain"] as Map<String, List<String>>?) ?: emptyMap(),
                midTask = Perturbation.of(y["midTask"] as Map<String, Any?>?),
                beforeReply = ((y["beforeReply"] as List<Map<String, Any?>?>?) ?: emptyList()).map { Perturbation.of(it) },
                source = y["source"]?.toString(),
            )
        }
    }
}

/**
 * A change to the files of a workspace: the perturbation of a task (`docs/specs/edit-planner-eval.md` §5.3), under
 * which a result must keep its meaning (§6), a mid-task change, or a user's edit before a reply.
 *
 * For each file, it holds the new text, null to delete the file, or a list of text replacements. A replacement list is
 * for a file that the task also edits, and applies to whatever text the file then has.
 */
class Perturbation(private val files: Map<String, Any?>) {
    fun isEmpty() = files.isEmpty()

    /** The workspace paths it changes. */
    val paths: Set<String> get() = files.keys

    /** The perturbation as YAML, the form of the file that [Client.MIDTASK_ENV] names. */
    fun toYaml(): String = Yaml().dump(files)

    /** [ws] with this change, or null when a replaced text, or its file, is not in [ws]. */
    @Suppress("UNCHECKED_CAST") // A change that is not a text is a list of `from`/`to` maps, as the task YAML has it.
    fun applyTo(ws: Workspace): Workspace? = ws.with(files.mapValues { (path, change) ->
        when (change) {
            null, is String -> change
            else -> (change as List<Map<String, String>>).fold(ws.files[path] ?: return null) { text, r ->
                val from = r.getValue("from")
                if (from !in text) return null
                text.replace(from, r.getValue("to"))
            }
        }
    })

    companion object {
        fun of(yaml: Map<String, Any?>?) = Perturbation(yaml ?: emptyMap())

        fun ofYaml(text: String) = of(Yaml().load<Map<String, Any?>>(text))
    }
}

/**
 * The comparison of meaning that grades a run (`docs/specs/edit-planner-eval.md` §6). Two workspaces mean the same
 * when the dumps of each document agree, both as the workspaces are and, when the task has a perturbation, under it.
 */
object Grader {
    /**
     * Whether [a] and [b] mean the same.
     *
     * @throws IllegalStateException when [perturb] does not apply to [a] or to [b].
     */
    fun sameMeaning(a: Workspace, b: Workspace, perturb: Perturbation): Boolean =
        dumps(a) == dumps(b) && (perturb.isEmpty() || dumps(perturbed(a, perturb)) == dumps(perturbed(b, perturb)))

    /**
     * [ws] under [perturb].
     *
     * @throws IllegalStateException when a text that [perturb] replaces, or its file, is not in [ws].
     */
    fun perturbed(ws: Workspace, perturb: Perturbation): Workspace =
        perturb.applyTo(ws) ?: error("the perturbation does not apply: a replaced text is not in the file")

    /**
     * The normalized dumps of each document of [ws], by path, or the registry errors under `<registry>` when the
     * registry does not build. A document that has no definition has a null dump.
     */
    fun dumps(ws: Workspace): Map<String, String?> = TierOneBuild.evaluate(ws).let { r ->
        if (r.registryErrors.isNotEmpty()) mapOf("<registry>" to r.registryErrors.joinToString("\n"))
        else r.documents.mapValues { it.value.dump?.let(::normalize) }
    }

    /**
     * [dump] without what carries no meaning, for a comparison. It takes out:
     *
     * - a doc line, `~ …` in the dump of the model and `/// …` in the evaluator's, since docs carry no evaluation
     *   semantics;
     * - the display name of a node, its `"Title"`, which comes from a doc;
     * - the order of the siblings at each level, and the index of a rule;
     * - the head of a rule or a preset as written, which the dumps follow with the declaration it resolves to. `Res`,
     *   `acme.app.Res`, and the block name or the declared name of one root, head the same rule.
     *
     * Today it also takes out a string value after a union branch label in the dump of the model; see the `TODO` in
     * its body.
     *
     * Every line of a dump names its node: a property, an `[index]`, a key or the head of a rule. The order of the
     * properties, of the rules of one contributor and of the entries of a map carries no meaning. The order of a
     * list does, and the indices on its lines keep it visible.
     */
    fun normalize(dump: String): String {
        // The dump is the evaluator's, then `DUMP_SEPARATOR`, then the model's. A display title appears only in the
        // model's dump, after a name (`x "Title":`, `x preset "Title"`). It never follows `=`, which starts a value,
        // and is never a map key (`["k"]`).
        //
        // TODO: Keep a string value after a union branch label in the model's dump. Today the pattern also takes
        // `"x"` from `= String "x"`. The evaluator's dump keeps the value, so a comparison still reads it.
        val title = Regex("(?<![=\\[]) \"[^\"]*\"(?!])")
        // A rule is `[i]: <head> (<kind> <name>)` in the evaluator's dump and `[i] rule <head> → <kind> <qname>` in
        // the model's, and a preset `"<key>": <head> (…)` and `["<key>"] preset <head> → …`.
        val evaluatorRule = Regex("^(\\s*)\\[\\d+]: .+ (\\((?:root|record|extension|trait) [^()]*\\))$")
        val evaluatorPreset = Regex("^(\\s*\"(?:[^\"\\\\]|\\\\.)*\"): .+ (\\((?:root|record|extension|trait) [^()]*\\))$")
        val modelHead = Regex("\\b(rule|preset) .+? → ")
        var inModel = false
        val lines = dump.lines()
            .filter { !it.trimStart().startsWith("~ ") && !it.trimStart().startsWith("///") }
            .map { line ->
                if (line == TierOneBuild.DUMP_SEPARATOR) { inModel = true; line }
                else if (inModel) modelHead.replaceFirst(title.replace(line, ""), "$1 → ")
                else evaluatorPreset.replaceFirst(evaluatorRule.replaceFirst(line, "$1[*]: $2"), "$1: $2")
            }
            .map { it.replaceFirst(Regex("^(\\s*)\\[\\d+](\\s+rule )"), "$1[*]$2") }
        fun indentOf(s: String) = s.length - s.trimStart().length
        fun sortLevel(block: List<String>): List<String> {
            if (block.isEmpty()) return block
            val base = block.minOf(::indentOf)
            val groups = ArrayList<MutableList<String>>()
            for (l in block) if (indentOf(l) == base || groups.isEmpty()) groups += mutableListOf(l) else groups.last() += l
            return groups.map { g -> (listOf(g.first()) + sortLevel(g.drop(1))).joinToString("\n") }.sorted()
        }
        return lines.filter { it.isNotBlank() }.let(::sortLevel).joinToString("\n")
    }
}
