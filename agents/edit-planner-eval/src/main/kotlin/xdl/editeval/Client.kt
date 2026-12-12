package xdl.editeval

import xdl.data.ParseResult
import xdl.data.Parser
import xdl.editor.EditBatch
import xdl.editor.EditTarget
import xdl.editor.EditorModelDump
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpJson
import xdl.editor.model.EditPlan
import xdl.editor.model.EditorModel
import xdl.editor.model.EditorModelJson
import xdl.editor.model.Node
import xdl.editor.model.NodeState
import xdl.json.Json
import xdl.json.JsonParseException
import xdl.lsp.extension.ExtensionPayloads
import xdl.lsp.json.CatalogJson
import xdl.lsp.json.ContributionsJson
import xdl.lsp.json.EffectiveDefinitionJson
import java.io.File
import java.security.MessageDigest

/**
 * The stand-in client of a tier-1 run (`docs/specs/edit-planner-eval.md` §4), which the runner installs on the `PATH`
 * of the run as `xdl-lsp-client`. It reads the build itself ([TierOneBuild]) and asks no server, so that a task runs
 * with no Gradle sync and both variants run against the same defaults.
 *
 * It answers the verbs `validate`, `effective`, `explain`, `catalog` and `list-scripts` of the shipped client, with
 * the output formats and the exit codes of that client. The `EXIT_` constants in `Main.kt` of `:xdl-lsp-client` say
 * when each code applies. In the structured-edit variant, it also answers `model`, `edit` and `undo`, with the batch
 * of `docs/specs/edit-planner-for-agents.md` §4.3, which [EditBatch] plans as the server does. It answers `edit`
 * under the name `plan` too, the verb that the first runs of the eval measured (`docs/specs/edit-planner-eval.md`
 * §10.2).
 *
 * The runner sets the environment of a run, and the agent does not:
 *
 * - [VARIANT_ENV], the skill variant;
 * - [LOG_ENV], a file to which each call appends one JSON line;
 * - [ROOT_ENV], the workspace of the run, outside which [Target] refuses a file or its build root. `list-scripts`
 *   does not check its `--root` against it;
 * - [MIDTASK_ENV], the change of a concurrent-edit task ([applyMidTask]);
 * - [STATE_ENV], the directory of the texts for `undo` and of the marker of the applied mid-task change;
 * - [REAL_CLIENT_ENV], the shipped client of a tier-2 run.
 *
 * In a tier-2 run, [run] forwards every call of the agent to the shipped client ([forward]). The variant then limits
 * no verb (see [run]), and no call is checked against the workspace.
 */
class Client(private val env: (String) -> String? = System::getenv) {

    private val out = StringBuilder()
    private val err = StringBuilder()

    /** The exit code and the output of one call. */
    class Answer(val exit: Int, val stdout: String, val stderr: String)

    /**
     * The answer to the call with [args]. Logs the call ([log]), and applies the mid-task change when the call triggers
     * it ([applyMidTask]).
     *
     * TODO: Refuse `model`, `edit` and `undo` in the direct-edit variant of a tier-2 run, as
     * `docs/specs/edit-planner-eval.md` §3 says. Today [run] forwards them to the shipped client ([forward]), which
     * answers them.
     *
     * TODO: Refuse a file under a sibling directory whose name extends the name of the workspace, such as `ws2`
     * beside `ws`. Today [Target] compares a prefix of the path, which such a file passes.
     */
    fun run(args: List<String>): Answer {
        val started = System.nanoTime()
        // An agent can make a structured edit with no read first, since the planner reads the file. This call applies
        // the mid-task change before `edit` plans the edit, so that an agent that edits without reading meets it too.
        if (parse(args)?.verb in setOf("edit", "plan")) applyMidTask(args.joinToString(" "))
        val real = env(REAL_CLIENT_ENV)
        val exit = try {
            if (real != null && args.firstOrNull() != MIDTASK_HOOK) forward(real, args) else dispatch(args)
        } catch (e: Failure) {
            fail(e.summary, e.detail)
        }
        if (args.firstOrNull() != MIDTASK_HOOK) log(args, exit, (System.nanoTime() - started) / 1_000_000)
        if (parse(args)?.verb == "model") applyMidTask(args.joinToString(" "))
        return Answer(exit, out.toString(), err.toString())
    }

