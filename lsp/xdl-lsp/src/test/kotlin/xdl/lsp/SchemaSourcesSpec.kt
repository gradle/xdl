package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import xdl.lsp.internal.SchemaSources
import xdl.lsp.support.availableOrOnCi
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText

/**
 * The scan of a workspace folder for schemas ([SchemaSources]), through git in a work tree and by a walk of the
 * folder otherwise, and the read-only test of a schema file. A test that runs `git` is disabled where `git` is
 * missing, except on CI (`availableOrOnCi`), so that the suite passes for a contributor who has no `git`. One test
 * also requires a version of `git`, on CI too (`gitRefusesBareRepositories`).
 */
class SchemaSourcesSpec : FunSpec({

    val gitAvailable = isGitAvailable()

    test("gitCommand hardens against repo-config code execution before -C/subcommand") {
        // See `SchemaSources.gitCommand`.
        val cmd = SchemaSources.gitCommand(
            "/some/root", "ls-files", "-co", "--exclude-standard", "*.xdls",
        )

        cmd shouldContain "-c"
        cmd shouldContain "core.fsmonitor="
        cmd shouldContain "core.hooksPath=/dev/null"
        cmd shouldContain "--no-optional-locks"

        val dashCAt = cmd.indexOf("-C")
        val subcommandAt = cmd.indexOf("ls-files")
        cmd.indexOf("core.fsmonitor=") shouldBeLessThan dashCAt
        cmd.indexOf("core.hooksPath=/dev/null") shouldBeLessThan dashCAt
        cmd.indexOf("--no-optional-locks") shouldBeLessThan dashCAt
        dashCAt shouldBeLessThan subcommandAt

        // The other arguments: `core.quotepath=off`, the root after `-C`, and the arguments given.
        cmd shouldContain "core.quotepath=off"
        cmd shouldContain "/some/root"
        cmd shouldContain "*.xdls"
    }

    test("gitCommand refuses an embedded bare repository before -C") {
        // See `SchemaSources.gitCommand`.
        val cmd = SchemaSources.gitCommand("/some/root", "ls-files")

        cmd shouldContain "safe.bareRepository=explicit"
        cmd.indexOf("safe.bareRepository=explicit") shouldBeLessThan cmd.indexOf("-C")
    }

    test("the environment of git stops the lazy fetch and allows no transport") {
        SchemaSources.GIT_ENVIRONMENT shouldBe mapOf("GIT_NO_LAZY_FETCH" to "1", "GIT_ALLOW_PROTOCOL" to ":")
    }

    test("discovery fetches nothing from the promisor remote of a work tree").config(
        enabled = availableOrOnCi(gitAvailable),
    ) {
        // A promisor remote with a local path, whose fetch would run the `uploadpack` command of the repository (see
        // `gitCommand` in `SchemaSources.kt`). The test asserts that neither `discover` nor `discoverable` ran it.
        withTempDir { tmp ->
            val repo = Files.createDirectories(tmp.resolve("repo"))
            val marker = tmp.resolve("ran")
            lazyFetchingRepository(repo, marker, tmp.resolve("no-such-remote").toString())

            SchemaSources.discover(repo) shouldContainExactly listOf(repo.resolve("kept/a.xdls"))
            SchemaSources.discoverable(repo, listOf(repo.resolve("kept/a.xdls")))

            Files.exists(marker) shouldBe false
        }
    }

    test("discovery fetches nothing when the repository allows the transport of its promisor remote").config(
        enabled = availableOrOnCi(gitAvailable),
    ) {
        // A promisor remote with an `ext::` URL, whose command would create the marker, in a repository whose
        // configuration allows the `ext` and `file` transports (see `GIT_ENVIRONMENT` in `SchemaSources.kt`).
        withTempDir { tmp ->
            val repo = Files.createDirectories(tmp.resolve("repo"))
            val marker = tmp.resolve("ran")
            lazyFetchingRepository(repo, marker, "ext::sh -c touch% '$marker'")
            sh(repo, "git", "config", "protocol.ext.allow", "always")
            sh(repo, "git", "config", "protocol.file.allow", "always")

            SchemaSources.discover(repo) shouldContainExactly listOf(repo.resolve("kept/a.xdls"))

            Files.exists(marker) shouldBe false
        }
    }

    test("the guards refuse every transport to a git that fetches a missing object").config(
        enabled = availableOrOnCi(gitAvailable),
    ) {
        // Each repository allows the transport of its promisor remote, whose fetch would create the marker (see
        // `gitCommand` in `SchemaSources.kt`). The `core.gitProxy` is the command of the `git://` remote. The
        // environment without `GIT_NO_LAZY_FETCH` stands for a git older than 2.44 (see `GIT_ENVIRONMENT`).
        val remotes: Map<String, (Path, Path) -> String> = mapOf(
            "file" to { tmp, _ -> tmp.resolve("no-such-remote").toString() },
            "ext" to { _, marker -> "ext::sh -c touch% '$marker'" },
            "git" to { _, _ -> "git://127.0.0.1:1/none" },
        )
        for ((transport, remoteUrl) in remotes) {
            withClue(transport) {
                withTempDir { tmp ->
                    val repo = Files.createDirectories(tmp.resolve("repo"))
                    val marker = tmp.resolve("ran")
                    lazyFetchingRepository(repo, marker, remoteUrl(tmp, marker))
                    val proxy = tmp.resolve("proxy.sh").apply { writeText("#!/bin/sh\ntouch '$marker'\n") }
                    proxy.toFile().setExecutable(true)
                    sh(repo, "git", "config", "core.gitProxy", proxy.toString())
                    sh(repo, "git", "config", "protocol.$transport.allow", "always")

                    val proc = ProcessBuilder(SchemaSources.gitCommand(repo.toString(), "ls-files", "-co", "*.xdls"))
                        .redirectErrorStream(true)
                        .apply {
                            environment().keys.removeIf { it.startsWith("GIT_") }
                            environment().putAll(SchemaSources.GIT_ENVIRONMENT - "GIT_NO_LAZY_FETCH")
                        }
                        .start()
                    proc.inputStream.readAllBytes()
                    proc.waitFor(15, TimeUnit.SECONDS) shouldBe true

                    Files.exists(marker) shouldBe false
                }
            }
        }
    }

    test("discovery runs no command of a git directory that a work tree holds as plain files").config(
        enabled = availableOrOnCi(gitAvailable),
    ) {
        // The test asserts only that no scan ran the `uploadpack` command of `embedded`. What `gitToplevel` and
        // `discover` give depends on the version of git (see `gitCommand` in `SchemaSources.kt`), and the next test
        // asserts it.
        withTempDir { tmp ->
            val marker = tmp.resolve("ran")
            val embedded = embeddedGitDirectory(tmp, marker)

            SchemaSources.gitToplevel(embedded)
            SchemaSources.discover(embedded)

            Files.exists(marker) shouldBe false
        }
    }

    test("discovery reads no git directory that a work tree holds as plain files").config(
        enabled = gitRefusesBareRepositories(),
    ) {
        withTempDir { tmp ->
            val embedded = embeddedGitDirectory(tmp, tmp.resolve("ran"))

            SchemaSources.gitToplevel(embedded) shouldBe null
            SchemaSources.discover(embedded) shouldContainExactly listOf(embedded.resolve("s.xdls"))
        }
    }

    test("git-aware discovery honors .gitignore (excludes ignored files via -co --exclude-standard)").config(
        enabled = availableOrOnCi(gitAvailable),
    ) {
        withTempDir { tmp ->
            sh(tmp, "git", "init", "--quiet")
            sh(tmp, "git", "config", "user.email", "test@example.com")
            sh(tmp, "git", "config", "user.name", "test")
            tmp.resolve("tracked.xdls").writeText("root T { t {} }")
            tmp.resolve("ignored.xdls").writeText("root I { i {} }")
            tmp.resolve("untracked.xdls").writeText("root U { u {} }")
            tmp.resolve(".gitignore").writeText("ignored.xdls\n")
            sh(tmp, "git", "add", ".gitignore", "tracked.xdls")

            // The tracked file and the untracked one, and not the ignored one.
            SchemaSources.discover(tmp) shouldContainExactlyInAnyOrder listOf(
                tmp.resolve("tracked.xdls"),
                tmp.resolve("untracked.xdls"),
            )
        }
    }

    test("git-aware discovery honors nested .gitignore patterns").config(enabled = availableOrOnCi(gitAvailable)) {
        withTempDir { tmp ->
            sh(tmp, "git", "init", "--quiet")
            sh(tmp, "git", "config", "user.email", "test@example.com")
            sh(tmp, "git", "config", "user.name", "test")
            Files.createDirectories(tmp.resolve("build"))
            tmp.resolve("a.xdls").writeText("root A { a {} }")
            tmp.resolve("build/generated.xdls").writeText("root G { g {} }")
            tmp.resolve(".gitignore").writeText("build/\n")
            sh(tmp, "git", "add", ".gitignore", "a.xdls")

            SchemaSources.discover(tmp) shouldContainExactly listOf(tmp.resolve("a.xdls"))
        }
    }

    test("non-git directory falls back to filesystem walk and skips build/") {
        withTempDir { tmp ->
            tmp.resolve("a.xdls").writeText("root A { a {} }")
            Files.createDirectories(tmp.resolve("build"))
            tmp.resolve("build/skipped.xdls").writeText("root S { s {} }")
            Files.createDirectories(tmp.resolve("nested"))
            tmp.resolve("nested/b.xdls").writeText("root B { b {} }")

            // The walk skips a `build` directory (`Glob.EXCLUDED_DIR_NAMES`), and not `nested`.
            SchemaSources.discover(tmp) shouldContainExactlyInAnyOrder listOf(
                tmp.resolve("a.xdls"),
                tmp.resolve("nested/b.xdls"),
            )
        }
    }

    test("filesystem-walk discovery drops generated schema copies under META-INF/xdl (outputDir outside build/)") {
        withTempDir { tmp ->
            Files.createDirectories(tmp.resolve("src/main/xdl"))
            tmp.resolve("src/main/xdl/lib.xdls").writeText("root L { l {} }")
            // A packed copy in an output directory not named `build`, which only the rule of `META-INF/xdl` skips
            // (see `isPackagedCopy` in `SchemaSources.kt`).
            Files.createDirectories(tmp.resolve("generated/resources/META-INF/xdl"))
            tmp.resolve("generated/resources/META-INF/xdl/lib.xdls").writeText("root L { l {} }")

            SchemaSources.discover(tmp) shouldContainExactly listOf(tmp.resolve("src/main/xdl/lib.xdls"))
        }
    }

    test("git-aware discovery drops generated schema copies under META-INF/xdl even when not gitignored").config(
        enabled = availableOrOnCi(gitAvailable),
    ) {
        withTempDir { tmp ->
            sh(tmp, "git", "init", "--quiet")
            sh(tmp, "git", "config", "user.email", "test@example.com")
            sh(tmp, "git", "config", "user.name", "test")
            Files.createDirectories(tmp.resolve("src/main/xdl"))
            tmp.resolve("src/main/xdl/lib.xdls").writeText("root L { l {} }")
            // A packed copy that git tracks, which `git ls-files` lists.
            Files.createDirectories(tmp.resolve("generated/META-INF/xdl"))
            tmp.resolve("generated/META-INF/xdl/lib.xdls").writeText("root L { l {} }")
            sh(tmp, "git", "add", "src/main/xdl/lib.xdls", "generated/META-INF/xdl/lib.xdls")

            SchemaSources.discover(tmp) shouldContainExactly listOf(tmp.resolve("src/main/xdl/lib.xdls"))
        }
    }

    test("non-existent directory yields an empty list") {
        val missing = Files.createTempDirectory("schema-sources-missing").also {
            Files.deleteIfExists(it)
        }
        SchemaSources.discover(missing) shouldContainExactly emptyList()
    }

    test("isReadOnly is false for a writable schema file") {
        withTempDir { tmp ->
            val f = tmp.resolve("editable.xdls")
            f.writeText("root A { a {} }")
            SchemaSources.isReadOnly(f) shouldBe false
        }
    }

    test("isReadOnly is true for a read-only schema file on disk").config(enabled = canDetectReadOnly()) {
        withTempDir { tmp ->
            val f = tmp.resolve("library.xdls")
            f.writeText("root L { l {} }")
            f.toFile().setWritable(false)
            try {
                SchemaSources.isReadOnly(f) shouldBe true
            } finally {
                f.toFile().setWritable(true)  // so that `withTempDir` can delete it on every platform
            }
        }
    }

    test("isReadOnly is false for a non-existent path") {
        withTempDir { tmp ->
            SchemaSources.isReadOnly(tmp.resolve("nope.xdls")) shouldBe false
        }
    }

    test("gitToplevel returns the work-tree root for a directory inside a repo").config(enabled = availableOrOnCi(gitAvailable)) {
        withTempDir { tmp ->
            sh(tmp, "git", "init", "--quiet")
            Files.createDirectories(tmp.resolve("nested/inner"))
            SchemaSources.gitToplevel(tmp.resolve("nested/inner"))?.toRealPath() shouldBe tmp.toRealPath()
        }
    }

    test("gitToplevel returns null outside a git work tree") {
        withTempDir { tmp ->
            SchemaSources.gitToplevel(tmp) shouldBe null
        }
    }

    test("git discovery keeps a non-ASCII schema name").config(enabled = availableOrOnCi(gitAvailable)) {
        // A name that git escapes by default (see `gitCommand` in `SchemaSources.kt`, on `core.quotepath=off`).
        withTempDir { tmp ->
            sh(tmp, "git", "init", "--quiet")
            sh(tmp, "git", "config", "user.email", "test@example.com")
            sh(tmp, "git", "config", "user.name", "test")
            Files.createDirectories(tmp.resolve("schemas"))
            val nonAscii = tmp.resolve("schemas/héllo.xdls")
            val created = runCatching { nonAscii.writeText("root H { h {} }") }
            if (created.isFailure) return@withTempDir // a file system that rejects the name

            SchemaSources.discover(tmp) shouldContainExactly listOf(nonAscii)
        }
    }

    test("git discovery honors .gitignore even when ls-files output exceeds the pipe buffer").config(
        enabled = availableOrOnCi(gitAvailable),
    ) {
        // An output of `ls-files` larger than a pipe buffer of about 64 KiB (see `git` in `SchemaSources.kt`). Its
        // 2,500 lines of 60 bytes, such as `d0/file_00000_` with 40 more characters and `.xdls`, make about 146 KiB.
        // With the walk in place of git, the ignored file would be found.
        withTempDir { tmp ->
            sh(tmp, "git", "init", "--quiet")
            sh(tmp, "git", "config", "user.email", "test@example.com")
            sh(tmp, "git", "config", "user.name", "test")
            tmp.resolve(".gitignore").writeText("ignored.xdls\n")
            tmp.resolve("ignored.xdls").writeText("")
            repeat(2_500) { i ->
                val dir = tmp.resolve("d${i % 5}").also { Files.createDirectories(it) }
                val name = "file_${i.toString().padStart(5, '0')}_${"f".repeat(40)}.xdls"
                dir.resolve(name).writeText("")
            }

            SchemaSources.discover(tmp) shouldNotContain tmp.resolve("ignored.xdls")
        }
    }
    /** Each `.xdls` path under [root], links included: what a schema's URI may name. */
    fun schemaPaths(root: Path): List<Path> = Files.walk(root).use { paths ->
        paths.filter { it.fileName.toString().endsWith(".xdls") && ".git" !in it.toString() }.toList()
    }

    /** A tree with a schema of each kind that the scan treats in its own way. */
    fun mixedTree(root: Path) {
        for (dir in listOf("nested", "build", "lib/META-INF/xdl", "ignored")) Files.createDirectories(root.resolve(dir))
        val names = listOf("a.xdls", "nested/b.xdls", "build/c.xdls", "lib/META-INF/xdl/d.xdls", "ignored/e.xdls", "[x].xdls", "-dash.xdls")
        val windows = System.getProperty("os.name").startsWith("Windows")
        for (file in if (windows) names else names + ":x.xdls") {
            root.resolve(file).writeText("record R {\n}\n")
        }
        runCatching { Files.createSymbolicLink(root.resolve("link.xdls"), root.resolve("a.xdls")) }
    }

    test("discoverable answers for each schema as the scan finds it, without git") {
        withTempDir { tmp ->
            mixedTree(tmp)
            val found = SchemaSources.discover(tmp)

            for (path in schemaPaths(tmp)) {
                withClue(tmp.relativize(path)) { SchemaSources.discoverable(tmp, listOf(path)) shouldBe found.filterTo(HashSet()) { it == path } }
            }
            SchemaSources.discoverable(tmp, schemaPaths(tmp)) shouldBe found.toSet()
        }
    }

    test("discoverable answers for each schema as the scan finds it, in a git work tree").config(enabled = availableOrOnCi(gitAvailable)) {
        withTempDir { tmp ->
            sh(tmp, "git", "init", "--quiet")
            mixedTree(tmp)
            tmp.resolve(".gitignore").writeText("ignored/\n")
            val found = SchemaSources.discover(tmp)

            for (path in schemaPaths(tmp)) {
                withClue(tmp.relativize(path)) { SchemaSources.discoverable(tmp, listOf(path)) shouldBe found.filterTo(HashSet()) { it == path } }
            }
            SchemaSources.discoverable(tmp, schemaPaths(tmp)) shouldBe found.toSet()
        }
    }

    test("discoverable asks git about a batch of any size in calls of a bounded number of paths").config(enabled = availableOrOnCi(gitAvailable)) {
        // At most 500 paths a call (`GIT_PATHS_PER_CALL` in `SchemaSources.kt`), so that a command line stays
        // within the limit of its length.
        withTempDir { tmp ->
            sh(tmp, "git", "init", "--quiet")
            val files = (1..1_200).map { tmp.resolve("s$it.xdls").apply { writeText("record R {\n}\n") } }
            val listings = AtomicInteger()
            SchemaSources.gitCallHook = { root, args -> if (root == tmp && "ls-files" in args) listings.incrementAndGet() }
            try {
                SchemaSources.discoverable(tmp, files) shouldBe files.toSet()
            } finally {
                SchemaSources.gitCallHook = null
            }

            listings.get() shouldBe 3
        }
    }

    test("discoverable tells nothing when git fails in a work tree").config(enabled = availableOrOnCi(gitAvailable)) {
        withTempDir { tmp ->
            sh(tmp, "git", "init", "--quiet")
            val file = tmp.resolve("s.xdls").apply { writeText("record R {\n}\n") }
            tmp.resolve(".git/index").writeText("not an index")

            SchemaSources.discoverable(tmp, listOf(file)) shouldBe null
        }
    }

})

