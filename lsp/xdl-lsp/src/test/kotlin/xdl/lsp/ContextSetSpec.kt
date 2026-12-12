package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import xdl.eval.QName
import xdl.lsp.internal.Uris

/**
 * A [ContextSet] with no manifest, whose fallback context is the home of every document, and the rebuild of a
 * [SchemaContext] into its [Universe] from the inputs that [Universe.build] describes.
 */
class ContextSetSpec : FunSpec({

    fun root(n: String) = "root $n {\n  ${n.lowercase()} {\n  }\n}\n"

    test("home routes every uri to the fallback context") {
        val contexts = ContextSet(DocumentPool())
        contexts.home("file:///a/b/settings.gradle.xdl") shouldBeSameInstanceAs contexts.fallback
        contexts.home("file:///x.xdls") shouldBeSameInstanceAs contexts.fallback
        contexts.home("file:///unrelated.txt") shouldBeSameInstanceAs contexts.fallback
        contexts.all() shouldBe listOf(contexts.fallback)
        contexts.fallback.id shouldBe ContextSet.FALLBACK_ID
    }

    test("rebuild derives registry from current-valid parses and index from sticky last-valid") {
        val pool = DocumentPool()
        val context = ContextSet(pool).fallback
        pool.upsert("file:///s.xdls", root("S"))
        context.rebuild()
        context.universe.registry.resolveRoot("s")?.qname shouldBe QName(listOf("S"))
        context.universe.index.findRoot(QName(listOf("S")))?.uri shouldBe "file:///s.xdls"

        // A revision that does not parse, as in the middle of an edit.
        pool.upsert("file:///s.xdls", "root {")
        context.rebuild()
        context.universe.registry.resolveRoot("s") shouldBe null
        context.universe.index.findRoot(QName(listOf("S")))?.uri shouldBe "file:///s.xdls"
    }

    test("a failed registry build swaps in the empty-registry sentinel and reports the R-error") {
        val pool = DocumentPool()
        val context = ContextSet(pool).fallback
        pool.upsert("file:///ok.xdls", root("Dup"))
        pool.upsert("file:///dup.xdls", root("Dup"))  // a second declaration of `Dup`
        context.rebuild()

        context.universe.registry.resolveRoot("dup") shouldBe null
        val diags = context.schemaDiagnostics()
        diags.keys shouldBe setOf("file:///ok.xdls", "file:///dup.xdls")
        diags.values.count { it.isNotEmpty() } shouldBe 1
    }

    test("schemaDiagnostics seeds an empty list per clean schema and carries parse errors") {
        val pool = DocumentPool()
        val context = ContextSet(pool).fallback
        pool.upsert("file:///clean.xdls", root("Clean"))
        pool.upsert("file:///broken.xdls", "root {")
        context.rebuild()

        val diags = context.schemaDiagnostics()
        diags.getValue("file:///clean.xdls") shouldBe emptyList()
        diags.getValue("file:///broken.xdls").size shouldBe 1
    }

    test("universe, fingerprint and membersSnapshot are always mutually consistent after rebuild") {
        // The three come from one snapshot (see `Rebuilt` in `ContextSet.kt`).
        val pool = DocumentPool()
        val context = ContextSet(pool).fallback
        val s1 = Uris.canonicalUri("file:///s1.xdls")
        val s2 = Uris.canonicalUri("file:///s2.xdls")

        pool.upsert(s1, root("S1"))
        context.rebuild()
        context.currentFingerprint()?.map { it.first } shouldBe context.membersSnapshot()
        context.membersSnapshot() shouldBe listOf(s1)
        context.universe.registry.resolveRoot("s1")?.qname shouldBe QName(listOf("S1"))
        context.universe.registry.resolveRoot("s2") shouldBe null

        pool.upsert(s2, root("S2"))
        context.rebuild()
        context.currentFingerprint()?.map { it.first } shouldBe context.membersSnapshot()
        context.membersSnapshot() shouldBe listOf(s1, s2)
        context.universe.registry.resolveRoot("s1")?.qname shouldBe QName(listOf("S1"))
        context.universe.registry.resolveRoot("s2")?.qname shouldBe QName(listOf("S2"))
    }
})