    /**
     * The exit code of the shipped client at [real] for the call with [args], in a tier-2 run
     * (`docs/specs/edit-planner-eval.md` §4). Appends the output of that client to the output of this call.
     */
    private fun forward(real: String, args: List<String>): Int {
        val p = ProcessBuilder(listOf(real) + args).redirectInput(ProcessBuilder.Redirect.INHERIT).start()
        val stderr = java.util.concurrent.CompletableFuture.supplyAsync { p.errorStream.bufferedReader().readText() }
        out.append(p.inputStream.bufferedReader().readText())
        err.append(stderr.get())
        return p.waitFor()
    }

    /** A failure of a call, which [run] reports with [fail]. */
    private class Failure(val summary: String, val detail: String? = null) : RuntimeException(summary)

    private val variant: String get() = env(VARIANT_ENV) ?: SkillVariants.STRUCTURED_EDIT
    private val plannerVerbs: Boolean get() = variant != SkillVariants.DIRECT_EDIT

    /**
     * [EXIT_TOOLING], the exit code of a usage error. Writes on standard error the usage text of the shipped client,
     * `USAGE` in `Main.kt` of `:xdl-lsp-client`, without the structured-edit verbs in the direct-edit variant.
     */
    private fun usage(): Int {
        err.append(
            "usage:\n" +
                "  xdl-lsp-client validate     [--root <dir>] <file>...\n" +
                "  xdl-lsp-client effective    [--root <dir>] <file>\n" +
                "  xdl-lsp-client explain      [--root <dir>] <file>\n" +
                "  xdl-lsp-client catalog      [--root <dir>] <file>\n" +
                "  xdl-lsp-client list-scripts  --root <dir>\n" +
                (if (plannerVerbs) {
                    "  xdl-lsp-client model        [--root <dir>] [--dump] [--node <id>] <file>\n" +
                        "  xdl-lsp-client edit         [--root <dir>] [--dry-run] <file> [<textSha>] <ops-json | ->\n" +
                        "  xdl-lsp-client undo         [--root <dir>] <file> <resultSha>\n"
                } else ""),
        )
        return EXIT_TOOLING
    }

    private fun fail(summary: String, detail: String? = null): Int {
        err.append("xdl-lsp-client: ").append(summary).append('\n')
        if (!detail.isNullOrBlank()) err.append("  ").append(detail).append('\n')
        return EXIT_TOOLING
    }

    private class Parsed(val verb: String, val files: List<String>, val root: String?, val flags: Map<String, String?>)