/**
 * Whether [Files.isWritable] reads a file without the write permission as read-only on this machine. It does not for
 * root, whose access ignores the permission, nor on a file system that ignores it. The read-only test is disabled
 * there, since [SchemaSources.isReadOnly] then reads such a file as writable.
 */
private fun canDetectReadOnly(): Boolean = try {
    val probe = Files.createTempFile("ro-probe", ".xdls")
    try {
        probe.toFile().setWritable(false)
        !Files.isWritable(probe)
    } finally {
        probe.toFile().setWritable(true)
        Files.deleteIfExists(probe)
    }
} catch (_: Exception) {
    false
}

private fun isGitAvailable(): Boolean = try {
    ProcessBuilder("git", "--version")
        .redirectErrorStream(true)
        .start()
        .waitFor() == 0
} catch (_: Exception) {
    false
}

/**
 * Whether the `git` of this machine is version 2.38 or later, the first with `safe.bareRepository`
 * ([SchemaSources.gitCommand]). It is false where there is no `git`.
 *
 * Deliberate: the test that this condition enables is disabled on CI too, with no [availableOrOnCi]. With
 * [availableOrOnCi], a CI agent with an older git would run the test, whose assertions hold only with the flag. The
 * test before it runs with any git.
 */
private fun gitRefusesBareRepositories(): Boolean = try {
    val proc = ProcessBuilder("git", "--version").redirectErrorStream(true).start()
    val out = proc.inputStream.bufferedReader().readText()
    val version = Regex("""(\d+)\.(\d+)""").find(out)?.destructured
    proc.waitFor() == 0 && version != null && version.let { (major, minor) ->
        major.toInt() > 2 || (major.toInt() == 2 && minor.toInt() >= 38)
    }
} catch (_: Exception) {
    false
}

