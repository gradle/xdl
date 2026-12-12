package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.Provenance
import xdl.eval.ProvenanceSpan
import xdl.eval.RemovedItem
import xdl.eval.WindowClip

/**
 * The tree that [EffectiveViewSpans.directChildrenOf], [EffectiveViewSpans.ownerOf] and [EffectiveViewSpans.at] read
 * from a flat list of [ProvenanceSpan]s, by the containment and the order of their ranges. Each test generates a
 * tree, flattens it into spans and checks that the reads give that tree back. The trees have a random depth and
 * breadth, with removed, window and poison spans among the siblings.
 *
 * The spec also checks that [EffectiveViewSpans.contributionSites] gives no site twice, over origins drawn from a
 * small pool, so that siblings repeat them.
 */
class EffectiveViewSpansPropertySpec : FunSpec({

    test("directChildrenOf returns exactly the constructed direct children, in order") {
        checkAll(200, arbForest) { forest ->
            val built = build(forest)
            for ((property, expectedChildren) in built.propertyChildren) {
                EffectiveViewSpans.directChildrenOf(built.spans, property) shouldBe expectedChildren
            }
        }
    }

    test("ownerOf resolves each container back to the composed property that constructed it") {
        checkAll(200, arbForest) { forest ->
            val built = build(forest)
            for ((container, owner) in built.owners) {
                EffectiveViewSpans.ownerOf(built.spans, container) shouldBe owner
            }
        }
    }

    test("at() is innermost-first: a span's own reserved offset returns itself then exactly its ancestor chain") {
        checkAll(200, arbForest) { forest ->
            val built = build(forest)
            for (probe in built.probes) {
                EffectiveViewSpans.at(built.spans, probe.offset) shouldBe listOf(probe.self) + probe.ancestors
            }
        }
    }

    test("contributionSites never yields a duplicate (uri, start) pair") {
        checkAll(200, arbForest) { forest ->
            val built = build(forest)
            for ((property, _) in built.propertyChildren) {
                val sites = EffectiveViewSpans.contributionSites(built.spans, property, SOURCE_URI, ::resolveLocation)
                val keys = sites.map { it.uri to it.range.start }
                keys.toSet().size shouldBe keys.size
            }
        }
    }
})

// region Tree spec
// The structure of a tree of spans, which `build` flattens into spans while it records the parent of each.
//
// Deliberate: the tests do not derive the parents from the flattened spans, which would repeat the functions under
// test.

private const val SOURCE_URI = "file:///ws/app.gradle.xdl"
private const val MAX_DEPTH = 2

private data class PropertySpecNode(val composed: Boolean, val children: List<ChildSpecNode>)

private sealed class ChildSpecNode
private data class ContainerSpecNode(
    val isEntry: Boolean,
    val origin: CompositionOrigin,
    val op: CompositionOp,
    val configRange: Pair<Int, Int>,
    val nested: List<PropertySpecNode>,
) : ChildSpecNode()
private data class RemovedSpecNode(val items: List<RemovedItemSpec>) : ChildSpecNode()
private data object WindowSpecNode : ChildSpecNode()
private data object PoisonSpecNode : ChildSpecNode()
private data class RemovedItemSpec(val display: String, val removedBy: CompositionOrigin, val addedBy: CompositionOrigin)

private fun resolveLocation(documentName: String, loc: Int, endLoc: Int): Location =
    Location(documentName, Range(Position(0, loc), Position(0, endLoc)))
// endregion

// region Generators
// A container spends one level of depth on its nested properties, and a property spends none, so the depth bounds
// only the nesting of elements and entries. `originPool` and `configRangePool` are small, so that siblings repeat an
// origin and a site, without which the test of `contributionSites` checks nothing.
//
// Deliberate: each generator takes the depth left as a parameter, and does not use `Arb.recursive`, which this version
// of kotest-property does not have.

private val originPool: List<CompositionOrigin> = listOf(
    CompositionOrigin.Config,
    CompositionOrigin.Contribution("ruleA.xdls", "settings", rank = 0, loc = 10, endLoc = 20),
    CompositionOrigin.Contribution("ruleB.xdls", "plugin", rank = 1, loc = 30, endLoc = 40),
)
private val arbOrigin: Arb<CompositionOrigin> = Arb.element(originPool)

private val configRangePool: List<Pair<Int, Int>> = listOf(0 to 5, 100 to 105, 200 to 205)
private val arbConfigRange: Arb<Pair<Int, Int>> = Arb.element(configRangePool)

private val arbRemovedItemSpec: Arb<RemovedItemSpec> = Arb.bind(
    Arb.element(listOf("a", "b", "c")), arbOrigin, arbOrigin,
) { display, removedBy, addedBy -> RemovedItemSpec(display, removedBy, addedBy) }

private val arbLeaf: Arb<ChildSpecNode> = Arb.choice(
    Arb.list(arbRemovedItemSpec, 0..2).map { RemovedSpecNode(it) },
    Arb.constant(WindowSpecNode),
    Arb.constant(PoisonSpecNode),
)

private fun arbChild(depth: Int): Arb<ChildSpecNode> =
    if (depth <= 0) arbLeaf else Arb.choice(arbLeaf, arbContainer(depth))

private fun arbContainer(depth: Int): Arb<ChildSpecNode> = Arb.bind(
    Arb.boolean(), arbOrigin, Arb.enum<CompositionOp>(), arbConfigRange, Arb.list(arbProperty(depth - 1), 0..2),
) { isEntry, origin, op, configRange, nested -> ContainerSpecNode(isEntry, origin, op, configRange, nested) }

