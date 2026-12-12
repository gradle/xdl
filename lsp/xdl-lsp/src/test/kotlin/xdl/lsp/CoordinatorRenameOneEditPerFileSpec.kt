package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import xdl.lsp.internal.Uris
import xdl.lsp.support.CoordinatorFixture

/**
 * The one group of edits per file of a rename when two spellings of one file are open, by the rule of
 * `oneEditPerFile` in `Coordinator.kt`.
 */
class CoordinatorRenameOneEditPerFileSpec : FunSpec({

    val schema = "root Lib {\n  lib {\n    version: String\n  }\n}\n"
    val sUri = Uris.canonicalUri("file:///ws/s.xdls")
    val config = "lib {\n  version \"1\"\n}\n"

    /** A position on the block name `lib`. */
    val onLibRoot = Position(1, 2)

    /**
     * One config file open under two spellings, the plain one at version 1 and one with a `/./` segment at version 5.
     * The versions differ, so that the version stamped on an edit names the spelling kept.
     */
    fun twoSpellings(): Triple<CoordinatorFixture, String, String> {
        val plain = Uris.canonicalUri("file:///ws/app.xdl")
        val odd = plain.replace("/ws/app.xdl", "/ws/./app.xdl")
        withClue("the two spellings must name the same file, or the test proves nothing") {
            Uris.canonicalUri(odd) shouldBe Uris.canonicalUri(plain)
        }
        val fx = CoordinatorFixture()
        fx.openSchema(sUri, schema)
        fx.awaitIdle()
        fx.open(plain, config, version = 1)
        fx.open(odd, config, version = 5)
        fx.awaitIdle()
        return Triple(fx, plain, odd)
    }

    test("two open spellings of one config produce ONE changes entry for that file") {
        val (fx, plain, _) = twoSpellings()

        val edit = fx.coordinator.computeRename(sUri, onLibRoot, "library").get()

        edit.changes.keys shouldContainExactlyInAnyOrder listOf(sUri, plain)
    }

    test("capability on: ONE TextDocumentEdit per file, stamped with the surviving spelling's version") {
        val (fx, plain, _) = twoSpellings()
        fx.coordinator.setVersionedRenameEdits(true)

        val edit = fx.coordinator.computeRename(sUri, onLibRoot, "library").get()

        val byUri = edit.documentChanges.shouldNotBeNull().mapNotNull { it.left }.associateBy { it.textDocument.uri }
        byUri.keys shouldContainExactlyInAnyOrder listOf(sUri, plain)
        // Both spellings are open, and the canonical one is kept (see `oneEditPerFile`).
        byUri.getValue(plain).textDocument.version shouldBe 1
    }

    test("one spelling per file is untouched — the ordinary rename is byte-identical") {
        val fx = CoordinatorFixture()
        fx.openSchema(sUri, schema)
        fx.awaitIdle()
        fx.open("file:///ws/app.xdl", config)
        fx.open("file:///ws/other.xdl", config)
        fx.awaitIdle()

        val edit = fx.coordinator.computeRename(sUri, onLibRoot, "library").get()

        edit.changes.keys shouldContainExactlyInAnyOrder
            listOf(sUri, "file:///ws/app.xdl", "file:///ws/other.xdl")
    }
})