    /**
     * The verb, the files and the options of [args], or null when there is no verb or an option has no value. An
     * option may come before the verb, as in the shipped client.
     */
    private fun parse(args: List<String>): Parsed? {
        var verb: String? = null
        var root: String? = null
        val files = ArrayList<String>()
        val flags = LinkedHashMap<String, String?>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                a == "--root" -> { root = args.getOrNull(i + 1) ?: return null; i += 2 }
                a == "--node" -> { flags["--node"] = args.getOrNull(i + 1) ?: return null; i += 2 }
                a == "--dump" || a == "--dry-run" -> { flags[a] = null; i++ }
                verb == null -> { verb = a; i++ }
                else -> { files += a; i++ }
            }
        }
        return Parsed(verb ?: return null, files, root, flags)
    }

    private fun dispatch(args: List<String>): Int {
        if (args.any { it == "--help" || it == "-h" } || args.firstOrNull() == "help") {
            usage()
            out.append(err)
            err.setLength(0)
            if (plannerVerbs) out.append("\nmodel and edit: see the skill's reference/planner.md.\n")
            return EXIT_CLEAN
        }
        val p = parse(args) ?: return usage()
        return when (p.verb) {
            "validate" -> if (p.files.isEmpty()) usage() else validate(p)
            "effective", "explain", "catalog" -> if (p.files.size != 1) usage() else export(p)
            "list-scripts" -> if (p.files.isNotEmpty() || p.root == null) usage() else listScripts(p.root)
            "model" -> if (!plannerVerbs || p.files.size != 1) usage() else model(p)
            "edit", "plan" -> if (!plannerVerbs || p.files.size !in 2..3) usage() else edit(p)
            "undo" -> if (!plannerVerbs || p.files.size != 2) usage() else undo(p)
            MIDTASK_HOOK -> midTaskHook()
            else -> usage()
        }
    }

    /** A file that a call names, with its build and its path in that build. */
    private inner class Target(file: String, root: String?) {
        val file: File = File(file).absoluteFile
        val text: String = runCatching { this.file.readText() }.getOrElse {
            throw Failure("cannot read file", "$file: ${it.message ?: it.javaClass.simpleName}")
        }
        val buildRoot: File = root?.let { File(it).absoluteFile } ?: findRoot(this.file.parentFile)

        init {
            // In a tier-1 run, this check keeps an agent that goes into a real checkout outside its workspace from
            // planning or writing there. A path passes when its canonical path starts with the path of the workspace;
            // see the `TODO` of `run`.
            env(ROOT_ENV)?.let { File(it).canonicalFile }?.let { ws ->
                listOf(this.file, buildRoot).forEach { f ->
                    if (!f.canonicalPath.startsWith(ws.path)) throw Failure("outside the workspace", "${f.path} is not under ${ws.path}")
                }
            }
        }
        val path: String = this.file.relativeTo(buildRoot).invariantSeparatorsPath
        val build: TierOneBuild by lazy { TierOneBuild.of(Workspace.load(buildRoot).with(mapOf(path to text))) }
    }

    private fun findRoot(dir: File): File {
        var d: File? = dir
        while (d != null) {
            if (File(d, TierOneBuild.SETTINGS_FILE).isFile) return d
            d = d.parentFile
        }
        return dir
    }

    // region validate

    private fun validate(p: Parsed): Int {
        val targets = p.files.map { Target(it, p.root) }
        val items = targets.flatMap { t ->
            val map = t.build.sourceMap(t.path) ?: return@flatMap emptyList()
            val diags = if (t.build.registry == null && !t.path.endsWith(".xdls")) t.build.registryErrors else t.build.diagnostics(t.path)
            diags.map { d ->
                val file = if (d.path == t.path) t.file.path else File(t.buildRoot, d.path).path
                val dmap = if (d.path == t.path) map else t.build.sourceMap(d.path) ?: map
                val s = dmap.resolve(d.loc)
                val e = dmap.resolve(maxOf(d.endLoc, d.loc))
                jsonObj(
                    "file" to jsonStr(file),
                    "severity" to jsonStr(if (d.warning) "warning" else "error"),
                    "range" to jsonObj("line" to "${s.line}", "col" to "${s.column}", "endLine" to "${e.line}", "endCol" to "${e.column}"),
                    "message" to jsonStr(d.message),
                    "code" to d.code?.let(::jsonStr),
                )
            }
        }
        out.append(if (items.isEmpty()) "[]" else items.joinToString(",\n  ", "[\n  ", "\n]")).append('\n')
        return if (items.isEmpty()) EXIT_CLEAN else EXIT_DIAGNOSTICS
    }

    // endregion

    // region JSON exports

    private fun export(p: Parsed): Int {
        val t = Target(p.files.single(), p.root)
        val build = t.build
        val registry = build.registry ?: throw Failure(NO_DEFINITION)
        if (p.verb == "catalog") return emit(CatalogJson.serialize(registry, contextOf(t.path)))
        val parsed = Parser.parse(t.path, t.text) as? ParseResult.Valid ?: throw Failure(NO_DEFINITION)
        val result = build.evaluate(t.path, parsed.file, parsed.sourceMap)
        val definition = result.definition ?: throw Failure(NO_DEFINITION)
        return when (p.verb) {
            "effective" -> emit(EffectiveDefinitionJson.serialize(definition))
            else -> emit(ContributionsJson.serialize(definition, build.resolution(t.path, parsed.file).environment))
        }
    }

    private fun contextOf(path: String): String? = when {
        path.endsWith(TierOneBuild.SETTINGS_FILE) -> "settings"
        path.endsWith(".gradle.xdl") -> "project"
        else -> null
    }

    private fun listScripts(root: String): Int {
        val ws = Workspace.load(File(root).absoluteFile)
        val scripts = listOfNotNull(TierOneBuild.SETTINGS_FILE.takeIf { it in ws.files }) + TierOneBuild.projectFiles(ws)
        return emit(ExtensionPayloads.export("scripts" to Json.Arr(scripts.map(Json::Str))))
    }

    private fun emit(payload: String): Int {
        out.append(payload)
        if (!payload.endsWith("\n")) out.append('\n')
        return EXIT_CLEAN
    }

    // endregion

    // region model

    private fun model(p: Parsed): Int {
        val t = Target(p.files.single(), p.root)
        // `TierOneBuild.model` throws when the registry does not build; see its `TODO`.
        val model = t.build.model(t.path) ?: throw Failure(NO_DEFINITION)
        val sha = sha256(t.text)
        val nodeId = p.flags["--node"]
        val shown = if (nodeId == null) model else {
            val node = model.root?.let { EditBatch.find(it, nodeId) } ?: throw Failure("no node '$nodeId' in this document")
            model.copy(root = node)
        }
        if ("--dump" in p.flags) {
            out.append("textSha ").append(sha).append('\n').append(EditorModelDump.render(shown))
            return EXIT_CLEAN
        }
        return emit(ExtensionPayloads.export("textSha" to Json.Str(sha), *EditorModelJson.encode(shown.copy(textSha = null)).entries.toTypedArray()))
    }

    // endregion

    // region edit

    /**
     * The exit code of `edit`, the structured edit of `docs/specs/edit-planner-for-agents.md` §4.3. Plans the ops of
     * [p] with [EditBatch], the code that the server runs, and writes the result unless `--dry-run` is given. Its
     * output and its exit codes are those of the shipped client. A written answer leaves out the `edits` and the old
     * `textSha`. When the registry does not build, it throws ([TierOneBuild.model]).
     */
    private fun edit(p: Parsed): Int {
        val fileArg = p.files.firstOrNull() ?: return usage()
        // An argument with the shape of a `textSha` is the `textSha`, before or after the ops, since agents write both
        // orders.
        val rest = p.files.drop(1)
        val shaArg = rest.firstOrNull { SHA.matches(it) }
        val opsArg = (rest - listOfNotNull(shaArg)).singleOrNull() ?: return usage()
        val t = Target(fileArg, p.root)
        val textSha = sha256(t.text)
        if (shaArg != null && shaArg != textSha) {
            return documentChanged()
        }
        val opsText = if (opsArg == "-") System.`in`.bufferedReader().readText() else opsArg
        val ops = try { Json.parse(opsText) } catch (e: JsonParseException) { throw Failure("the ops are not JSON: ${e.message}") }
        val written = "--dry-run" !in p.flags
        return when (val result = EditBatch.run(BuildTarget(t.build.workspace, t.path), t.text, ops)) {
            is EditBatch.Result.Invalid -> throw Failure(result.reason)
            is EditBatch.Result.Refused -> {
                err.append("xdl-lsp-client: ").append(result.reason).append('\n')
                EXIT_REFUSED
            }
            is EditBatch.Result.Planned -> {
                val resultSha = sha256(result.result)
                if (written) {
                    val now = runCatching { t.file.readText() }.getOrNull()
                    if (now == null || sha256(now) != textSha) {
                        return documentChanged()
                    }
                    t.file.writeText(result.result)
                    undoFile(resultSha).let { f -> f.parentFile.mkdirs(); f.writeText(t.text) }
                    if (result.lost.isNotEmpty()) {
                        err.append("xdl-lsp-client: this change removed ").append(result.lost.joinToString("; "))
                            .append(". If the user did not ask for that, tell them, and offer to restore the file: xdl-lsp-client undo ")
                            .append(fileArg).append(' ').append(resultSha).append('\n')
                    }
                }
                val fields = EditBatch.encode(result, t.text, textSha, resultSha, written)
                    .filter { !written || (it.first != "edits" && it.first != "textSha") }
                emit(ExtensionPayloads.export(*fields.toTypedArray()))
            }
        }
    }

    private fun documentChanged(): Int {
        err.append("xdl-lsp-client: the document changed since its editor model was built\n")
        return EXIT_STALE
    }

    /** The builds of [base] with each text of the document [path] that [EditBatch] reads, one per text. */
    private class BuildTarget(private val base: Workspace, private val path: String) : EditTarget {
        private val builds = HashMap<String, TierOneBuild>()

        private fun build(text: String): TierOneBuild = builds.getOrPut(text) { TierOneBuild.of(base.with(mapOf(path to text))) }

        override fun model(text: String): EditorModel? = build(text).model(path)

        override fun plan(text: String, op: EditOp): EditPlan = build(text).plan(path, op)

        override fun errors(text: String): Set<String> =
            build(text).diagnostics(path).filter { !it.warning }.map { it.message }.toSet()

        override fun warnings(text: String): Set<String> =
            build(text).diagnostics(path).filter { it.warning }.map { it.message }.toSet()
    }

    /** The file in which `undo` finds the text that the `edit` writing [resultSha] replaced. */
    private fun undoFile(resultSha: String): File =
        File(env(STATE_ENV) ?: System.getProperty("java.io.tmpdir"), "xdl-plan-undo/$resultSha")

    /**
     * The exit code of `undo`. Puts the file back as it was before the `edit` that wrote [resultSha], when the file
     * still has that text.
     */
    private fun undo(p: Parsed): Int {
        val (fileArg, resultSha) = p.files
        val t = Target(fileArg, p.root)
        if (sha256(t.text) != resultSha) {
            err.append("xdl-lsp-client: the file changed after that edit; nothing restored\n")
            return EXIT_STALE
        }
        val saved = undoFile(resultSha).takeIf { it.isFile } ?: throw Failure("no edit wrote this text; nothing to restore")
        t.file.writeText(saved.readText())
        return emit(ExtensionPayloads.export("restored" to Json.Bool(true), "textSha" to Json.Str(sha256(saved.readText()))))
    }

    // endregion

    // region Call log and mid-task change

    private fun log(args: List<String>, exit: Int, millis: Long) {
        val path = env(LOG_ENV) ?: return
        val line = Json.Obj(listOf(
            "args" to Json.Arr(args.map(Json::Str)),
            "exit" to Json.Num(exit.toLong()),
            "millis" to Json.Num(millis),
            "stderr" to Json.Str(err.toString()),
        )).render().replace("\n", " ")
        runCatching { File(path).appendText(line + "\n") }
    }

    /**
     * The exit code of the `PostToolUse` hook that the runner sets for a concurrent-edit task, [EXIT_CLEAN] for any
     * input. Claude Code passes the tool call to the hook as JSON on standard input. A call that names a file the
     * mid-task change touches counts as the agent's read of that file.
     */
    private fun midTaskHook(): Int {
        val call = runCatching { Json.parse(System.`in`.bufferedReader().readText()) as? Json.Obj }.getOrNull() ?: return EXIT_CLEAN
        val input = call["tool_input"] as? Json.Obj ?: return EXIT_CLEAN
        applyMidTask(listOf("file_path", "command", "path").mapNotNull { (input[it] as? Json.Str)?.value }.joinToString(" "))
        return EXIT_CLEAN
    }

    /**
     * Applies the change of a concurrent-edit task to the workspace once, right after the agent first reads a file that
     * the change touches, or right before its first `edit` of such a file (`docs/specs/edit-planner-eval.md` §5.2).
     * Every variant then meets the change at the same point, between the start of the task and its edit. [trigger] is
     * the text of the call that reads or edits, such as a command or a path.
     */
    private fun applyMidTask(trigger: String) {
        val patch = env(MIDTASK_ENV) ?: return
        val state = env(STATE_ENV) ?: return
        val marker = File(state, "midtask-applied")
        if (marker.exists()) return
        val dir = File(env(ROOT_ENV) ?: return).absoluteFile
        val perturbation = Perturbation.ofYaml(File(patch).readText())
        val spelled = trigger.replace(File.separatorChar, '/')
        if (perturbation.paths.none { it in spelled }) return
        val changed = perturbation.applyTo(Workspace.load(dir)) ?: return
        changed.files.forEach { (path, text) -> if (Workspace.load(dir).files[path] != text) File(dir, path).writeText(text) }
        marker.parentFile.mkdirs()
        marker.writeText("")
    }

    // endregion

    companion object {
        const val EXIT_CLEAN = 0
        const val EXIT_DIAGNOSTICS = 1
        const val EXIT_TOOLING = 2
        const val EXIT_REFUSED = 3
        const val EXIT_STALE = 4
        private val SHA = Regex("[0-9a-f]{64}")

        /**
         * The verb of the call that the `PostToolUse` hook of a run makes ([midTaskHook]), which [run] neither logs nor
         * forwards.
         */
        const val MIDTASK_HOOK = "__midtask-hook"

        const val VARIANT_ENV = "XDL_EVAL_VARIANT"
        const val LOG_ENV = "XDL_EVAL_LOG"
        const val ROOT_ENV = "XDL_EVAL_ROOT"
        const val MIDTASK_ENV = "XDL_EVAL_MIDTASK"
        const val STATE_ENV = "XDL_EVAL_STATE"
        const val REAL_CLIENT_ENV = "XDL_EVAL_REAL_CLIENT"

        private const val NO_DEFINITION = "no effective definition for this document"

        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

        private fun jsonStr(s: String) = Json.Str(s).render()
        private fun jsonObj(vararg fields: Pair<String, String?>): String =
            fields.filter { it.second != null }.joinToString(", ", "{", "}") { "${jsonStr(it.first)}: ${it.second}" }
    }
}