private fun arbProperty(depth: Int): Arb<PropertySpecNode> = Arb.bind(
    Arb.boolean(), Arb.list(arbChild(depth), 0..3),
) { composed, children -> PropertySpecNode(composed, if (composed) children else emptyList()) }

private val arbForest: Arb<List<PropertySpecNode>> = Arb.list(arbProperty(MAX_DEPTH), 1..4)
// endregion

// region Flattening
// The spans of a generated tree, with the children, the owners and the ancestors that the tests assert.

/**
 * The span of a container, set when its range is known. The spans nested in a container name it as an ancestor
 * before its end is known. Every other span is one unit wide, and is known when it is built.
 */
private class SpanSlot {
    var value: ProvenanceSpan? = null
}

/**
 * A probe at [offset], the start of [self], where [EffectiveViewSpans.at] gives [self] and then [ancestors], innermost
 * first.
 */
private data class SpanProbe(val offset: Int, val self: ProvenanceSpan, val ancestors: List<ProvenanceSpan>)

/** The spans of a generated tree, with what the tests assert of each read of them. */
private data class Built(
    val spans: List<ProvenanceSpan>,
    /** Each property span with its direct children, none for a property that is not composed. */
    val propertyChildren: List<Pair<ProvenanceSpan.Property, List<ProvenanceSpan>>>,
    val owners: List<Pair<ProvenanceSpan, ProvenanceSpan.Property>>,
    val probes: List<SpanProbe>,
)

/**
 * The spans of [forest], each at offsets that increase and that no other span uses. The range of a container holds
 * every span built while it is open, so the containment of the ranges is the tree of [forest].
 *
 * A [ProvenanceSpan.Property] is not a container (see [EffectiveViewSpans.directChildrenOf]). It is one unit wide,
 * and its children follow it as siblings. A [ContainerSpecNode] takes one unit before its nested spans, so that its
 * start belongs to it only, and one after, so that no two containers end at one offset.
 */
private fun build(forest: List<PropertySpecNode>): Built {
    var pos = 0
    val allSpans = mutableListOf<ProvenanceSpan>()
    val propertyChildren = mutableListOf<Pair<ProvenanceSpan.Property, List<ProvenanceSpan>>>()
    val owners = mutableListOf<Pair<ProvenanceSpan, ProvenanceSpan.Property>>()
    val probeDrafts = mutableListOf<Triple<Int, SpanSlot, List<SpanSlot>>>()

    fun renderProperty(spec: PropertySpecNode, ancestors: List<SpanSlot>) {
        val pstart = pos
        pos += 1
        val propSpan = ProvenanceSpan.Property(pstart, pos, if (spec.composed) Provenance.Composed else Provenance.Config)
        allSpans += propSpan
        probeDrafts += Triple(pstart, SpanSlot().apply { value = propSpan }, ancestors.asReversed())

        val childSpans = mutableListOf<ProvenanceSpan>()
        for (child in spec.children) {
            when (child) {
                is ContainerSpecNode -> {
                    val cstart = pos
                    pos += 1 // the unit at the container's start
                    val containerSlot = SpanSlot()
                    probeDrafts += Triple(cstart, containerSlot, ancestors.asReversed())
                    for (nested in child.nested) renderProperty(nested, ancestors + containerSlot)
                    pos += 1 // the unit at the container's end
                    val cend = pos
                    val sourceLoc = if (child.origin == CompositionOrigin.Config) child.configRange.first else -1
                    val sourceEndLoc = if (child.origin == CompositionOrigin.Config) child.configRange.second else -1
                    val span: ProvenanceSpan = if (child.isEntry) {
                        ProvenanceSpan.Entry(cstart, cend, child.origin, child.op, sourceLoc = sourceLoc, sourceEndLoc = sourceEndLoc)
                    } else {
                        ProvenanceSpan.Element(cstart, cend, child.origin, child.op, sourceLoc = sourceLoc, sourceEndLoc = sourceEndLoc)
                    }
                    allSpans += span
                    containerSlot.value = span
                    childSpans += span
                    owners += span to propSpan
                }
                is RemovedSpecNode -> {
                    val lstart = pos
                    pos += 1
                    val span = ProvenanceSpan.Removed(lstart, pos, child.items.map { RemovedItem(it.display, it.removedBy, it.addedBy) })
                    allSpans += span
                    childSpans += span
                    probeDrafts += Triple(lstart, SpanSlot().apply { value = span }, ancestors.asReversed())
                }
                WindowSpecNode -> {
                    val lstart = pos
                    pos += 1
                    val span = ProvenanceSpan.Window(lstart, pos, WindowClip(null, 0, null, 0))
                    allSpans += span
                    childSpans += span
                    probeDrafts += Triple(lstart, SpanSlot().apply { value = span }, ancestors.asReversed())
                }
                PoisonSpecNode -> {
                    val lstart = pos
                    pos += 1
                    val span = ProvenanceSpan.Poison(lstart, pos, "omitted", emptyList(), "detail", emptyList())
                    allSpans += span
                    childSpans += span
                    probeDrafts += Triple(lstart, SpanSlot().apply { value = span }, ancestors.asReversed())
                }
            }
        }
        propertyChildren += propSpan to childSpans
    }

    for (node in forest) renderProperty(node, emptyList())

    val probes = probeDrafts.map { (offset, self, ancestors) -> SpanProbe(offset, self.value!!, ancestors.map { it.value!! }) }
    return Built(allSpans, propertyChildren, owners, probes)
}
// endregion
