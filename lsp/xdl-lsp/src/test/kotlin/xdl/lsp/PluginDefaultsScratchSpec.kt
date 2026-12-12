package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import xdl.lsp.internal.Uris
import java.nio.file.Files

/**
 * The scratch file in which [PluginDefaultsScratch] writes the defaults of a plugin with no source in the workspace,
 * and the refusal of [ScratchArea.writeIfChanged] to write through a symlink. The tests call both directly, with no
 * coordinator.
 */
class PluginDefaultsScratchSpec : FunSpec({

    test("materialize writes the exact text handed to it, at <root>/.gradle/xdl/lsp/plugin-defaults/<id>.xdl") {
        val ws = tempdir().realpathed()
        val text = "plugin {\ndefaults [\n  javaLib { version \"17\" }\n]\n}\n"

        val docName = PluginDefaultsScratch.materialize(ws.toPath(), "com.example.plugin", text)

        docName.shouldNotBeNull()
        val file = ws.toPath().resolve(".gradle/xdl/lsp/plugin-defaults/com.example.plugin.xdl")
        Files.isRegularFile(file) shouldBe true
        Files.readString(file) shouldBe text
        docName shouldBe Uris.toUri(file)
    }

    test("re-materializing byte-identical text does not touch the file (idempotent — no watcher churn)") {
        val ws = tempdir().realpathed()
        val text = "plugin {\ndefaults [\n  javaLib { version \"17\" }\n]\n}\n"
        val file = ws.toPath().resolve(".gradle/xdl/lsp/plugin-defaults/com.example.plugin.xdl")

        PluginDefaultsScratch.materialize(ws.toPath(), "com.example.plugin", text)
        val mtimeAfterFirstWrite = Files.getLastModifiedTime(file)

        // A rewrite within the resolution of the file system's clock would keep the modification time. The test
        // moves the time back first, so that any rewrite changes it.
        val backdated = mtimeAfterFirstWrite.toMillis() - 60_000
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(backdated))

        PluginDefaultsScratch.materialize(ws.toPath(), "com.example.plugin", text)

        Files.getLastModifiedTime(file).toMillis() shouldBe backdated
        Files.readString(file) shouldBe text
    }

    test("materializing DIFFERENT text does rewrite the file") {
        val ws = tempdir().realpathed()
        val file = ws.toPath().resolve(".gradle/xdl/lsp/plugin-defaults/com.example.plugin.xdl")

        PluginDefaultsScratch.materialize(ws.toPath(), "com.example.plugin", "plugin {\ndefaults [\n]\n}\n")
        PluginDefaultsScratch.materialize(ws.toPath(), "com.example.plugin", "plugin {\ndefaults [\n  x { }\n]\n}\n")

        Files.readString(file) shouldBe "plugin {\ndefaults [\n  x { }\n]\n}\n"
    }

    test("pruneStale removes a scratch file for a plugin id no longer live, keeps the rest") {
        val ws = tempdir().realpathed()
        PluginDefaultsScratch.materialize(ws.toPath(), "com.example.a", "plugin {\ndefaults [\n]\n}\n")
        PluginDefaultsScratch.materialize(ws.toPath(), "com.example.b", "plugin {\ndefaults [\n]\n}\n")

        PluginDefaultsScratch.pruneStale(ws.toPath(), setOf("com.example.b"))

        val dir = ws.toPath().resolve(".gradle/xdl/lsp/plugin-defaults")
        Files.exists(dir.resolve("com.example.a.xdl")) shouldBe false
        Files.exists(dir.resolve("com.example.b.xdl")) shouldBe true
    }

    test("F-SYMLINK-W: materialize refuses to write through a pre-planted symlink; the target is untouched") {
        val ws = tempdir().realpathed()
        val outside = tempdir().realpathed()
        val target = outside.toPath().resolve("victim.txt")
        Files.writeString(target, "original\n")

        // A symlink at the path of the scratch file of the plugin `legit`, to a file outside the build tree. Its name
        // is a valid scratch file name.
        val scratchDir = ws.toPath().resolve(".gradle/xdl/lsp/plugin-defaults")
        Files.createDirectories(scratchDir)
        Files.createSymbolicLink(scratchDir.resolve("legit.xdl"), target)

        val result = PluginDefaultsScratch.materialize(ws.toPath(), "legit", "plugin {\ndefaults [\n]\n}\n")

        result shouldBe null
        Files.readString(target) shouldBe "original\n"
    }

    test("F-SYMLINK-W: ScratchArea.writeIfChanged refuses to write through a symlinked target") {
        val ws = tempdir().realpathed()
        val target = ws.toPath().resolve("victim.txt")
        Files.writeString(target, "original\n")
        val link = ws.toPath().resolve("link.xdl")
        Files.createSymbolicLink(link, target)

        ScratchArea.writeIfChanged(link, "attacker\n")

        Files.readString(target) shouldBe "original\n"
    }

    test("isMaterializedPath recognizes exactly the scratch directory shape") {
        val root = java.nio.file.Path.of("/ws")
        PluginDefaultsScratch.isMaterializedPath(
            root.resolve(".gradle/xdl/lsp/plugin-defaults/com.example.plugin.xdl"),
        ) shouldBe true
        PluginDefaultsScratch.isMaterializedPath(root.resolve("build-logic/src/main/xdl/com.example.plugin.xdl")) shouldBe false
        PluginDefaultsScratch.isMaterializedPath(root.resolve("settings.gradle.xdl")) shouldBe false
    }
})