/**
 * A directory in the layout of a git directory that a work tree holds as plain files ([SchemaSources.gitCommand]).
 * Builds it under [tmp], with the configuration of a [lazyFetchingRepository] of [marker] and a `core.worktree`. The
 * directory holds one untracked schema, `s.xdls`.
 */
private fun embeddedGitDirectory(tmp: Path, marker: Path): Path {
    val repo = Files.createDirectories(tmp.resolve("repo"))
    lazyFetchingRepository(repo, marker, tmp.resolve("no-such-remote").toString())
    val outer = Files.createDirectories(tmp.resolve("outer"))
    sh(outer, "git", "init", "--quiet")
    val embedded = outer.resolve("embedded")
    Files.move(repo.resolve(".git"), embedded)
    sh(outer, "git", "--git-dir", embedded.toString(), "config", "core.worktree", ".")
    embedded.resolve("s.xdls").writeText("record R {\n}\n")
    return embedded
}

/**
 * Makes [repo] a repository whose `git ls-files` would fetch a missing tree from the promisor remote [remoteUrl]
 * ([SchemaSources.gitCommand]). Its sparse checkout keeps only `kept/a.xdls`, and its objects lack the tree of `gone`.
 * Its `uploadpack` command creates [marker], which no test of the guards finds after a scan.
 */
