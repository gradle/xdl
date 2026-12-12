package xdl.skills

import java.io.File

/**
 * The locations of the galleries of the skills under `agents/skills/` and of the tree-sitter examples, from the
 * `repoRoot` system property. The galleries are files of the checkout, which no project dependency reaches.
 *
 * Deliberate: the roots of [all] are derived from the tree, not listed, so that a new skill is covered with no change
 * here. Each skill gives the directories of [galleryDirs]. The enumeration guard of `GalleryValiditySpec` fails on an
 * XDL file under [skillsRoot] that no root of [all] holds.
 */
object Galleries {
    private val repoRoot: File =
        File(System.getProperty("repoRoot") ?: error("repoRoot system property not set by the build"))

    /** The root of the skills' plugin marketplace. */
    val skillsRoot: File = repoRoot.resolve("agents/skills")

    /** The directories of a skill that hold XDL files, its gallery and its eval fixtures. */
    private val galleryDirs = listOf("reference/examples", "evals/files")

    private val extensions = setOf("xdls", "xdl")

    val language: File = skillsRoot.resolve("xdl-lang/skills/xdl-authoring/reference/examples")

    val xdlsExamples: File = repoRoot.resolve("tree-sitter/tree-sitter-xdls/examples")
    val xdlExamples: File = repoRoot.resolve("tree-sitter/tree-sitter-xdl/examples")

    /** The gallery and fixture roots that exist, in an order that does not change from run to run. */
    val all: List<File> =
        (skillsRoot.listFiles() ?: emptyArray()).sortedBy { it.name }
            .flatMap { plugin -> (plugin.resolve("skills").listFiles() ?: emptyArray()).sortedBy { it.name }.toList() }
            .flatMap { skill -> galleryDirs.map(skill::resolve) }
            .filter { it.isDirectory }

    fun files(dir: File, ext: String): List<File> =
        dir.walkTopDown().filter { it.isFile && it.extension == ext }.sortedBy { it.path }.toList()

    /** The sweep of the enumeration guard, which compares it with the XDL files of [all]. */
    fun allSkillFiles(): List<File> =
        skillsRoot.walkTopDown().filter { it.isFile && it.extension in extensions }.sortedBy { it.path }.toList()

    /**
     * The label of [file] in a test.
     *
     * Deliberate: it is the path under [skillsRoot], not the file name. Two roots of [all] can hold files of one name.
     */
    fun label(file: File): String = file.relativeTo(skillsRoot).path
}
