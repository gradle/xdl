package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser

/**
 * [DocumentPool] checked against [Model] after each operation of a random sequence. The comparison after each
 * operation makes a failing case shrink to the first operation where the two differ.
 */
class DocumentPoolModelPropertySpec : FunSpec({

    test("DocumentPool matches an independent model over random upsert/remove/markReadOnly sequences") {
        checkAll(200, arbOpSequence) { ops ->
            val pool = DocumentPool()
            val model = Model()
            for (op in ops) {
                when (op) {
                    is Op.Upsert -> {
                        val content = contentPool[op.contentIndex]
                        pool.upsert(op.uri, content, op.readOnly, op.providerIngested)
                        model.upsert(op.uri, content, op.readOnly, op.providerIngested)
                    }
                    is Op.Remove -> {
                        pool.remove(op.uri)
                        model.remove(op.uri)
                    }
                    is Op.MarkReadOnly -> {
                        pool.markReadOnly(op.uri)
                        model.markReadOnly(op.uri)
                    }
                }
                assertMatches(pool, model)
            }
        }
    }
})

// region Fixture pool
private val uriPool = listOf("file:///a.xdls", "file:///b.xdls", "file:///c.xdls")

private val contentPool = listOf(
    "root T { t { x: Int } }\n",
    "root U { u { y: String } }\n",
    "root T { t {\n", // a body with no closing brace
    "record ??? {}\n", // a name that is not an identifier
)

/** Whether each text of [contentPool] parses, by the parser that [DocumentPool] runs. */
private val contentValidity: Map<String, Boolean> =
    contentPool.associateWith { SchemaParser.parse("probe.xdls", it) is SchemaParseResult.Valid }

private fun contentIsValid(content: String): Boolean = contentValidity.getValue(content)

// endregion

// region Ops and generator
/** An operation on the pool, which the test applies to [DocumentPool] and to [Model]. */
private sealed class Op {
    data class Upsert(val uri: String, val contentIndex: Int, val readOnly: Boolean?, val providerIngested: Boolean?) : Op()
    data class Remove(val uri: String) : Op()
    data class MarkReadOnly(val uri: String) : Op()
}

private val arbUri: Arb<String> = Arb.element(uriPool)
private val arbOptionalBool: Arb<Boolean?> = Arb.choice(Arb.constant(null), Arb.boolean())

private val arbUpsert: Arb<Op> = Arb.bind(
    arbUri, Arb.int(contentPool.indices), arbOptionalBool, arbOptionalBool,
) { uri, idx, readOnly, providerIngested -> Op.Upsert(uri, idx, readOnly, providerIngested) }
private val arbRemove: Arb<Op> = arbUri.map { Op.Remove(it) }
private val arbMarkReadOnly: Arb<Op> = arbUri.map { Op.MarkReadOnly(it) }

// Three operations in five are upserts, so that most of a sequence changes revisions and flags, while the two other
// kinds still meet each kind of upsert.
private val arbOp: Arb<Op> = Arb.choice(arbUpsert, arbUpsert, arbUpsert, arbRemove, arbMarkReadOnly)
private val arbOpSequence: Arb<List<Op>> = Arb.list(arbOp, 20..60)

// endregion

// region The independent model
private data class ModelEntry(val content: String, val readOnly: Boolean, val providerIngested: Boolean, val revision: Int)

/** The entries and the revisions of a pool by the contract of [DocumentPool], written apart from its code. */
private class Model {
    val entries = HashMap<String, ModelEntry>()
    private val removedRevision = HashMap<String, Int>()

    fun upsert(uri: String, content: String, readOnly: Boolean?, providerIngested: Boolean?) {
        val existing = entries[uri]
        val effectiveReadOnly = readOnly ?: existing?.readOnly ?: false
        val effectiveProvider = providerIngested ?: existing?.providerIngested ?: false
        if (existing != null && existing.content == content && existing.readOnly == effectiveReadOnly && existing.providerIngested == effectiveProvider) {
            return // the same text and flags
        }
        val revision = if (existing == null || existing.content != content) {
            (existing?.revision ?: removedRevision.remove(uri) ?: 0) + 1
        } else {
            existing.revision // only a flag differs
        }
        entries[uri] = ModelEntry(content, effectiveReadOnly, effectiveProvider, revision)
    }

    fun remove(uri: String) {
        entries.remove(uri)?.let { removedRevision[uri] = it.revision }
    }

    fun markReadOnly(uri: String) {
        entries[uri]?.let { if (!it.readOnly) entries[uri] = it.copy(readOnly = true) }
    }
}

private fun assertMatches(pool: DocumentPool, model: Model) {
    for (uri in uriPool) {
        val modelEntry = model.entries[uri]
        val poolEntry = pool.entry(uri)
        if (modelEntry == null) {
            pool.contains(uri) shouldBe false
            poolEntry shouldBe null
            pool.revisionOf(uri) shouldBe 0
        } else {
            pool.contains(uri) shouldBe true
            checkNotNull(poolEntry) { "model has $uri but the pool doesn't" }
            poolEntry.source shouldBe modelEntry.content
            poolEntry.readOnly shouldBe modelEntry.readOnly
            poolEntry.providerIngested shouldBe modelEntry.providerIngested
            poolEntry.revision shouldBe modelEntry.revision
            pool.revisionOf(uri) shouldBe modelEntry.revision
        }
    }
    val expectedValidUris = model.entries.filterValues { contentIsValid(it.content) }.keys
    pool.parsedSchemas().map { it.uri }.toSet() shouldBe expectedValidUris
}

// endregion