private fun lazyFetchingRepository(repo: Path, marker: Path, remoteUrl: String) {
    sh(repo, "git", "init", "--quiet")
    sh(repo, "git", "config", "user.email", "test@example.com")
    sh(repo, "git", "config", "user.name", "test")
    Files.createDirectories(repo.resolve("kept"))
    Files.createDirectories(repo.resolve("gone/sub"))
    repo.resolve("kept/a.xdls").writeText("record A {\n}\n")
    repo.resolve("gone/sub/b.xdls").writeText("record B {\n}\n")
    sh(repo, "git", "add", ".")
    sh(repo, "git", "commit", "--quiet", "--no-gpg-sign", "-m", "init")
    sh(repo, "git", "sparse-checkout", "init", "--cone", "--sparse-index")
    sh(repo, "git", "sparse-checkout", "set", "kept")
    val tree = shOutput(repo, "git", "rev-parse", "HEAD:gone").trim()
    val treeObject = repo.resolve(".git/objects/${tree.take(2)}/${tree.drop(2)}")
    treeObject.toFile().setWritable(true)
    Files.delete(treeObject)
    sh(repo, "git", "config", "core.repositoryformatversion", "1")
    sh(repo, "git", "config", "extensions.partialClone", "origin")
    sh(repo, "git", "config", "remote.origin.url", remoteUrl)
    sh(repo, "git", "config", "remote.origin.promisor", "true")
    sh(repo, "git", "config", "remote.origin.uploadpack", "touch '$marker';")
}

private fun sh(cwd: Path, vararg cmd: String) {
    shOutput(cwd, *cmd)
}

private fun shOutput(cwd: Path, vararg cmd: String): String {
    val proc = ProcessBuilder(*cmd)
        .directory(cwd.toFile())
        .redirectErrorStream(true)
        .start()
    val out = proc.inputStream.bufferedReader().readText()
    val finished = proc.waitFor(15, TimeUnit.SECONDS)
    check(finished) { "command timed out: ${cmd.joinToString(" ")}" }
    check(proc.exitValue() == 0) {
        "command failed (exit ${proc.exitValue()}): ${cmd.joinToString(" ")}\n$out"
    }
    return out
}

@OptIn(kotlin.io.path.ExperimentalPathApi::class) // `Path.deleteRecursively` is experimental.
private inline fun withTempDir(block: (Path) -> Unit) {
    val tmp = Files.createTempDirectory("schema-sources-")
    try {
        block(tmp)
    } finally {
        runCatching { tmp.deleteRecursively() }
    }
}
