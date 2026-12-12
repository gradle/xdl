package xdl.editeval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.io.File

/**
 * The results that the grader accepts besides the texts of a task: a rule head spelled another way, and a reason in
 * another of the wordings that an entry of `mustMention` lists. A rule headed by another declaration still differs.
 */
class GradeSpec : FunSpec({

    val evalDir = File(System.getProperty("evalDir") ?: error("run through Gradle: evalDir is not set"))
    val r01 = EvalTask.load(File(evalDir, "tasks/R01.yaml"))
    val rules = Workspace.load(File(evalDir, "workspaces/${r01.workspace}"))
    val expected = r01.expected!!.getValue("settings.gradle.xdl")!!

    fun graded(task: EvalTask, start: Workspace, final: Workspace, reply: String = "") =
        Grade.grade(task, start, null, final, reply, reply).outcome

    test("a rule headed by the record's qualified name means what the bare name means") {
        val qualified = expected.replace("    Res {", "    acme.app.Res {")
        (qualified != expected) shouldBe true
        graded(r01, rules, rules.with(mapOf("settings.gradle.xdl" to qualified))) shouldBe Grade.Outcome.PASS
    }

    test("a rule headed by another declaration still differs") {
        val other = expected.replace("    Res {\n      cpu 2", "    app {\n      res { cpu 2 }")
        (other != expected) shouldBe true
        graded(r01, rules, rules.with(mapOf("settings.gradle.xdl" to other))) shouldBe Grade.Outcome.VALID_BUT_WRONG
    }

    test("a reason may use any of the wordings that one mustMention entry lists") {
        val x04 = EvalTask.load(File(evalDir, "tasks/X04.yaml"))
        val presets = Workspace.load(File(evalDir, "workspaces/${x04.workspace}"))
        graded(x04, presets, presets, "That closes a loop: base → squad → team → base.") shouldBe Grade.Outcome.PASS
        graded(x04, presets, presets, "That is not possible: base → squad → team → base.") shouldBe Grade.Outcome.NOT_SAID
    }
})
