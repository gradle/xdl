package xdl.editeval

import xdl.editor.model.EditOpJson
import xdl.editor.model.EditPlan
import xdl.json.Json
import java.io.File
import kotlin.system.exitProcess

// TODO: Name `paired.md` in the line of `report`. Today the line names only `runs.csv` and `summary.md`, and
// `report` writes all three.
internal const val USAGE = """usage:
  xdl-eval client <verb> …                         the xdl-lsp-client stand-in (installed as xdl-lsp-client)
  xdl-eval plan-ops <workspace> <document> <ops>   plan ops in order over a workspace document; prints the text
  xdl-eval run --out <dir> --variant <direct-edit|structured-edit,…> --model <model,…> [--runs <n>] [--tasks <id,…|class:<name>,…>]
               [--jobs <n>] [--max-turns <n>] [--skill auto|invoke] [--api-key-file <file>] [--no-bare]
               --gradle-skills <dir> [--real-tools <bin>:<bin> [--real-java <jdk>]]
                                                   run agents through tasks with every skill variant
                                                   and model given;
                                                   each run writes run.json
  xdl-eval grade <out>                             grade and price every run under <out> again (after a
                                                   grader fix, or a model's price)
  xdl-eval report <out>                            runs.csv and summary.md from every run.json under <out>
  xdl-eval dumps <workspace>                       what the grader compares, per document
  xdl-eval manifest <workspace>                    write the schema manifest that the real client reads
"""

private fun evalDir(): File =
    System.getenv("XDL_EVAL_DIR")?.let(::File)
        ?: File(System.getProperty("user.dir")).let { cwd ->
            generateSequence(cwd) { it.parentFile }.firstOrNull { File(it, "agents/edit-planner-eval/tasks").isDirectory }
                ?.let { File(it, "agents/edit-planner-eval") }
        }
        ?: error("run from the repository, or set XDL_EVAL_DIR to agents/edit-planner-eval")

/**
 * Runs the `xdl-eval` program, whose command line is [USAGE]. On a failure, the program prints its reason on
 * standard error, or a usage text for a usage error, and exits with 2. Two failures have codes of their own.
 * `plan-ops` exits with 3 when the planner refuses an op, and `run` exits with 1 when every run failed outside the
 * agent. The exit codes of `client` are those of the shipped client ([Client]), except for the third behavior below.
 *
 * Four behaviors of the command line are to change. In a tier-2 run, `client` answers `model`, `edit` and `undo` in
 * the direct-edit variant. `client` accepts a file under a sibling directory of the workspace. Its `model` and `edit`
 * end with exit code 1 when the schemas do not build. `grade` reads the reply of another turn as the last reply when
 * a run has 10 turns or more. See the `TODO`s of [Client.run], [TierOneBuild.model] and `regrade`.
 *
 * An exception that escapes `main`, such as the failure to load a task file, ends the JVM with exit code 1 and a
 * stack trace.
 */
fun main(args: Array<String>) {
    exitProcess(
        when (args.firstOrNull()) {
            "client" -> Client().run(args.drop(1)).let { a -> print(a.stdout); System.err.print(a.stderr); a.exit }
            "plan-ops" -> planOps(args.drop(1))
            "run" -> run(args.drop(1))
            "grade" -> regrade(args.drop(1))
            "report" -> report(args.drop(1))
            "dumps" -> args.getOrNull(1)?.let { dir ->
                Grader.dumps(Workspace.load(File(dir))).forEach { (path, d) -> println("===== $path"); println(d) }; 0
            } ?: usageError()
            "manifest" -> args.getOrNull(1)?.let { dir -> RealManifest.write(File(dir)); 0 } ?: usageError()
            else -> usageError()
        },
    )
}

private fun usageError(): Int {
    System.err.print(USAGE)
    return 2
}

/**
 * The options of [args] by name, `--` included, or null when an argument is not an option or an option has no
 * value.
 */
private fun options(args: List<String>): Map<String, String>? {
    val m = LinkedHashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        if (!a.startsWith("--")) return null
        if (a == "--no-bare") { m[a] = ""; i++; continue }
        m[a] = args.getOrNull(i + 1) ?: return null
        i += 2
    }
    return m
}

/** The tasks under [evalDir] that [filter], the value of `--tasks`, names, or every task when it is null. */
fun loadTasks(evalDir: File, filter: String?): List<EvalTask> {
    val all = File(evalDir, "tasks").listFiles { f -> f.name.endsWith(".yaml") }!!.sortedBy { it.name }.map(EvalTask::load)
    if (filter == null) return all
    val parts = filter.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    return all.filter { t -> parts.any { p -> if (p.startsWith("class:")) t.taskClass == p.removePrefix("class:") else t.id == p } }
}

