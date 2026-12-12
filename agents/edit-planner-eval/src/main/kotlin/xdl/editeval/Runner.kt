package xdl.editeval

import xdl.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The driver of agents through the tasks (`docs/specs/edit-planner-eval.md` §8). The agent of a run is Claude Code in
 * headless mode. A run gets a fresh copy of the workspace of its task, the skills of its variant as its only plugins,
 * and the stand-in client ([Client]) on its `PATH` as `xdl-lsp-client`. The runs are tier-1 or tier-2 runs (§4), by
 * [realTools].
 *
 * A run directory keeps, among other files:
 *
 * - the stream of every turn;
 * - the call log of the stand-in client;
 * - the files after the first turn and at the end;
 * - the run record, [RUN_RECORD], with the grade, the token usage per turn and in total, the cost and the tool calls.
 */
class Runner(
    private val evalDir: File,
    private val gradleSkills: File,
    private val out: File,
    private val toolLauncher: File,
    private val bare: Boolean,
    private val maxTurns: Int,
    private val skillMode: SkillMode = SkillMode.AUTO,
    /** The API key for `--bare`, which reads no OAuth login. Only the environment of the agent processes gets it. */
    private val apiKey: String? = null,
    private val claude: String = "claude",
    /**
     * The `bin` directories of the shipped `xdl-lsp-client` and `xdl-lsp` images for a tier-2 run
     * (`docs/specs/edit-planner-eval.md` §4), or null for a tier-1 run.
     */
    private val realTools: List<File>? = null,
    /** The JDK that runs the shipped tools of a tier-2 run, or null for the `JAVA_HOME` of `xdl-eval`. */
    private val realJava: File? = null,
) {
    /**
     * How a run loads the skill, by the [label] that `--skill` and the run record give it. `AUTO` leaves loading the
     * skill to the model, as in a user's session. `INVOKE` starts the first prompt with the slash command of
     * [GRADLE_SKILL], so that every run reads the skill text of its variant, and the variants differ only in that text
     * (`docs/specs/edit-planner-eval.md` §9).
     */
    enum class SkillMode(val label: String) { AUTO("auto"), INVOKE("invoke") }

    /**
     * One run to make: a task, a skill variant, a model, and the number of the run among the runs of that task with
     * that variant and that model.
     */
    class Spec(val task: EvalTask, val variant: String, val model: String, val index: Int)

    init {
        // Without `--bare`, Claude Code loads every `CLAUDE.md` from the working directory up. A run directory
        // inside a repository would give the run the instructions of that repository.
        val repo = generateSequence(out.absoluteFile) { it.parentFile }.firstOrNull { File(it, ".git").exists() }
        require(repo == null) { "--out must be outside any repository (it is inside $repo): a run would load its CLAUDE.md" }
    }

    // region Runs

    fun runAll(specs: List<Spec>, jobs: Int): List<File> {
        val pool = Executors.newFixedThreadPool(jobs)
        val dirs = specs.map { spec -> pool.submit<File> { runOne(spec) } }
        pool.shutdown()
        return dirs.map { it.get() }
    }

    /**
     * The run directory of [spec]. Runs it again after a pause when it ended on a rate limit or an overload
     * ([RATE_LIMITED]), up to [RATE_LIMIT_ATTEMPTS] runs in all, and keeps the last run.
     *
     * Claude Code retries a failed API call by itself. A run that still ends on such an error met a lasting limit,
     * which a pause can outlast. Such a run is not a result of the variant.
     */
    fun runOne(spec: Spec): File {
        var pauseMillis = RATE_LIMIT_PAUSE_MILLIS
        repeat(RATE_LIMIT_ATTEMPTS - 1) {
            val (dir, apiError) = attempt(spec)
            if (apiError == null || !RATE_LIMITED.containsMatchIn(apiError)) return dir
            Thread.sleep(pauseMillis)
            pauseMillis *= 2
        }
        return attempt(spec).first
    }

    /**
     * The directory of one run of [spec], and the error outside the agent that ended it, such as an API error or a
     * timeout, or null when none did.
     */
    private fun attempt(spec: Spec): Pair<File, String?> {
        val task = spec.task
        val dir = File(out, "${task.id}/${spec.variant}-${spec.model}-${spec.index}").apply { deleteRecursively(); mkdirs() }
        val ws = File(dir, WORKSPACE_DIR)
        val start = Workspace.load(File(evalDir, "workspaces/${task.workspace}"))
        start.writeTo(ws)
        val bin = File(dir, "bin").apply { mkdirs() }
        shim(File(bin, "xdl-lsp-client"), "exec '${toolLauncher.absolutePath}' client \"$@\"")
        // This `xdl-gradle-sync` syncs nothing. The shipped `xdl-gradle-sync` runs Gradle, while a tier-1 run reads the
        // files of the build and a tier-2 run reads the manifest written below.
        shim(File(bin, "xdl-gradle-sync"), "echo 'xdl-gradle-sync: the schema manifest is up to date'")
        val state = File(dir, "state").apply { mkdirs() }
        // A tier-2 run reads the manifest that `xdl-gradle-sync` would write (`RealManifest`). The servers of the run
        // listen in a directory of their own, with a short path, since a socket path on macOS holds at most 104 bytes.
        val sockets = realTools?.let {
            RealManifest.write(ws)
            Files.createTempDirectory(Path.of("/tmp"), "xe").toFile()
        }
        if (!task.midTask.isEmpty()) File(dir, MIDTASK_FILE).writeText(task.midTask.toYaml())

        val env = mapOf(
            "PATH" to (listOf(bin) + realTools.orEmpty()).joinToString(":", postfix = ":${System.getenv("PATH")}") { it.absolutePath },
            Client.VARIANT_ENV to spec.variant,
            Client.LOG_ENV to File(dir, TOOL_LOG).absolutePath,
            Client.ROOT_ENV to ws.absolutePath,
            Client.STATE_ENV to state.absolutePath,
        ) + realEnv(sockets) + (if (task.midTask.isEmpty()) emptyMap() else mapOf(Client.MIDTASK_ENV to File(dir, MIDTASK_FILE).absolutePath)) +
            (apiKey?.let { mapOf("ANTHROPIC_API_KEY" to it) } ?: emptyMap())

        val plugins = variantPlugins(spec.variant)
        val turns = ArrayList<Turn>()
        var session: String? = null
        var afterFirst: Workspace? = null
        val first = if (skillMode == SkillMode.INVOKE) "/$GRADLE_SKILL ${task.prompt}" else task.prompt
        for ((k, prompt) in (listOf(first) + task.replies).withIndex()) {
            // The user's edit, made between the last answer of the agent and this reply.
            if (k > 0) task.beforeReply.getOrNull(k - 1)?.takeIf { !it.isEmpty() }?.let { change ->
                val now = Workspace.load(ws)
                change.applyTo(now)?.files?.forEach { (path, text) -> if (now.files[path] != text) File(ws, path).writeText(text) }
                    ?: File(dir, "before-reply-$k.failed").writeText("the user's edit did not apply to the agent's file")
            }
            val turn = runTurn(dir, ws, env, plugins, spec.model, prompt, session, k + 1)
            turns += turn
            session = turn.sessionId ?: session
            if (k == 0) afterFirst = Workspace.load(ws).also { it.writeTo(File(dir, AFTER_FIRST_TURN_DIR)) }
            if (turn.error != null || session == null) break
        }
        sockets?.let(::stopServers)
        val final = Workspace.load(ws)
        // A turn that ended on an API error, such as no credit or an overload, is not a result of the variant. Nor is a
        // turn with no result, such as one stopped after a timeout. The run is then an `error` run, which the report
        // does not count, and not a wrong run.
        val apiError = turns.firstNotNullOfOrNull { t ->
            (t.result?.get("terminal_reason") as? Json.Str)?.value?.takeIf { it == "api_error" }
                ?.let { "api error: " + ((t.result["result"] as? Json.Str)?.value ?: "") }
                ?: t.error?.takeIf { t.result == null || it == TIMEOUT_ERROR }
        }
        val verdict = if (apiError != null) Grade.Verdict(Grade.Outcome.ERROR, null, listOf(apiError)) else runCatching {
            Grade.grade(task, start, afterFirst, final, turns.firstOrNull()?.message.orEmpty(), turns.lastOrNull()?.message.orEmpty())
        }.getOrElse { Grade.Verdict(Grade.Outcome.INVALID, null, listOf("grader failed: $it")) }
        File(dir, RUN_RECORD).writeText(report(spec, turns, verdict, File(dir, TOOL_LOG)).render() + "\n")
        return dir to apiError
    }

    /** The environment of a tier-2 run, whose servers listen in [sockets]; empty for a tier-1 run. */
    private fun realEnv(sockets: File?): Map<String, String> {
        val tools = realTools ?: return emptyMap()
        val client = tools.map { File(it, "xdl-lsp-client") }.firstOrNull { it.canExecute() }
            ?: error("no xdl-lsp-client in ${tools.joinToString()}")
        return mapOf(Client.REAL_CLIENT_ENV to client.absolutePath, "XDG_RUNTIME_DIR" to sockets!!.absolutePath) +
            (realJava?.let { mapOf("JAVA_HOME" to it.absolutePath) } ?: emptyMap())
    }

    /** Stops the servers that the client of a run started in [sockets], and deletes the directory. */
    private fun stopServers(sockets: File) {
        sockets.listFiles { f -> f.name.endsWith(".pid") }.orEmpty().forEach { pid ->
            pid.readText().trim().toLongOrNull()?.let { ProcessHandle.of(it).ifPresent(ProcessHandle::destroy) }
        }
        sockets.deleteRecursively()
    }

    private fun shim(file: File, body: String) {
        file.writeText("#!/bin/sh\n$body\n")
        file.setExecutable(true)
    }

    /**
     * The plugins of [variant], which [SkillVariants.materialize] builds once per output directory.
     *
     * TODO: Build the variant again, or stop every run, when [SkillVariants.materialize] fails. Today it fails after
     * it copied the shipped skills into the variant's directory, and a later run of the same output directory finds
     * that directory and runs on the half-patched copy.
     */
    private fun variantPlugins(variant: String): List<File> = synchronized(this) {
        val dir = File(out, "variants/$variant")
        if (!dir.isDirectory) SkillVariants.materialize(evalDir, gradleSkills, variant, dir)
        listOf(File(dir, "xdl-lang"), File(dir, SkillVariants.GRADLE_PLUGIN))
    }

    // endregion

    // region Turns

    class Turn(
        val stream: File,
        val sessionId: String?,
        val message: String,
        val error: String?,
        val result: Json.Obj?,
        val toolUses: List<Pair<String, Json>>,
        /** The distinct model calls the turn made (`num_turns` undercounts a turn that starts with a slash command). */
        val apiCalls: Int,
    )

    private fun runTurn(dir: File, ws: File, env: Map<String, String>, plugins: List<File>, model: String, prompt: String, session: String?, n: Int): Turn {
        val stream = File(dir, turnStream(n))
        val cmd = ArrayList<String>()
        cmd += listOf(claude, "-p", prompt, "--model", model, "--output-format", "stream-json", "--verbose", "--max-turns", maxTurns.toString())
        // `--bare` skips the hooks, the memory and the `CLAUDE.md` of the operator, but not the plugins that the
        // operator installed. `--setting-sources project` leaves out the user settings that enable those plugins and
        // their hooks, so that only the plugins of the variant load, with or without `--bare`.
        if (bare) cmd += "--bare"
        cmd += listOf("--setting-sources", "project", "--strict-mcp-config")
        // The permission mode of the operator, such as auto mode, must not apply to a run. Only the tools listed
        // below may run, and no other tool is approved during the run.
        cmd += listOf("--permission-mode", "default")
        // Auto-memory is off, since it puts a folder named after the working directory into the system prompt. In a
        // run, a small model used that folder as its workspace, found it empty, and searched elsewhere.
        //
        // For a concurrent-edit task, a `PostToolUse` hook passes each Read, Bash or Grep call of the agent to the
        // stand-in client, for the mid-task change; see `applyMidTask` in `Client.kt`.
        val hook = if (env.containsKey(Client.MIDTASK_ENV)) ", \"hooks\": {\"PostToolUse\": [{\"matcher\": \"Read|Bash|Grep\", " +
            "\"hooks\": [{\"type\": \"command\", \"command\": \"xdl-lsp-client ${Client.MIDTASK_HOOK}\"}]}]}" else ""
        cmd += listOf("--settings", "{\"autoMemoryEnabled\": false$hook}")
        plugins.forEach { cmd += listOf("--plugin-dir", it.absolutePath) }
        cmd += listOf(
            "--allowedTools", "Read", "Glob", "Grep", "Edit", "Write", "Skill",
            "Bash(xdl-lsp-client:*)", "Bash(xdl-gradle-sync:*)", "Bash(command -v:*)", "Bash(ls:*)", "Bash(cat:*)",
        )
        if (session != null) cmd += listOf("--resume", session)
        val pb = ProcessBuilder(cmd).directory(ws).redirectOutput(stream).redirectError(File(dir, "turn-$n.stderr"))
        pb.environment().putAll(env)
        pb.redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        val p = pb.start()
        if (!p.waitFor(TURN_TIMEOUT_MINUTES, TimeUnit.MINUTES)) { p.destroyForcibly(); return Turn(stream, session, "", TIMEOUT_ERROR, null, emptyList(), 0) }

        var result: Json.Obj? = null
        // A turn can end in more than one reply, when a background command that the agent started finishes
        // after its answer. The message of the turn joins all of them.
        val replies = ArrayList<String>()
        var sessionId: String? = null
        val tools = ArrayList<Pair<String, Json>>()
        val messageIds = HashSet<String>()
        stream.readLines().filter { it.isNotBlank() }.forEach { line ->
            val o = runCatching { Json.parse(line) as? Json.Obj }.getOrNull() ?: return@forEach
            sessionId = (o["session_id"] as? Json.Str)?.value ?: sessionId
            when ((o["type"] as? Json.Str)?.value) {
                "assistant" -> ((o["message"] as? Json.Obj)?.also { m -> (m["id"] as? Json.Str)?.value?.let(messageIds::add) }?.get("content") as? Json.Arr)?.items?.forEach { c ->
                    val block = c as? Json.Obj ?: return@forEach
                    if ((block["type"] as? Json.Str)?.value == "tool_use") {
                        tools += ((block["name"] as? Json.Str)?.value ?: "?") to (block["input"] ?: Json.Null)
                    }
                }
                "result" -> { result = o; (o["result"] as? Json.Str)?.value?.let(replies::add) }
            }
        }
        val message = replies.joinToString("\n\n")
        val error = when {
            result == null -> "no result (exit ${p.exitValue()})"
            (result["is_error"] as? Json.Bool)?.value == true -> (result["subtype"] as? Json.Str)?.value ?: "error"
            else -> null
        }
        return Turn(stream, sessionId, message, error, result, tools, messageIds.size)
    }

    // endregion

    // region Run record

    private fun report(spec: Spec, turns: List<Turn>, verdict: Grade.Verdict, toolLog: File): Json.Obj {
        fun num(o: Json.Obj?, vararg path: String): Double {
            var cur: Json? = o
            for (k in path) cur = (cur as? Json.Obj)?.get(k)
            return when (cur) { is Json.Num -> cur.value.toDouble(); is Json.Real -> cur.value; else -> 0.0 }
        }
        // `modelUsage` covers the whole turn and every model it used. `usage` covers only the last segment of a turn
        // that starts with a slash command, and the per-call output counts of the stream are partial.
        val modelKeys = mapOf(
            "input_tokens" to "inputTokens", "cache_creation_input_tokens" to "cacheCreationInputTokens",
            "cache_read_input_tokens" to "cacheReadInputTokens", "output_tokens" to "outputTokens", "thinking_tokens" to "thinkingTokens",
        )
        fun usage(t: Turn, key: String): Double =
            ((t.result?.get("modelUsage") as? Json.Obj)?.entries.orEmpty()).sumOf { (_, m) -> num(m as? Json.Obj, modelKeys.getValue(key)) }
        val usageKeys = listOf("input_tokens", "cache_creation_input_tokens", "cache_read_input_tokens", "output_tokens")
        val perTurn = turns.map { t ->
            Json.Obj(
                usageKeys.map { it to real(usage(t, it)) } + listOf(
                    "thinking_tokens" to real(usage(t, "thinking_tokens")),
                    "api_calls" to Json.Num(t.apiCalls.toLong()),
                    "num_turns" to real(num(t.result, "num_turns")),
                    "duration_ms" to real(num(t.result, "duration_ms")),
                    "duration_api_ms" to real(num(t.result, "duration_api_ms")),
                    "cost_usd" to real(Prices.ofTurn(t.result).first),
                    "cost_basis" to Json.Str(Prices.ofTurn(t.result).second),
                    "tool_calls" to Json.Num(t.toolUses.size.toLong()),
                    "error" to (t.error?.let(Json::Str) ?: Json.Null),
                ),
            )
        }
        fun total(key: String) = real(turns.sumOf { t ->
            when (key) {
                "num_turns", "duration_ms", "duration_api_ms" -> num(t.result, key)
                "cost_usd" -> Prices.ofTurn(t.result).first
                "api_calls" -> t.apiCalls.toDouble()
                else -> usage(t, key)
            }
        })
        val tools = turns.flatMap { it.toolUses }
        val reads = tools.filter { it.first == "Read" }.mapNotNull { ((it.second as? Json.Obj)?.get("file_path") as? Json.Str)?.value }
        val calls = toolLog.takeIf { it.isFile }?.readLines()?.mapNotNull { runCatching { Json.parse(it) }.getOrNull() }.orEmpty()
        return Json.Obj(listOf(
            "task" to Json.Str(spec.task.id),
            "class" to Json.Str(spec.task.taskClass),
            "variant" to Json.Str(spec.variant),
            "model" to Json.Str(spec.model),
            "client" to Json.Str(if (realTools == null) "stand-in" else "real"),
            "run" to Json.Num(spec.index.toLong()),
            "outcome" to Json.Str(verdict.outcome.label),
            "skill" to Json.Str(skillMode.label),
            "skillUsed" to Json.Bool(skillMode == SkillMode.INVOKE || tools.any { it.first == "Skill" }),
            "matched" to (verdict.matched?.let(Json::Str) ?: Json.Null),
            "notes" to Json.Arr(verdict.notes.map(Json::Str)),
            "total" to Json.Obj((usageKeys + listOf("thinking_tokens", "api_calls", "num_turns", "duration_ms", "duration_api_ms", "cost_usd")).map { it to total(it) } +
                listOf("tool_calls" to Json.Num(tools.size.toLong()),
                    "cost_basis" to Json.Str(Prices.basis(turns.map { Prices.ofTurn(it.result).second })))),
            "turns" to Json.Arr(perTurn),
            "tools" to Json.Obj(tools.groupingBy { it.first }.eachCount().map { (k, v) -> k to Json.Num(v.toLong()) }),
            "read" to Json.Arr(reads.map(Json::Str)),
            "clientCalls" to Json.Arr(calls),
        ))
    }

    private fun real(d: Double): Json = if (d == Math.floor(d) && !d.isInfinite()) Json.Num(d.toLong()) else Json.Real(d)

    // endregion

    companion object {
        /**
         * The skill that `--skill invoke` starts a run with. Every workspace is a Gradle build, and the Gradle skill
         * sends the agent to the base skill.
         */
        const val GRADLE_SKILL = "xdl-gradle-lang:xdl-gradle-authoring"

        /**
         * The text of an API error that a pause can outlast: a rate limit or an overload, which the API also reports as
         * HTTP 429 and 529. It is the pattern of `agents/skills/evals-harness/run_evals.py`.
         */
        val RATE_LIMITED = Regex("""rate.?limit|temporarily limiting|overloaded|\b429\b|\b529\b""", RegexOption.IGNORE_CASE)

        /** How many times a run is made in all when each one ends on [RATE_LIMITED]. */
        const val RATE_LIMIT_ATTEMPTS = 4

        /** The pause before the second try, doubled before each later one. */
        const val RATE_LIMIT_PAUSE_MILLIS = 60_000L

        /** How long a turn may run before it is stopped and ends with [TIMEOUT_ERROR]. */
        private const val TURN_TIMEOUT_MINUTES = 30L

        /** The [Turn.error] of a turn stopped after [TURN_TIMEOUT_MINUTES]. */
        private const val TIMEOUT_ERROR = "timeout"

        // region Files of a run directory

        const val WORKSPACE_DIR = "ws"
        const val AFTER_FIRST_TURN_DIR = "after-turn-1"
        const val TOOL_LOG = "tools.jsonl"
        const val MIDTASK_FILE = "midtask.yaml"
        const val RUN_RECORD = "run.json"

        /** The name of the stream of turn [n], counted from 1. */
        fun turnStream(n: Int): String = "turn-$n.jsonl"

        /** The names that [turnStream] gives, with the number of the turn as the group. */
        val TURN_STREAM = Regex("turn-(\\d+)\\.jsonl")

        // endregion
    }
}
