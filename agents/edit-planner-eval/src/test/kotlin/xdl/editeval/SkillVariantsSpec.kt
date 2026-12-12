package xdl.editeval

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.Enabled
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import xdl.editeval.SkillVariants.DIRECT_EDIT
import xdl.editeval.SkillVariants.GRADLE_PLUGIN
import xdl.editeval.SkillVariants.STRUCTURED_EDIT
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

/**
 * The skills of each variant, as [SkillVariants.materialize] builds them from the shipped skills. A patch whose `from`
 * text moved fails here, before any run.
 */
class SkillVariantsSpec : FunSpec({
    val evalDir = File(System.getProperty("evalDir") ?: error("run through Gradle: evalDir is not set"))
    val gradleSkills = File(System.getProperty("gradleSkills") ?: "")
    val skills = mapOf(
        "xdl-lang/skills/xdl-authoring" to File(evalDir, "../skills"),
        "xdl-gradle-lang/skills/xdl-gradle-authoring" to gradleSkills,
    )

    // The directory of the Gradle skills is an input that the Gradle property `evalGradleSkills` names, with no
    // default.
    //
    // Deliberate: the spec also prints the reason of the skip to standard error. The test reports of the Gradle version
    // of this build leave out the reason that kotest gives for a skipped test.
    val noGradleSkills =
        "no directory of Gradle skills at '$gradleSkills'; the Gradle property evalGradleSkills names one"
            .takeUnless { gradleSkills.isDirectory }
    noGradleSkills?.let { System.err.println("SkillVariantsSpec skips its tests of the Gradle skills: $it") }

    SkillVariants.VARIANTS.forEach { variant ->
        test("the $variant skills materialize").config(
            enabledOrReasonIf = { noGradleSkills?.let { Enabled.disabled(it) } ?: Enabled.enabled },
        ) {
            val dir = Files.createTempDirectory(variant).toFile()
            try {
                SkillVariants.materialize(evalDir, gradleSkills, variant, dir)
                skills.forEach { (s, shipped) ->
                    val skill = File(dir, "$s/SKILL.md").readText()
                    File(dir, "$s/reference/planner.md").isFile shouldBe (variant != DIRECT_EDIT)
                    if (variant == DIRECT_EDIT) {
                        skill shouldNotContain "planner.md"
                        skill shouldNotContain "structured edit"
                        skill shouldNotContain "xdl-lsp-client edit"
                    } else {
                        skill shouldBe File(shipped, "$s/SKILL.md").readText()
                        skill shouldContain "xdl-lsp-client edit"
                    }
                }
                val evalsPath = "xdl-gradle-lang/skills/xdl-gradle-authoring/evals/evals.json"
                if (File(gradleSkills, evalsPath).isFile) {
                    val evals = File(dir, evalsPath).readText()
                    if (variant == DIRECT_EDIT) evals shouldNotContain "xdl-lsp-client edit"
                } else {
                    // Gradle skills with no `evals/`, as a distribution ships them; see `SkillVariants.materialize`.
                    File(dir, evalsPath).exists() shouldBe false
                }
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    test("a variant holds the entries of agents/skills but its build, and the Gradle skills").config(
        enabledOrReasonIf = { noGradleSkills?.let { Enabled.disabled(it) } ?: Enabled.enabled },
    ) {
        val dir = Files.createTempDirectory(STRUCTURED_EDIT).toFile()
        try {
            SkillVariants.materialize(evalDir, gradleSkills, STRUCTURED_EDIT, dir)
            val shipped = File(evalDir, "../skills").list().orEmpty()
                .filterNot { it == "build" || it == "build.gradle.kts" }
            dir.list().orEmpty().sorted() shouldBe (shipped + GRADLE_PLUGIN).sorted()
        } finally {
            dir.deleteRecursively()
        }
    }

    fun layoutWithPatchOfAbsentFile(optional: Boolean): Triple<File, File, File> {
        val root = Files.createTempDirectory("patch").toFile()
        val tempEvalDir = File(root, "edit-planner-eval")
        File(root, "skills/xdl-lang/SKILL.md").apply { parentFile.mkdirs() }.writeText("shipped")
        File(root, "gradle/$GRADLE_PLUGIN/SKILL.md").apply { parentFile.mkdirs() }.writeText("gradle")
        File(tempEvalDir, "skills/direct-edit/patches.yaml").apply { parentFile.mkdirs() }.writeText(
            "patches:\n" +
                "  - file: $GRADLE_PLUGIN/evals/evals.json\n" +
                (if (optional) "    optional: true\n" else "") +
                "    from: \"a\"\n" +
                "    to: \"b\"\n" +
                "delete: []\n",
        )
        return Triple(root, tempEvalDir, File(root, "gradle"))
    }

    test("an optional patch of a file that the skills do not hold is skipped") {
        val (root, tempEvalDir, tempGradleSkills) = layoutWithPatchOfAbsentFile(optional = true)
        try {
            val into = File(root, "variant")
            SkillVariants.materialize(tempEvalDir, tempGradleSkills, DIRECT_EDIT, into)
            File(into, "$GRADLE_PLUGIN/evals/evals.json").exists() shouldBe false
            File(into, "$GRADLE_PLUGIN/SKILL.md").readText() shouldBe "gradle"
        } finally {
            root.deleteRecursively()
        }
    }

    test("a patch that is not optional of a file that the skills do not hold fails") {
        val (root, tempEvalDir, tempGradleSkills) = layoutWithPatchOfAbsentFile(optional = false)
        try {
            shouldThrow<FileNotFoundException> {
                SkillVariants.materialize(tempEvalDir, tempGradleSkills, DIRECT_EDIT, File(root, "variant"))
            }
        } finally {
            root.deleteRecursively()
        }
    }
})
