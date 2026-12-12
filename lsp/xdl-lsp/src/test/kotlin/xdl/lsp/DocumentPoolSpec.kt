package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.eclipse.lsp4j.WorkspaceFolder
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.uriOf
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The [DocumentPool]: the change that [DocumentPool.upsert] reports, the read-only flag, the last valid parse, the
 * revision, the parse that it shares with an open document, and the snapshot of [DocumentPool.parsedSchemas] that
 * request threads read while the writer changes the pool.
 */
class DocumentPoolSpec : FunSpec({

    fun root(n: String) = "root $n {\n  ${n.lowercase()} {\n  }\n}\n"

    test("parsedSchemas reflects upsert and remove") {
        val pool = DocumentPool()
        pool.upsert("file:///a.xdls", root("A"))
        pool.upsert("file:///b.xdls", root("B"))
        pool.parsedSchemas().map { it.uri }.toSet() shouldBe setOf("file:///a.xdls", "file:///b.xdls")

        pool.remove("file:///a.xdls")
        pool.parsedSchemas().map { it.uri }.toSet() shouldBe setOf("file:///b.xdls")
    }

    test("upsert reports what it did: unchanged / respelled / changed") {
        // See `Upsert` for why the caller reads the kind of change.
        val pool = DocumentPool()
        pool.upsert("file:///w/a.xdls", root("A")) shouldBe Upsert.Changed          // a new document
        pool.upsert("file:///w/a.xdls", root("A")) shouldBe Upsert.Unchanged        // the same text read again
        pool.upsert("file:/w/a.xdls", root("A")) shouldBe Upsert.Respelled          // another spelling of the URI
        pool.upsert("file:/w/a.xdls", root("A")) shouldBe Upsert.Unchanged
        pool.upsert("file:/w/a.xdls", root("A") + "// edit\n") shouldBe Upsert.Changed
        // A change of the read-only flag.
        pool.upsert("file:/w/a.xdls", root("A") + "// edit\n", readOnly = true) shouldBe Upsert.Changed

        // The revision moved for the two changes of text only.
        pool.revisionOf("file:///w/a.xdls") shouldBe 2
    }

    test("markReadOnly reports whether the flag actually moved") {
        val pool = DocumentPool()
        pool.upsert("file:///w/lib.xdls", root("Lib"))
        pool.markReadOnly("file:///w/lib.xdls") shouldBe true
        pool.markReadOnly("file:///w/lib.xdls") shouldBe false   // already read-only
        pool.markReadOnly("file:///w/absent.xdls") shouldBe false
    }

    test("upsert marks a schema read-only and preserves it across an unflagged re-upsert") {
        val pool = DocumentPool()
        pool.upsert("file:///lib.xdls", root("Lib"), readOnly = true)
        pool.upsert("file:///own.xdls", root("Own"))

        pool.parsedSchemas().single { it.uri == "file:///lib.xdls" }.readOnly shouldBe true
        pool.parsedSchemas().single { it.uri == "file:///own.xdls" }.readOnly shouldBe false

        // An upsert with no flag, as for the open of a buffer (see `DocumentPool.upsert`).
        pool.upsert("file:///lib.xdls", root("Lib") + "// edited\n")
        pool.parsedSchemas().single { it.uri == "file:///lib.xdls" }.readOnly shouldBe true
    }

    test("parsedSchemas omits the entry whose latest parse failed") {
        val pool = DocumentPool()
        pool.upsert("file:///ok.xdls", root("Ok"))
        pool.upsert("file:///bad.xdls", "root {")  // a root with no name
        pool.parsedSchemas().map { it.uri } shouldBe listOf("file:///ok.xdls")
    }

    test("lastValidParsed stays sticky through a broken edit; currentValidNamed does not") {
        val pool = DocumentPool()
        pool.upsert("file:///s.xdls", root("S"))
        // A revision that does not parse, as in the middle of an edit (see `DocumentPool.lastValidParsedFor`).
        pool.upsert("file:///s.xdls", "root {")
        pool.currentValidNamedFor(pool.knownCanonicalUris()).map { it.documentName } shouldBe emptyList()
        pool.lastValidParsedFor(pool.knownCanonicalUris()).map { it.uri } shouldBe listOf("file:///s.xdls")

        // A removal drops the last valid parse.
        pool.remove("file:///s.xdls")
        pool.lastValidParsedFor(pool.knownCanonicalUris()) shouldBe emptyList()
    }

    test("lastValidParsed retains the readOnly flag of the valid revision's entry") {
        val pool = DocumentPool()
        pool.upsert("file:///lib.xdls", root("Lib"), readOnly = true)
        pool.lastValidParsedFor(pool.knownCanonicalUris()).single().readOnly shouldBe true
    }

    test("revision is monotonic across remove + re-add — re-added content never re-keys an old fingerprint") {
        val pool = DocumentPool()
        pool.upsert("file:///s.xdls", root("A"))
        val before = pool.revisionOf("file:///s.xdls")

        // A removal and a creation of the file, as a save by rename gives (see `removedRevisionByCanonicalUri` in
        // `DocumentPool.kt`).
        pool.remove("file:///s.xdls")
        pool.upsert("file:///s.xdls", root("B"))
        pool.revisionOf("file:///s.xdls") shouldBeGreaterThan before
    }

    test("a same-content re-upsert under a new display spelling refreshes the parsed snapshot") {
        val pool = DocumentPool()
        pool.upsert("file:///pool/s.xdls", root("S"))

        // Another spelling of the URI of the same file. See `DocumentPool.parsedSchemas` and the
        // respelling arm of `DocumentPool.upsert`.
        pool.upsert("file:///pool/x/../s.xdls", root("S"))
        pool.parsedSchemas().map { it.uri } shouldBe listOf("file:///pool/x/../s.xdls")
        pool.lastValidParsedFor(pool.knownCanonicalUris()).map { it.uri } shouldBe listOf("file:///pool/x/../s.xdls")
    }

    test("a buffer's text is parsed once: the pool takes the parse it is given") {
        val pool = DocumentPool()
        val uri = "file:///w/s.xdls"
        val document = Document(uri, "xdls", 1, root("S"))
        pool.upsert(uri, document.text, parse = { document.xdlsParse }) shouldBe Upsert.Changed
        pool.entry(uri)!!.parseResult shouldBeSameInstanceAs document.xdlsParse

        // The same text again, with a parse that fails the test when it is called.
        pool.upsert(uri, document.text, parse = { error("parsed again") }) shouldBe Upsert.Unchanged
    }

    test("an open schema's pool entry and its document share one parse") {
        val fx = CoordinatorFixture().also { autoClose(AutoCloseable(it.coordinator::shutdown)) }
        val uri = "file:///w/open.xdls"
        fx.openSchema(uri, root("S"))
        fx.awaitIdle()

        fx.pool.entry(uri)!!.parseResult shouldBeSameInstanceAs fx.store.get(uri)!!.xdlsParse
    }

    test("a schema opened with the text the scan pooled shares the pool's parse") {
        // The open finds the text that the scan pooled (see `Document.adoptXdlsParse`), and the request reads the
        // document's parse.
        val ws = tempdir().realpathed()
        val uri = uriOf(File(ws, "s.xdls").apply { writeText(root("S")) })
        val fx = CoordinatorFixture().also { autoClose(AutoCloseable(it.coordinator::shutdown)) }
        fx.coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(ws), ws.name)))
        fx.awaitIdle()
        fx.openSchema(uri, root("S"))
        fx.awaitIdle()

        fx.coordinator.computeSemanticTokens(uri)

        fx.store.get(uri)!!.xdlsParse shouldBeSameInstanceAs fx.pool.entry(uri)!!.parseResult
    }

    test("parsedSchemas is safe to read while the pool is mutated concurrently") {
        val pool = DocumentPool()
        repeat(10) { pool.upsert("file:///s$it.xdls", root("S$it")) }

        val errors = ConcurrentLinkedQueue<Throwable>()
        val stop = AtomicBoolean(false)
        val reader = Thread {
            try {
                while (!stop.get()) {
                    // Every element is read, so that an iterator over a live map would throw.
                    for (ps in pool.parsedSchemas()) ps.uri
                }
            } catch (t: Throwable) {
                errors += t
            }
        }
        reader.start()
        try {
            repeat(3000) { i ->
                val uri = "file:///m${i % 20}.xdls"
                pool.upsert(uri, root("M${i % 20}"))
                pool.remove(uri)
            }
        } finally {
            stop.set(true)
            reader.join(5_000)
        }
        errors.toList() shouldBe emptyList()
    }
})