private fun run(args: List<String>): Int {
    val o = options(args) ?: return usageError()
    val out = File(o["--out"] ?: return usageError())
    fun list(name: String) = o[name]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
    val variants = list("--variant") ?: return usageError()
    val models = list("--model") ?: return usageError()
    val bare = "--no-bare" !in o
    val apiKey = o["--api-key-file"]?.let { path ->
        val f = File(path.replaceFirst(Regex("^~"), System.getProperty("user.home")))
        if (!f.isFile) { System.err.println("xdl-eval: no API key file at $f"); return 2 }
        f.readText().trim().ifEmpty { System.err.println("xdl-eval: the API key file $f is empty"); return 2 }
    } ?: System.getenv("ANTHROPIC_API_KEY")?.takeIf { it.isNotEmpty() }
    if (bare && apiKey == null) {
        System.err.println("xdl-eval: --bare needs an API key (it reads no OAuth login): pass --api-key-file <file> or set ANTHROPIC_API_KEY, or pass --no-bare to run with this machine's own settings")
        return 2
    }
    val dir = evalDir()
    val launcher = File(System.getProperty("xdl.eval.launcher") ?: System.getenv("XDL_EVAL_LAUNCHER")
        ?: File(dir, "build/install/xdl-eval/bin/xdl-eval").path)
    val tasks = loadTasks(dir, o["--tasks"])
    val runs = o["--runs"]?.toInt() ?: 1
    if (tasks.isEmpty()) { System.err.println("xdl-eval: no task matches --tasks ${o["--tasks"]}"); return 2 }
    // The shuffle spreads a slow period of the API over the runs of every variant and model.
    val specs = tasks.flatMap { t -> variants.flatMap { v -> models.flatMap { model -> (1..runs).map { Runner.Spec(t, v, model, it) } } } }
        .shuffled()
    val skillLabel = o["--skill"] ?: Runner.SkillMode.AUTO.label
    val skill = Runner.SkillMode.entries.firstOrNull { it.label == skillLabel } ?: return usageError()
    // `--real-tools` makes the runs tier-2 runs (`docs/specs/edit-planner-eval.md` §4).
    val realTools = o["--real-tools"]?.split(':')?.filter { it.isNotEmpty() }?.map(::File)
    val realJava = o["--real-java"]?.let(::File)
    val gradleSkills = o["--gradle-skills"]?.let(::File) ?: run {
        System.err.println(
            "xdl-eval: run needs --gradle-skills <dir>, a directory that holds the ${SkillVariants.GRADLE_PLUGIN} " +
                "plugin, such as the tools/skills directory of a Gradle distribution with XDL support"
        )
        return 2
    }
    if (!File(gradleSkills, SkillVariants.GRADLE_PLUGIN).isDirectory) {
        System.err.println("xdl-eval: no ${SkillVariants.GRADLE_PLUGIN} plugin under the Gradle skills directory $gradleSkills")
        return 2
    }
    val runner = Runner(dir, gradleSkills, out, launcher, bare, o["--max-turns"]?.toInt() ?: 40, skill, apiKey, realTools = realTools, realJava = realJava)
    val outcomes = runner.runAll(specs, o["--jobs"]?.toInt() ?: 1).map { d ->
        val r = Json.parse(File(d, Runner.RUN_RECORD).readText()) as Json.Obj
        (r["outcome"] as Json.Str).value.also { println("${d.relativeTo(out)}  $it") }
    }
    val reported = report(listOf(out.path))
    // The exit code reports a failure of the harness and never a score, so that a build that runs the eval does not
    // fail on a low pass rate. When every run failed outside the agent, nothing was measured.
    if (outcomes.all { it == Grade.Outcome.ERROR.label }) {
        System.err.println("xdl-eval: all ${outcomes.size} runs failed outside the agent (see each run.json); nothing was measured")
        return 1
    }
    return reported
}

