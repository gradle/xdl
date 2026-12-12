package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import xdl.lsp.internal.Uris
import xdl.lsp.support.canDenyReading
import java.io.File

/**
 * The routing of a document to its home context by [ContextSet.home], over the claims of the two [FileSelector]s,
 * and the commit of a partition by [ContextSet.commit]. The kinds of the fixture contexts, `buildScripts` and
 * `schemaSources`, are neither manifest kind, and the routing does not read a kind.
 */
class ContextRoutingSpec : FunSpec({

    fun root(n: String) = "root $n {\n  ${n.lowercase()} {\n  }\n}\n"

    fun dir(root: File, rel: String): File = File(root, rel).apply { mkdirs() }
    fun file(root: File, rel: String, text: String = ""): File =
        File(root, rel).apply { parentFile.mkdirs(); writeText(text) }
    fun uriOf(f: File): String = f.toPath().toUri().toString()

    fun manifest(
        id: String,
        selectors: List<FileSelector>,
        members: List<MemberRef> = emptyList(),
        kind: String = "buildScripts",
    ) = ContextManifest(id = id, displayName = id, kind = kind, selectors = selectors, members = members)

    test("ConfigScripts claims *.gradle.xdl under its root; nested build root shadows by longest path") {
        val ws = tempdir().realpathed()
        val mainRoot = dir(ws, "main")
        val nestedRoot = dir(ws, "main/build-logic")
        val mainSettings = file(ws, "main/settings.gradle.xdl")
        val nestedBuild = file(ws, "main/build-logic/build.gradle.xdl")

        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        contexts.commit(
            "gradle", listOf(
                manifest("build:main", listOf(FileSelector.ConfigScripts(mainRoot.toPath()))),
                manifest("build:nested", listOf(FileSelector.ConfigScripts(nestedRoot.toPath()))),
            )
        )

        contexts.home(uriOf(mainSettings)).id shouldBe "build:main"
        contexts.home(uriOf(nestedBuild)).id shouldBe "build:nested"
        // A file that is not a build script.
        contexts.home(uriOf(file(ws, "main/readme.txt"))) shouldBeSameInstanceAs contexts.fallback
    }

    test("a ConfigScripts claim crossing a foreign settings.gradle* boundary is refused") {
        val ws = tempdir().realpathed()
        val root = dir(ws, "main")
        // A nested build that the manifest does not model (see `crossesForeignSettingsBoundary` in `ContextSet.kt`).
        file(ws, "main/unmodeled/settings.gradle.kts")
        val stray = file(ws, "main/unmodeled/build.gradle.xdl")
        val own = file(ws, "main/settings.gradle.xdl")

        val contexts = ContextSet(DocumentPool())
        contexts.commit(
            "gradle",
            listOf(manifest("build:main", listOf(FileSelector.ConfigScripts(root.toPath())))),
        )

        contexts.home(uriOf(stray)) shouldBeSameInstanceAs contexts.fallback
        contexts.home(uriOf(own)).id shouldBe "build:main"
    }

    test("SchemaSources claims .xdls directly under its dir, and implies membership for pool docs") {
        val ws = tempdir().realpathed()
        val schemasDir = dir(ws, "lib/src/main/xdl")
        val schema = file(ws, "lib/src/main/xdl/lib.xdls", root("Lib"))
        val nestedSchema = file(ws, "lib/src/main/xdl/sub/deep.xdls", root("Deep"))

        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        contexts.commit(
            "gradle",
            listOf(manifest("schemas:lib", listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))), kind = "schemaSources")),
        )

        contexts.home(uriOf(schema)).id shouldBe "schemas:lib"
        // A schema one directory below the selector's.
        contexts.home(uriOf(nestedSchema)) shouldBeSameInstanceAs contexts.fallback

        // A schema that enters the pool after the commit, as by an open or a watched-file event, is a member of the
        // context whose selector claims it.
        pool.upsert(uriOf(schema), root("Lib"))
        contexts.containing(uriOf(schema)).map { it.id } shouldBe listOf("schemas:lib")
    }

    test("SchemaSources also claims a plugin's own .xdl config next to its schemas (its local universe, not the fallback)") {
        val ws = tempdir().realpathed()
        val schemasDir = dir(ws, "build-logic/src/main/xdl")
        file(ws, "build-logic/src/main/xdl/my.xdls", root("Lib"))
        // The plugin's descriptor, `<plugin-id>.xdl`.
        val pluginConfig = file(ws, "build-logic/src/main/xdl/com.example.lib.xdl", "plugin {\n}\n")
        val buildScript = file(ws, "build-logic/src/main/xdl/stray.gradle.xdl", "x {\n}\n")

        val contexts = ContextSet(DocumentPool())
        contexts.commit(
            "gradle",
            listOf(manifest("schemas:build-logic", listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))), kind = "schemaSources")),
        )

        // See `claimsSourceConfig` in `ContextSet.kt`.
        contexts.home(uriOf(pluginConfig)).id shouldBe "schemas:build-logic"
        contexts.home(uriOf(buildScript)) shouldBeSameInstanceAs contexts.fallback
    }

    test("a member-only document routes to a member context — never the fallback") {
        val ws = tempdir().realpathed()
        val cacheFile = file(ws, "cache/deps/guava.xdls", root("Guava"))
        val sourceFile = file(ws, "lib/src/main/xdl/shared.xdls", root("Shared"))
        val cacheUri = Uris.canonicalUri(uriOf(cacheFile))
        val sourceUri = Uris.canonicalUri(uriOf(sourceFile))

        val contexts = ContextSet(DocumentPool())
        contexts.commit(
            "gradle", listOf(
                manifest(
                    "build:consumer", listOf(FileSelector.ConfigScripts(dir(ws, "consumer").toPath())),
                    members = listOf(
                        MemberRef(cacheUri, readOnly = true),
                        MemberRef(sourceUri, readOnly = false),
                    ),
                ),
                manifest(
                    "schemas:lib", listOf(FileSelector.SchemaSources(dir(ws, "lib/src/main/xdl").toPath(), listOf("*.xdls", "*.xdl"))),
                    members = listOf(MemberRef(sourceUri, readOnly = false)),
                    kind = "schemaSources",
                ),
            )
        )

        // A schema extracted from a dependency's jar, which only a member list names.
        contexts.home(uriOf(cacheFile)).id shouldBe "build:consumer"
        // A substituted project's source schema, a member of both contexts and claimed by one selector.
        contexts.home(uriOf(sourceFile)).id shouldBe "schemas:lib"
    }

    test("routing tolerates symlinked aliases of the same file (normalized identity)") {
        val ws = tempdir().realpathed()
        val realRoot = dir(ws, "real")
        val settings = file(ws, "real/settings.gradle.xdl")
        val link = File(ws, "link").toPath()
        try {
            java.nio.file.Files.createSymbolicLink(link, realRoot.toPath())
        } catch (_: Exception) {
            return@test // a file system with no symbolic links
        }

        val contexts = ContextSet(DocumentPool())
        contexts.commit(
            "gradle",
            listOf(manifest("build:real", listOf(FileSelector.ConfigScripts(realRoot.toPath())))),
        )

        // The client opens the file through the link, and the manifest names the real path.
        val viaLink = link.resolve("settings.gradle.xdl").toUri().toString()
        contexts.home(viaLink).id shouldBe "build:real"
        Uris.canonicalUri(viaLink) shouldBe Uris.canonicalUri(uriOf(settings))
    }

    test("commit replaces only its own partition; fallback subtracts provider-claimed docs") {
        val ws = tempdir().realpathed()
        val schemasDir = dir(ws, "lib/src/main/xdl")
        val claimed = file(ws, "lib/src/main/xdl/lib.xdls", root("Lib"))
        val unclaimed = file(ws, "experiments/scratch.xdls", root("Scratch"))

        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        pool.upsert(uriOf(claimed), root("Lib"))
        pool.upsert(uriOf(unclaimed), root("Scratch"))

        contexts.commit(
            "gradle",
            listOf(manifest("schemas:lib", listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))), kind = "schemaSources")),
        )
        contexts.all().map { it.id }.toSet() shouldBe setOf(ContextSet.FALLBACK_ID, "schemas:lib")

        contexts.fallback.rebuild()
        contexts.fallback.universe.registry.resolveRoot("lib") shouldBe null
        contexts.fallback.universe.registry.resolveRoot("scratch")?.qname?.last shouldBe "Scratch"

        contexts.commit("other", emptyList())
        contexts.all().map { it.id }.toSet() shouldBe setOf(ContextSet.FALLBACK_ID, "schemas:lib")
    }

    test("same-id context replacement keeps a monotonic generation") {
        val ws = tempdir().realpathed()
        val root = dir(ws, "main")
        val schema = file(ws, "main/s.xdls", root("A"))
        val contexts = ContextSet(DocumentPool())
        val selectors = listOf(FileSelector.ConfigScripts(root.toPath()))
        val settings = uriOf(file(ws, "main/settings.gradle.xdl"))

        contexts.commit("gradle", listOf(manifest("build:main", selectors))) shouldBe true
        val gen1 = contexts.home(settings).gen

        // A sync that finds a new member replaces the context of the same id.
        contexts.commit(
            "gradle",
            listOf(manifest("build:main", selectors, members = listOf(MemberRef(uriOf(schema), readOnly = false)))),
        ) shouldBe true
        val gen2 = contexts.home(settings).gen
        (gen2 > gen1) shouldBe true
    }

    test("re-committing an identical manifest replaces nothing (W2(a))") {
        // See `ContextSet.commit` for the reason of the quiet path.
        val ws = tempdir().realpathed()
        val root = dir(ws, "main")
        val contexts = ContextSet(DocumentPool())
        val manifests = listOf(manifest("build:main", listOf(FileSelector.ConfigScripts(root.toPath()))))
        val settings = uriOf(file(ws, "main/settings.gradle.xdl"))

        contexts.commit("gradle", manifests) shouldBe true
        val first = contexts.home(settings)

        // An equal list of new objects, as a read of an unchanged manifest gives.
        contexts.commit("gradle", manifests.map { it.copy() }) shouldBe false
        contexts.home(settings) shouldBeSameInstanceAs first
    }

    test("closed-config coverage survives a workspace nested under a dir named 'build' (m10)") {
        // The workspace is under a directory named `build`, one of `Glob.EXCLUDED_DIR_NAMES`, as on a CI agent.
        val base = tempdir().realpathed()
        val ws = dir(base, "build/project")
        val consumerRoot = dir(ws, "consumer")
        val closed = file(ws, "consumer/app/build.gradle.xdl", "x {\n}\n")

        val contexts = ContextSet(DocumentPool())
        contexts.commit(
            "gradle",
            listOf(manifest("build:consumer", listOf(FileSelector.ConfigScripts(consumerRoot.toPath())))),
        )
        val ctx = contexts.all().single { it.id == "build:consumer" }

        contexts.claimedConfigsOnDisk(ctx)
            .any { it.toFile().canonicalFile == closed.canonicalFile } shouldBe true
    }

    test("closed-config coverage keeps the scripts around a directory it cannot read").config(enabled = canDenyReading()) {
        // Each project holds a directory that cannot be read. A walk that fails at such a directory then fails in its
        // first project, whatever the order of the listing.
        val ws = tempdir().realpathed()
        val settings = file(ws, "settings.gradle.xdl", "settings {\n}\n")
        val projects = (0 until 10).map { file(ws, "p$it/build.gradle.xdl", "x {\n}\n") }
        val locked = (0 until 10).map { dir(ws, "p$it/locked") }
        try {
            locked.forEach { it.setReadable(false, false) }
            val contexts = ContextSet(DocumentPool())
            contexts.commit("gradle", listOf(manifest("build:root", listOf(FileSelector.ConfigScripts(ws.toPath())))))
            val ctx = contexts.all().single { it.id == "build:root" }

            contexts.claimedConfigsOnDisk(ctx).map { it.toFile().canonicalFile }.toSet() shouldBe
                (projects + settings).map { it.canonicalFile }.toSet()
        } finally {
            locked.forEach { it.setReadable(true, false) }
        }
    }
})
