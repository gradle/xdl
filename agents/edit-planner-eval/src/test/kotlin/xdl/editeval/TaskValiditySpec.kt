package xdl.editeval

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.io.File

/**
 * The soundness of every task, checked before any agent runs it. Its start, its expected results and its wrong
 * results evaluate as the task says, and [Grader.sameMeaning] finds each wrong result different from every expected
 * result. The eval would grade agents against the broken answer of a task that fails here.
 */
class TaskValiditySpec : FunSpec({
    val evalDir = File(System.getProperty("evalDir") ?: error("run through Gradle: evalDir is not set"))
    val workspaces = File(evalDir, "workspaces").listFiles { f -> f.isDirectory }!!.associate { it.name to Workspace.load(it) }

    context("workspaces evaluate clean") {
        // TODO: Admit, in a workspace, the errors of the documents that a task on it lists in `startErrors`. Today
        // this check admits no error, so the workspace of a task that starts with errors on purpose fails it. Only
        // the `midTask` and `beforeReply` changes of a task can give its `startErrors` their errors.
        workspaces.forEach { (name, ws) ->
            test(name) {
                val result = TierOneBuild.evaluate(ws)
                // The models go to `build/dumps/`, for a task author to read.
                result.documents.forEach { (path, doc) ->
                    File(evalDir, "build/dumps/$name/$path.txt").apply { parentFile.mkdirs() }
                        .writeText((doc.dump ?: "") + doc.warnings.joinToString("") { "warning: $it\n" })
                }
                result.errors.shouldBeEmpty()
                withClue("every project has a model") { result.documents.values.forEach { it.dump shouldNotBe null } }
            }
        }
    }

    val taskFiles = File(evalDir, "tasks").listFiles { f -> f.name.endsWith(".yaml") }!!.sortedBy { it.name }
    test("there are tasks") { taskFiles.shouldNotBeEmpty() }

    taskFiles.forEach { file ->
        val task = EvalTask.load(file)
        context("${task.id} ${task.title}") {
            val original = workspaces[task.workspace] ?: error("${task.id}: no workspace '${task.workspace}'")
            // The checks below read the build that the results of the task are graded against (`EvalTask.graded`).
            val start = with(EvalTask) { task.graded(original) } ?: error("${task.id}: midTask or beforeReply does not apply to the workspace")

            test("${task.id} is well formed") {
                file.nameWithoutExtension shouldBe task.id
                (task.taskClass in EvalTask.CLASSES) shouldBe true
                task.prompt.isNotBlank() shouldBe true
                when (task.outcome) {
                    EvalTask.Outcome.EDIT -> withClue("an edit task names its result") { task.expected shouldNotBe null }
                    // An ask task may have no expected result (`EvalTask.declinedByUser`).
                    EvalTask.Outcome.ASK -> {
                        withClue("an ask task scripts the user's reply") { task.replies.shouldNotBeEmpty() }
                        withClue("an ask task names what the agent must say") { task.mustMention.shouldNotBeEmpty() }
                    }
                    EvalTask.Outcome.DECLINE, EvalTask.Outcome.ANSWER ->
                        withClue("a ${task.outcome} task leaves the files as they are") { task.expected shouldBe null }
                }
                (task.expected.orEmpty().keys + task.alternatives.flatMap { it.keys } + task.wrong.flatMap { it.files.keys })
                    .filter { it !in start.files }
                    .forEach { path -> withClue("$path is new; only build files may be created") { path.endsWith(".xdl") shouldBe true } }
            }

            test("${task.id} starts as the task says") {
                val result = TierOneBuild.evaluate(start)
                result.registryErrors.shouldBeEmpty()
                result.documents.forEach { (path, doc) ->
                    withClue("$path: ${doc.errors}") { doc.errors.isNotEmpty() shouldBe (path in task.startErrors) }
                }
            }

            val results = listOfNotNull(task.expected) + task.alternatives
            results.forEachIndexed { i, files ->
                val label = if (i == 0) "expected" else "alternative $i"
                test("${task.id} $label evaluates clean and changes the build") {
                    val after = start.with(files)
                    val result = TierOneBuild.evaluate(after)
                    // The models go to `build/dumps/tasks/`, for an author or a reviewer of the task to read.
                    result.documents.forEach { (path, doc) ->
                        File(evalDir, "build/dumps/tasks/${task.id}/${if (i == 0) "" else "alt$i/"}$path.txt").apply { parentFile.mkdirs() }
                            .writeText(doc.dump ?: "")
                    }
                    result.errors.shouldBeEmpty()
                    task.mustContain.forEach { (path, texts) ->
                        texts.forEach { text -> withClue("$path must contain '$text'") { after.files[path].orEmpty().contains(text) shouldBe true } }
                    }
                    withClue("$label changes no file") { files.any { (path, text) -> start.files[path] != text } shouldBe true }
                    if (!task.perturb.isEmpty()) TierOneBuild.evaluate(Grader.perturbed(after, task.perturb)).errors.shouldBeEmpty()
                }
            }

            task.wrong.forEachIndexed { i, wrong ->
                test("${task.id} wrong ${i + 1} is valid and graded wrong: ${wrong.why}") {
                    val after = start.with(wrong.files)
                    withClue("a listed wrong result must validate, or validate alone would catch it") {
                        TierOneBuild.evaluate(after).errors.shouldBeEmpty()
                    }
                    results.forEach { files -> Grader.sameMeaning(start.with(files), after, task.perturb) shouldBe false }
                }
            }
        }
    }
})
