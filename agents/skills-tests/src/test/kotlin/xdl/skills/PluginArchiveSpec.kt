package xdl.skills

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.zip.ZipFile

/**
 * The content of the archive of the plugin `xdl-lang`, which `:xdl-lang` publishes, against the plugin directory under
 * [Galleries.skillsRoot] and the `LICENSE` of the repository. What the archive holds, and why, is at the task
 * `pluginArchive` in `agents/skills/build.gradle.kts`.
 */
class PluginArchiveSpec : FunSpec({
    val archive = File(System.getProperty("pluginArchive") ?: error("pluginArchive system property not set by the build"))
    val plugin = Galleries.skillsRoot.resolve("xdl-lang")
    val repoRoot = File(System.getProperty("repoRoot") ?: error("repoRoot system property not set by the build"))
    val license = repoRoot.resolve("LICENSE")
    val root = "xdl-lang/"

    val entries: List<String> = ZipFile(archive).use { zip -> zip.entries().asSequence().map { it.name }.toList() }
    val files = entries.filterNot { it.endsWith("/") }

    test("every entry is under xdl-lang/") {
        entries.filterNot { it.startsWith(root) }.shouldBeEmpty()
    }

    test("the archive holds the manifest, the skill and the hooks") {
        files shouldContainAll listOf(
            ".claude-plugin/plugin.json",
            "skills/xdl-authoring/SKILL.md",
            "hooks/hooks.json",
            "hooks/boot-lsp.sh",
            "hooks/lib-socket-path.sh",
            "hooks/teardown-lsp.sh",
        ).map { root + it }
    }

    test("no entry is under an evals directory") {
        entries.filter { "evals" in it.split('/') }.shouldBeEmpty()
    }

    test("the archive holds each file of the plugin but the evals of its skills, and the license") {
        val evals = Regex("skills/[^/]+/evals/.*")
        // `.DS_Store` is one of the default excludes of Gradle, which leave it out of the archive.
        val expected =plugin.walkTopDown().filter { it.isFile && it.name != ".DS_Store" }
            .map { it.relativeTo(plugin).invariantSeparatorsPath }
            .filterNot { evals.matches(it) }
            .plus("LICENSE")
            .map { root + it }
            .sorted().toList()
        files.sorted() shouldBe expected
    }

    test("the archived LICENSE has the bytes of the LICENSE of the repository") {
        val archived = ZipFile(archive).use { zip ->
            zip.getEntry("${root}LICENSE")?.let { zip.getInputStream(it).readBytes() }
        }
        withClue("${root}LICENSE") {
            archived shouldBe license.readBytes()
        }
    }

    test("each file is executable in the archive when it is executable in the repository") {
        // TODO: Compare the archived `LICENSE` with the `LICENSE` of the repository. Today the test reads the mode of
        // `agents/skills/xdl-lang/LICENSE`, which does not exist, and passes since neither side is executable.
        val mismatched = FileSystems.newFileSystem(archive.toPath(), mapOf("enablePosixFileAttributes" to "true")).use { zip ->
            files.filter { entry ->
                val inArchive = PosixFilePermission.OWNER_EXECUTE in Files.getPosixFilePermissions(zip.getPath(entry))
                inArchive != plugin.resolve(entry.removePrefix(root)).canExecute()
            }
        }
        withClue("files whose executable bit differs between the archive and the repository") {
            mismatched.shouldBeEmpty()
        }
    }
})
