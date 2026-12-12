package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import xdl.lsp.internal.Uris
import java.io.File

/**
 * The open spelling that [DocumentStore.byCanonical] gives for a file after one of its two open spellings is removed
 * (see [DocumentStore.remove]).
 */
class DocumentStoreSpec : FunSpec({

    fun doc(uri: String) = Document(uri, "xdls", 1, "record R {\n}\n")

    /** Two spellings of the URI of a file on disk, the second with a `/./` segment. */
    fun twoSpellingsOf(ws: File): Pair<String, String> {
        val file = File(ws, "s.xdls").apply { writeText("record R {\n}\n") }
        val uriA = file.toPath().toUri().toString()
        val uriB = uriA.substringBeforeLast("/") + "/./" + uriA.substringAfterLast("/")
        check(Uris.canonicalUri(uriB) == Uris.canonicalUri(uriA)) {
            "precondition: '$uriA' and '$uriB' must share one canonical identity"
        }
        return uriA to uriB
    }

    test("removing a spelling the mapping does NOT currently hold repoints to the still-open twin") {
        val (uriA, uriB) = twoSpellingsOf(tempdir().realpathed())
        val canonical = Uris.canonicalUri(uriA)
        val store = DocumentStore()
        store.put(doc(uriA))
        store.put(doc(uriB)) // the canonical mapping names `uriB`

        store.remove(uriA)

        store.byCanonical(canonical) shouldBe uriB
    }

    test("removing the spelling the mapping currently holds repoints to the surviving twin") {
        val (uriA, uriB) = twoSpellingsOf(tempdir().realpathed())
        val canonical = Uris.canonicalUri(uriA)
        val store = DocumentStore()
        store.put(doc(uriA))
        store.put(doc(uriB)) // the canonical mapping names `uriB`

        store.remove(uriB)

        store.byCanonical(canonical) shouldBe uriA
    }

    test("removing the last open spelling clears the canonical mapping") {
        val (uriA, _) = twoSpellingsOf(tempdir().realpathed())
        val canonical = Uris.canonicalUri(uriA)
        val store = DocumentStore()
        store.put(doc(uriA))

        store.remove(uriA)

        store.byCanonical(canonical).shouldBeNull()
    }
})