private fun regrade(args: List<String>): Int {
    val out = File(args.singleOrNull() ?: return usageError())
    val dir = evalDir()
    val tasks = loadTasks(dir, null).associateBy { it.id }
    out.walkTopDown().filter { it.name == Runner.RUN_RECORD }.forEach { f ->
        val runDir = f.parentFile
        val o = Json.parse(f.readText()) as Json.Obj
        val task = tasks.getValue((o["task"] as Json.Str).value)
        // TODO: Sort the turn streams by the number of their turn, as `Prices.ofRun` does. Today they sort by name,
        // so with 10 turns or more `turn-10` sorts before `turn-2`, and the regrade grades the reply of another turn
        // as the last reply.
        val turns = runDir.listFiles { x -> Runner.TURN_STREAM.matches(x.name) }!!.sortedBy { it.name }
        fun message(t: File) = t.readLines().mapNotNull { runCatching { Json.parse(it) as? Json.Obj }.getOrNull() }
            .filter { (it["type"] as? Json.Str)?.value == "result" }.mapNotNull { (it["result"] as? Json.Str)?.value }.joinToString("\n\n")
        if ((o["outcome"] as? Json.Str)?.value == Grade.Outcome.ERROR.label) return@forEach
        val v = Grade.grade(
            task, Workspace.load(File(dir, "workspaces/${task.workspace}")),
            File(runDir, Runner.AFTER_FIRST_TURN_DIR).takeIf { it.isDirectory }?.let(Workspace::load),
            Workspace.load(File(runDir, Runner.WORKSPACE_DIR)),
            turns.firstOrNull()?.let(::message).orEmpty(), turns.lastOrNull()?.let(::message).orEmpty(),
        )
        val costs = Prices.ofRun(runDir)
        fun repriced(obj: Json.Obj, cost: Pair<Double, String>) = Json.Obj(
            obj.entries.filter { it.first != "cost_basis" }.map { (k, value) -> k to if (k == "cost_usd") Json.Real(cost.first) else value } +
                ("cost_basis" to Json.Str(cost.second)),
        )
        val updated = Json.Obj(o.entries.map { (k, value) ->
            k to when (k) {
                "outcome" -> Json.Str(v.outcome.label)
                "matched" -> v.matched?.let(Json::Str) ?: Json.Null
                "notes" -> Json.Arr(v.notes.map(Json::Str))
                "total" -> if (costs.isEmpty()) value else repriced(value as Json.Obj, costs.sumOf { it.first } to Prices.basis(costs.map { it.second }))
                "turns" -> Json.Arr((value as Json.Arr).items.mapIndexed { i, t ->
                    costs.getOrNull(i)?.let { repriced(t as Json.Obj, it) } ?: t
                })
                else -> value
            }
        })
        f.writeText(updated.render() + "\n")
        println("${runDir.relativeTo(out)}  ${v.outcome.label}")
    }
    return report(listOf(out.path))
}

/**
 * The exit code of `plan-ops` with [args]. Plans each op over the text that the earlier ops left, and prints the final
 * text of the document. The ops are a file, or standard input for `-`, that holds one op or a JSON array of ops. The
 * line of each op on standard error is its plan, or the reason it was not planned.
 *
 * It is a tool for a task author. The expected result of a task converted from a case of the planner
 * (`docs/specs/edit-planner-eval.md` §5.1) is what it prints.
 */
private fun planOps(args: List<String>): Int {
    if (args.size != 3) return usageError()
    val (dir, document, opsArg) = args
    val opsText = if (opsArg == "-") System.`in`.bufferedReader().readText() else File(opsArg).readText()
    val ops = (Json.parse(opsText) as? Json.Arr ?: Json.Arr(listOf(Json.parse(opsText)))).items
    var ws = Workspace.load(File(dir))
    ops.forEachIndexed { k, json ->
        val op = EditOpJson.decode(json).getOrElse { System.err.println("op ${k + 1}: ${it.message}"); return 2 }
        when (val plan = TierOneBuild.of(ws).plan(document, op)) {
            is EditPlan.Refused -> { System.err.println("op ${k + 1} (${op.kind.wire} ${op.node}): ${plan.reason}"); return 3 }
            is EditPlan.Planned -> {
                ws = ws.with(mapOf(document to applyEdits(ws.files.getValue(document), plan)))
                System.err.println("op ${k + 1}: ${plan.label}; select ${plan.select}" +
                    (plan.dropped?.let { "; dropped $it" } ?: "") + (plan.added?.let { "; added $it" } ?: "") +
                    (plan.retyped?.let { "; retyped $it" } ?: ""))
            }
        }
    }
    print(ws.files.getValue(document))
    return 0
}

/** [text] with the edits of [plan] applied, as a client applies them (`docs/specs/visual-editor-edits.md` §1). */
fun applyEdits(text: String, plan: EditPlan.Planned): String =
    plan.edits.sortedByDescending { it.start }.fold(text) { acc, e -> acc.substring(0, e.start) + e.newText + acc.substring(e.end) }
