package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceFolder
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.pluginSourcesManifest
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The copies of schemas and descriptors under a `generated` root ([DocClass.GeneratedCopy],
 * `docs/specs/multiverse-manifest.md` §4.2). The server pools no copy and evaluates none, and still gives a copy its
 * semantic tokens and a code lens to its source. The spec also checks when the pool takes a schema that the folder
 * scan does not find.
 */
class CoordinatorGeneratedCopiesSpec : FunSpec({

    val schemaText = "package demo\nrecord Widget {\n  name: String\n}\n"

    /** A coordinator with one committed context, its source schema and the copy of it under its `generated` root. */
    data class Committed(val fx: CoordinatorFixture, val source: File, val copy: File)

    /** The source and its copy on disk, under the workspace directory [ws]. */
    fun sourceAndCopy(ws: File = tempdir().realpathed()): Pair<File, File> {
        val srcDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val genDir = File(ws, "lib/build/generated/xdl/resources/META-INF/xdl").apply { mkdirs() }
        return File(srcDir, "Widget.xdls").apply { writeText(schemaText) } to
            File(genDir, "Widget.xdls").apply { writeText(schemaText) }
    }

    /** The manifest claiming [source]'s directory and marking [copy]'s as its generated output. */
    fun manifestFor(source: File, copy: File) =
        listOf(pluginSourcesManifest(source.parentFile, generatedRoots = listOf(copy.parentFile)))

    /**
     * A [Committed] fixture. With [workspaceFolder], the directory of the source and the copy is also a workspace
     * folder, as the directory of a build is.
     */
    fun committedCopy(workspaceFolder: Boolean = false): Committed {
        val ws = tempdir().realpathed()
        val (source, copy) = sourceAndCopy(ws)
        val fx = autoClose(CoordinatorFixture())
        if (workspaceFolder) fx.useWorkspaceFolder(ws)
        fx.coordinator.commitManifests("gradle", manifestFor(source, copy))
        fx.awaitIdle()
        return Committed(fx, source, copy)
    }

    test("an opened generated copy is highlight-only — not pooled, not analyzed, but gets semantic tokens") {
        val (fx, _, copy) = committedCopy()
        val copyUri = uriOf(copy)
        val pooledBefore = fx.pool.knownUris().toSet()

        fx.coordinator.onDidOpen(TextDocumentItem(copyUri, "xdls", 1, schemaText))
        fx.awaitIdle()

        (fx.pool.knownUris().toSet() - pooledBefore).shouldBeEmpty()
        (fx.client.published[copyUri]?.flatten() ?: emptyList()).shouldBeEmpty()
        fx.coordinator.computeSemanticTokens(copyUri).size shouldBeGreaterThan 0
    }

    test("a generated copy is not pooled when it is closed either") {
        // The client also reports the copy on disk. With no workspace folder, a closed schema that is not a copy stays
        // in the pool (see `settleClosedSchema` in `Coordinator.kt`).
        val (fx, _, copy) = committedCopy()
        val copyUri = uriOf(copy)
        fx.coordinator.onDidOpen(TextDocumentItem(copyUri, "xdls", 1, schemaText))
        fx.reportCreated(copy)
        fx.awaitIdle()

        fx.coordinator.onDidClose(copyUri)
        fx.evictClosedSchemasNow()

        fx.pool.entry(copyUri).shouldBeNull()
    }

    test("a generated copy written while closed is not pooled by the client's watched-file events") {
        // The client reports the copy that codegen writes, created and then changed. With no workspace folder, the copy
        // is outside every scanned root.
        val (fx, _, copy) = committedCopy()
        val copyUri = uriOf(copy)

        for (type in listOf(FileChangeType.Created, FileChangeType.Changed)) {
            fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(copyUri, type)))
            fx.awaitIdle()

            fx.pool.entry(copyUri).shouldBeNull()
        }
    }

    test("in a session with no manifest, a packaged copy the client reports in a workspace folder is not pooled") {
        // No manifest declares a `generated` root. The copy is under `META-INF/xdl/`, where the folder scan finds no
        // schema (`isPackagedCopy` in `SchemaSources.kt`), and under a `build` directory, which it skips too.
        val ws = tempdir().realpathed()
        val (source, copy) = sourceAndCopy(ws)
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        withClue("precondition: the scan pooled the source") { fx.pool.entry(uriOf(source)).shouldNotBeNull() }

        fx.reportCreated(copy)
        fx.awaitIdle()

        fx.pool.entry(uriOf(copy)).shouldBeNull()
        withClue("no duplicate declaration is reported") {
            (fx.client.latestDiagnostics(uriOf(source)) + fx.client.latestDiagnostics(uriOf(copy))).shouldBeEmpty()
        }
    }

    test("a schema pooled where the scan does not look is still refreshed by the client's events") {
        // A schema under a `build` directory, open and then closed, which stays in the pool until its delay passes.
        val ws = tempdir().realpathed()
        val file = File(ws, "build/lib/lib.xdls").apply { parentFile.mkdirs(); writeText(schemaText) }
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        fx.coordinator.onDidOpen(TextDocumentItem(uriOf(file), "xdls", 1, schemaText))
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(file))
        fx.awaitQueuedWork()
        withClue("precondition: still pooled") { fx.pool.entry(uriOf(file)).shouldNotBeNull() }
        val changed = schemaText.replace("name: String", "name: String\n  size: Int")
        file.writeText(changed)

        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(file), FileChangeType.Changed)))
        fx.awaitQueuedWork()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe changed
    }

    test("a schema a manifest claims where the scan does not look is pooled when the client reports it") {
        val ws = tempdir().realpathed()
        val dir = File(ws, "build/lib").apply { mkdirs() }
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        fx.coordinator.commitManifests("gradle", listOf(pluginSourcesManifest(dir, globs = listOf("*.xdls"))))
        fx.awaitIdle()
        val file = File(dir, "lib.xdls").apply { writeText(schemaText) }
        withClue("precondition: not pooled yet") { fx.pool.entry(uriOf(file)).shouldBeNull() }

        fx.reportCreated(file)
        fx.awaitQueuedWork()

        fx.pool.entry(uriOf(file)).shouldNotBeNull()
    }

    test("a generated copy pooled before its root was declared leaves the pool when its root is declared") {
        val (source, copy) = sourceAndCopy()
        val copyUri = uriOf(copy)
        val fx = CoordinatorFixture()
        fx.reportCreated(copy)
        fx.awaitIdle()
        withClue("precondition: not yet a generated copy, the event pooled it") { fx.pool.entry(copyUri).shouldNotBeNull() }

        fx.coordinator.commitManifests("gradle", manifestFor(source, copy))
        fx.awaitIdle()

        fx.pool.entry(copyUri).shouldBeNull()
    }

    test("a generated copy closed before its root was declared leaves the pool at the commit declaring it, not after its delay") {
        val (source, copy) = sourceAndCopy()
        val copyUri = uriOf(copy)
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        fx.coordinator.onDidOpen(TextDocumentItem(copyUri, "xdls", 1, schemaText))
        fx.awaitIdle()
        fx.coordinator.onDidClose(copyUri)
        fx.awaitQueuedWork()
        withClue("precondition: not yet a generated copy, it waits to leave the pool") { fx.pool.entry(copyUri).shouldNotBeNull() }

        fx.coordinator.commitManifests("gradle", manifestFor(source, copy))
        fx.awaitQueuedWork()

        fx.pool.entry(copyUri).shouldBeNull()
    }

    context("a schema opened before its directory became generated output leaves the pool when it is closed") {
        // In the second case, codegen rewrites the open schema, and the client reports the change on disk.
        for (reportedWhileOpen in listOf(false, true)) {
            test(if (reportedWhileOpen) "found on disk while open" else "only open") {
                val (source, copy) = sourceAndCopy()
                val copyUri = uriOf(copy)
                val fx = CoordinatorFixture()
                fx.coordinator.onDidOpen(TextDocumentItem(copyUri, "xdls", 1, schemaText))
                if (reportedWhileOpen) fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(copyUri, FileChangeType.Changed)))
                fx.evictClosedSchemasNow()
                withClue("precondition: not yet a generated copy, the open pooled it") { fx.pool.entry(copyUri).shouldNotBeNull() }
                fx.coordinator.commitManifests("gradle", manifestFor(source, copy))
                fx.evictClosedSchemasNow()

                fx.coordinator.onDidClose(copyUri)
                fx.evictClosedSchemasNow()

                fx.pool.entry(copyUri).shouldBeNull()
            }
        }
    }

    context("completion and references, the same leak that effective views had") {
        // See `DocClass.evaluable` for the requests that a copy declines.

        test("a generated .xdls copy declines completion and references") {
            val (fx, _, copy) = committedCopy()
            val copyUri = uriOf(copy)
            fx.coordinator.onDidOpen(TextDocumentItem(copyUri, "xdls", 1, schemaText))
            fx.awaitIdle()

            // On `name`, in the third line of `schemaText`.
            val namePos = Position(2, 3)
            fx.coordinator.computeCompletion(copyUri, namePos).shouldBeEmpty()
            fx.coordinator.computeReferences(copyUri, namePos, includeDeclaration = false).shouldBeEmpty()
        }

        test("a generated .xdl descriptor copy declines completion and references") {
            val ws = tempdir().realpathed()
            val srcDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
            val genDir = File(ws, "lib/build/generated/xdl/resources/META-INF/xdl").apply { mkdirs() }
            val descriptor = "plugin {\n  id \"demo\"\n}\n"
            File(srcDir, "demo.xdl").writeText(descriptor)
            val copy = File(genDir, "demo.xdl").apply { writeText(descriptor) }
            val fx = CoordinatorFixture()
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    ContextManifest(
                        id = "ss", displayName = "ss", kind = "plugin-sources",
                        selectors = listOf(FileSelector.SchemaSources(srcDir.toPath(), listOf("*.xdls", "*.xdl"))),
                        generatedRoots = listOf(GeneratedRoot(genDir.toPath())),
                    ),
                ),
            )
            fx.awaitIdle()
            val copyUri = uriOf(copy)
            fx.coordinator.onDidOpen(TextDocumentItem(copyUri, "xdl", 1, descriptor))
            fx.awaitIdle()

            // On `id`. The copy parses as a configuration, and its home is the fallback context.
            val idPos = Position(1, 3)
            fx.coordinator.computeCompletion(copyUri, idPos).shouldBeEmpty()
            fx.coordinator.computeReferences(copyUri, idPos, includeDeclaration = false).shouldBeEmpty()
        }
    }

    test("a generated copy gets a Goto-Source code lens to its authoring source; a real source gets none") {
        val (fx, source, copy) = committedCopy()

        val lenses = fx.coordinator.computeCodeLenses(uriOf(copy))
        lenses shouldHaveSize 1
        val cmd = lenses[0].command
        cmd.command shouldBe InlayHintCommands.GOTO
        // The first argument of `InlayHintCommands.GOTO` is the URI to go to.
        cmd.arguments[0] shouldBe uriOf(source)

        fx.coordinator.computeCodeLenses(uriOf(source)).shouldBeEmpty()
    }

    test("a generated .xdl descriptor copy is never validated, even via a re-dispatch path") {
        // A copy of a descriptor, which its home, the fallback context, would report as an unknown root. The rebuild
        // below reaches it by a path other than its open.
        val ws = tempdir().realpathed()
        val srcDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val genDir = File(ws, "lib/build/generated/xdl/resources/META-INF/xdl").apply { mkdirs() }
        val descriptor = "plugin {\n  id \"demo\"\n}\n" // a root that only the bootstrap schema declares
        File(srcDir, "demo.xdl").writeText(descriptor)
        val copy = File(genDir, "demo.xdl").apply { writeText(descriptor) }
        val fx = CoordinatorFixture()
        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                ContextManifest(
                    id = "ss", displayName = "ss", kind = "plugin-sources",
                    selectors = listOf(FileSelector.SchemaSources(srcDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    generatedRoots = listOf(GeneratedRoot(genDir.toPath())),
                ),
            ),
        )
        fx.awaitIdle()
        val copyUri = uriOf(copy)

        // The code lens shows that the server classifies the document as a copy.
        fx.coordinator.computeCodeLenses(copyUri).shouldHaveSize(1)

        fx.coordinator.onDidOpen(TextDocumentItem(copyUri, "xdl", 1, descriptor))
        fx.awaitIdle()

        // A schema opened in the fallback context, the copy's home, whose rebuild evaluates the open configurations of
        // that context again, except one that is not evaluable (see `rebuildDirtyAndReevaluate` in `Coordinator.kt`).
        val stray = File(ws, "stray.xdls").apply { writeText("package x\nrecord R {\n  a: String\n}\n") }
        fx.coordinator.onDidOpen(TextDocumentItem(uriOf(stray), "xdls", 1, stray.readText()))
        fx.awaitIdle()

        (fx.client.published[copyUri]?.flatten() ?: emptyList()).shouldBeEmpty()
    }
})
