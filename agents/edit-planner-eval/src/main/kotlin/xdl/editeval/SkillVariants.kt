package xdl.editeval

import org.yaml.snakeyaml.Yaml
import java.io.File

/**
 * The skill variants of a run (`docs/specs/edit-planner-eval.md` §3). [STRUCTURED_EDIT] is the shipped skills, the
 * plugins `xdl-lang` of `agents/skills/` and [GRADLE_PLUGIN] of a directory of Gradle skills. They make a change to an
 * existing `.xdl` as a structured edit. [DIRECT_EDIT] is the same skills without that text, so that the agent edits the
 * file directly. [materialize] builds it from the patch file
 * `agents/edit-planner-eval/skills/direct-edit/patches.yaml`, which a maintainer writes by hand.
 */
object SkillVariants {

    const val DIRECT_EDIT = "direct-edit"
    const val STRUCTURED_EDIT = "structured-edit"

    /** The variants that [materialize] accepts. */
    val VARIANTS = listOf(DIRECT_EDIT, STRUCTURED_EDIT)

    /**
     * The plugin of the Gradle skills, by the name of its directory in a directory of Gradle skills and in the output
     * of [materialize].
     */
    const val GRADLE_PLUGIN = "xdl-gradle-lang"

    /**
     * The entries of `agents/skills/` that are the build script and the build directory of the project `:xdl-lang`,
     * whose directory it is. [materialize] leaves them out, so that a variant holds the skills and no file of their
     * build.
     */
    private val BUILD_ENTRIES = setOf("build", "build.gradle.kts")

    /**
     * Writes the skills of [variant] into [into]. They are the shipped skills, with [GRADLE_PLUGIN] from
     * [gradleSkills], and with the replacements and the deletions of the patch file for [DIRECT_EDIT].
     *
     * It skips a replacement with `optional: true` when the skills hold no file at its `file`. [gradleSkills] can be
     * the `tools/skills` of a Gradle distribution, which ships its skills without the `evals/` of each skill. A
     * replacement whose file exists applies as any other.
     *
     * Deliberate: it fails on a replacement that does not apply, and does not skip it. A run would otherwise use
     * another variant than the variant it names.
     *
     * @throws IllegalArgumentException when [variant] is not one of [VARIANTS].
     * @throws NoSuchFileException when:
     *   - [evalDir] has no sibling directory `skills`;
     *   - [gradleSkills] holds no directory [GRADLE_PLUGIN].
     * @throws IllegalStateException when:
     *   - the `from` of a replacement does not occur exactly once in its file;
     *   - a file to delete is not in the shipped skills.
     * @throws java.io.FileNotFoundException when the skills hold no file at the `file` of a replacement that is not
     *   optional.
     */
    fun materialize(evalDir: File, gradleSkills: File, variant: String, into: File) {
        require(variant in VARIANTS) { "no skill variant $variant; the variants are ${VARIANTS.joinToString()}" }
        val shipped = File(evalDir, "../skills")
        val entries = shipped.listFiles()
            ?: throw NoSuchFileException(shipped, reason = "no directory of the shipped skills")
        entries.filterNot { it.name in BUILD_ENTRIES }
            .forEach { it.copyRecursively(File(into, it.name), overwrite = true) }
        File(gradleSkills, GRADLE_PLUGIN).copyRecursively(File(into, GRADLE_PLUGIN), overwrite = true)
        if (variant == STRUCTURED_EDIT) return
        val patches = Yaml().load<Map<String, List<Any>>>(File(evalDir, "skills/direct-edit/patches.yaml").readText())
        patches.getValue("patches").forEach { entry ->
            // Each entry of `patches` in the patch file is a map of the strings `file`, `from` and `to`, and of the
            // Boolean `optional` where the entry has it.
            @Suppress("UNCHECKED_CAST")
            val p = entry as Map<String, Any>
            val file = File(into, p.getValue("file") as String)
            if (p["optional"] == true && !file.exists()) return@forEach
            val text = file.readText()
            val from = p.getValue("from") as String
            val count = text.split(from).size - 1
            check(count == 1) { "$variant: '${from.lineSequence().first()}' occurs $count times in ${p["file"]}" }
            file.writeText(text.replace(from, p.getValue("to") as String))
        }
        patches.getValue("delete").forEach { path ->
            val file = File(into, path as String)
            check(file.delete()) { "$variant: $path is not in the shipped skills" }
        }
    }
}
