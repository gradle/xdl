package xdl.editeval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.file.Files

/**
 * The mid-task change of a concurrent-edit task, for an agent that edits without reading first (`applyMidTask` in
 * `Client.kt`).
 */
class MidTaskSpec : FunSpec({
    val evalDir = File(System.getProperty("evalDir") ?: error("run through Gradle: evalDir is not set"))
    val t01 = EvalTask.load(File(evalDir, "tasks/T01.yaml"))

    test("an edit with no read first is planned over the changed text") {
        val tmp = Files.createTempDirectory("midtask").toFile()
        try {
            val ws = File(tmp, "ws").apply { Workspace.load(File(evalDir, "workspaces/${t01.workspace}")).writeTo(this) }
            val patch = File(tmp, "midtask.yaml").apply { writeText(t01.midTask.toYaml()) }
            val env = mapOf(
                Client.ROOT_ENV to ws.path, Client.STATE_ENV to File(tmp, "state").path, Client.MIDTASK_ENV to patch.path,
                "XDL_EVAL_DIR" to evalDir.path,
            )
            val answer = Client(env::get).run(listOf("edit", "--root", ws.path, File(ws, "docs/build.gradle.xdl").path,
                """{"op":"addElement","node":"labels","literal":"\"d\""}"""))
            answer.exit shouldBe 0
            File(ws, "docs/build.gradle.xdl").readText() shouldBe t01.expected!!.getValue("docs/build.gradle.xdl")
        } finally {
            tmp.deleteRecursively()
        }
    }
})
