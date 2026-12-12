package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.WorkspaceFolder
import xdl.lsp.internal.Uris
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.buildManifest
import xdl.lsp.support.pluginSourcesManifest
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The open-buffer rule under two spellings of one file. A buffer open under one URI keeps its text in the pool when
 * a watched-file event, the scan of a workspace folder or a manifest load names the file under another URI. Each of
 * the three asks whether the file is open by its canonical identity ([DocumentStore.byCanonical],
 * [Uris.canonicalUri]). A schema open under another spelling than its scan's also keeps its diagnostics under the
 * spelling it was opened under. The second spelling inserts a `/./` segment.
 */
class CoordinatorWatchedFileSpellingSpec : FunSpec({

    test("a schema open under another spelling than its scan's keeps its registry errors when another universe is rebuilt") {
        // The universe built from the scan reports the error under the spelling of the scan. A rebuild of any
        // universe publishes the diagnostics of every schema again.
        val unresolved = "record S {\n  x: Missing\n}\n"
        val ws = tempdir().realpathed()
        val file = File(ws, "s.xdls").apply { writeText(unresolved) }
        val libDir = File(tempdir().realpathed(), "lib").apply { mkdirs() }
        val lib = File(libDir, "lib.xdls").apply { writeText("record Lib {\n}\n") }
        val fx = autoClose(CoordinatorFixture())
        fx.coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(ws), ws.name)))
        fx.coordinator.commitManifests(
            "gradle",
            listOf(pluginSourcesManifest(libDir, id = "schemas:lib", globs = listOf("*.xdls"), members = listOf(lib))),
        )
        fx.awaitIdle()
        val scanned = uriOf(file)
        val opened = scanned.substringBeforeLast("/") + "/./" + scanned.substringAfterLast("/")
        fx.open(opened, unresolved, languageId = "xdls")
        fx.awaitIdle()
        withClue("precondition: the error is shown under the spelling the schema was opened under") {
            fx.client.latestDiagnostics(opened).shouldNotBeEmpty()
        }

        lib.writeText("record Lib {\n  name: String\n}\n")
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(lib), FileChangeType.Changed)))
        fx.awaitIdle()

        fx.client.latestDiagnostics(opened).shouldNotBeEmpty()
        fx.client.latestDiagnostics(scanned).shouldBeEmpty()
    }

    test("a watched Changed event spelled differently than the open buffer's URI does not clobber it") {
        val ws = tempdir().realpathed()
        val file = File(ws, "s.xdls").apply { writeText("record DiskOld {\n}\n") }
        val fx = CoordinatorFixture()

        val uriA = uriOf(file)
        val bufferText = "record BufferTruth {\n}\n"
        fx.open(uriA, bufferText, languageId = "xdls")
        fx.awaitIdle()

        file.writeText("record DiskNew {\n}\n")

        val uriB = uriA.substringBeforeLast("/") + "/./" + uriA.substringAfterLast("/")
        check(Uris.canonicalUri(uriB) == Uris.canonicalUri(uriA)) {
            "precondition failed: '$uriB' does not canonicalize to the same identity as '$uriA'"
        }

        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriB, FileChangeType.Changed)))
        fx.awaitIdle()

        fx.pool.entry(uriA)!!.source shouldBe bufferText
    }

    test("a workspace-folder scan does not clobber a buffer open under another spelling of the same file") {
        val ws = tempdir().realpathed()
        val file = File(ws, "s.xdls").apply { writeText("record DiskTruth {\n}\n") }
        val fx = CoordinatorFixture()

        val plain = uriOf(file)
        // The scan names the file by the path it walks. The client opens it under the other spelling.
        val odd = plain.substringBeforeLast("/") + "/./" + plain.substringAfterLast("/")
        check(Uris.canonicalUri(odd) == Uris.canonicalUri(plain)) {
            "precondition failed: '$odd' does not canonicalize to the same identity as '$plain'"
        }
        val bufferText = "record BufferTruth {\n}\n"
        fx.open(odd, bufferText, languageId = "xdls")
        fx.awaitIdle()

        fx.coordinator.onDidChangeWorkspaceFolders(listOf(WorkspaceFolder(uriOf(ws), "ws")), emptyList())
        fx.awaitIdle()

        val entry = fx.pool.entry(plain)!!
        entry.source shouldBe bufferText
        entry.displayUri shouldBe odd
    }

    test("a manifest reload does not clobber a buffer open under another spelling of a member") {
        val ws = tempdir().realpathed()
        val file = File(ws, "schemas/s.xdls").apply { parentFile.mkdirs(); writeText("record DiskTruth {\n}\n") }
        val fx = autoClose(CoordinatorFixture())

        val plain = uriOf(file)
        // The manifest names the member by its path. The client opens it under the other spelling.
        val odd = plain.substringBeforeLast("/") + "/./" + plain.substringAfterLast("/")
        check(Uris.canonicalUri(odd) == Uris.canonicalUri(plain)) {
            "precondition failed: '$odd' does not canonicalize to the same identity as '$plain'"
        }
        val bufferText = "record BufferTruth {\n}\n"
        fx.open(odd, bufferText, languageId = "xdls")
        fx.awaitIdle()

        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, file, defaultsHosts = emptyList())))
        fx.awaitIdle()

        val entry = fx.pool.entry(plain)!!
        entry.source shouldBe bufferText
        entry.displayUri shouldBe odd
    }
})
