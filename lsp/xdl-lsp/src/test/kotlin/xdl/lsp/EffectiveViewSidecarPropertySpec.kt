package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.of
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.printableAscii
import io.kotest.property.arbitrary.set
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import xdl.eval.ActivationOrigin
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.DeclarationSite
import xdl.eval.PoisonContributor
import xdl.eval.Provenance
import xdl.eval.ProvenanceSpan
import xdl.eval.QName
import xdl.eval.RemovedItem
import xdl.eval.ScopeKey
import xdl.eval.TraitMembers
import xdl.eval.WindowClip
import xdl.json.Json
import xdl.lsp.support.replacing

/**
 * The round trip of the sidecar through [EffectiveViewSidecarCodec.write] and [EffectiveViewSidecarCodec.read], over
 * generated spans of every [ProvenanceSpan] kind with every field of its payload. A field that one side of the pair
 * handles and the other does not fails this spec, though no example of [EffectiveViewSidecarSpec] builds that field.
 */
class EffectiveViewSidecarPropertySpec : FunSpec({

    test("write/read round-trips any span list exactly") {
        checkAll(200, arbSpans, arbHostileString, arbHostileString, Arb.int(), arbHostileString) {
                spans, renderedText, sourceUri, sourceGeneration, contextId ->
            val header = EffectiveViewSidecarHeader(
                sourceUri = sourceUri,
                sourceGeneration = sourceGeneration,
                renderedSha256 = EffectiveViewSidecarCodec.sha256(renderedText),
                contextId = contextId,
            )
            val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, spans), renderedText)
            doc shouldBe EffectiveViewSidecarDocument(header, spans)
        }
    }

    test("an unknown span kind among valid spans is skipped, not fatal") {
        checkAll(200, arbSpans, arbHostileString) { spans, renderedText ->
            val header = EffectiveViewSidecarHeader(
                sourceUri = "file:///ws/app.gradle.xdl",
                sourceGeneration = 1,
                renderedSha256 = EffectiveViewSidecarCodec.sha256(renderedText),
                contextId = "build:root",
            )
            val text = EffectiveViewSidecarCodec.write(header, spans)
            val root = Json.parse(text) as Json.Obj
            val spansArr = root["spans"] as Json.Arr
            val mystery = Json.Obj(listOf("kind" to Json.Str("mystery"), "start" to Json.Num(0), "end" to Json.Num(1)))
            // The unknown span is in the middle of the list, so that a reader that checks only the last element fails.
            val midpoint = spansArr.items.size / 2
            val splicedItems = spansArr.items.subList(0, midpoint) + mystery + spansArr.items.subList(midpoint, spansArr.items.size)
            val splicedText = root.replacing("spans", Json.Arr(splicedItems)).render()

            val doc = EffectiveViewSidecarCodec.read(splicedText, renderedText)

            doc.shouldNotBeNull()
            doc.spans shouldBe spans
        }
    }

    test("a corrupted rendered text makes the whole sidecar absent") {
        checkAll(200, arbSpans, arbHostileString) { spans, renderedText ->
            val header = EffectiveViewSidecarHeader(
                sourceUri = "file:///ws/app.gradle.xdl",
                sourceGeneration = 1,
                renderedSha256 = EffectiveViewSidecarCodec.sha256(renderedText),
                contextId = "build:root",
            )
            val text = EffectiveViewSidecarCodec.write(header, spans)
            // One more character makes the rendered text differ from the hash in the header.
            EffectiveViewSidecarCodec.read(text, renderedText + "x").shouldBeNull()
        }
    }
})

// region Generators
// One generator per type of payload, with an argument for each field of the type.

/**
 * A part of a [QName], with no `.`, since the codec writes a [QName] as its parts joined by `.` and splits it at each
 * `.` on read.
 */
private val arbIdent: Arb<String> = Arb.bind(
    Arb.of(('a'..'z') + ('A'..'Z') + '_'),
    Arb.list(Arb.of(('a'..'z') + ('A'..'Z') + ('0'..'9') + '_'), 0..7),
) { first, rest -> (listOf(first) + rest).joinToString("") }

private val arbQName: Arb<QName> = Arb.list(arbIdent, 1..3).map(::QName)

/** An offset, or `-1`, the value of an absent offset, such as the default of [ProvenanceSpan.Property.sourceLoc]. */
private val arbOffset: Arb<Int> = Arb.int(-1..100_000)

/**
 * Characters that the JSON writer escapes (`"`, `\`, `\n`, `\r`, `\t` and three control characters below `0x20`), and
 * two characters outside ASCII, `é` and `日`, of the kind that a document name, a label or a detail can hold.
 */
private val hostileCodepoints: Arb<Codepoint> = Arb.of(
    listOf('"', '\\', '\n', '\r', '\t', '\u0000', '\u0007', '\u001f', '\u00e9', '\u65e5').map { Codepoint(it.code) },
)
private val arbHostileString: Arb<String> = Arb.string(0..10, Arb.choice(Codepoint.printableAscii(), hostileCodepoints))

private val arbScopeKey: Arb<ScopeKey> = Arb.choice(
    arbHostileString.map { ScopeKey.Root(it) },
    arbHostileString.map { ScopeKey.Extension(it) },
    Arb.set(arbQName, 1..3).map { ScopeKey.Trait(TraitMembers.of(it.toList())) },
    arbQName.map { ScopeKey.Record(it) },
)

private val arbCompositionOrigin: Arb<CompositionOrigin> = Arb.choice(
    Arb.constant(CompositionOrigin.Config),
    Arb.bind(
        arbHostileString,
        arbHostileString,
        arbOffset,
        arbScopeKey.orNull(0.4),
        arbOffset,
        arbOffset,
        arbHostileString.orNull(0.4),
    ) { documentName, layer, rank, scope, loc, endLoc, preset ->
        CompositionOrigin.Contribution(documentName, layer, rank, scope, loc, endLoc, preset)
    },
)

private val arbProvenance: Arb<Provenance> = Arb.choice(
    Arb.constant(Provenance.SchemaDefault),
    Arb.constant(Provenance.Config),
    Arb.constant(Provenance.Composed),
    Arb.bind(
        arbScopeKey, arbHostileString, arbOffset, arbOffset, arbHostileString,
    ) { source, documentName, loc, endLoc, layer -> Provenance.UserDefault(source, documentName, loc, endLoc, layer) },
    Arb.bind(
        arbHostileString, arbScopeKey, arbHostileString, arbOffset, arbOffset, arbHostileString,
    ) { name, source, documentName, loc, endLoc, layer -> Provenance.Preset(name, source, documentName, loc, endLoc, layer) },
)

private val arbCompositionOp: Arb<CompositionOp> = Arb.enum()

private val arbWindowClip: Arb<WindowClip> = Arb.bind(
    arbCompositionOrigin.orNull(0.4),
    arbOffset,
    arbCompositionOrigin.orNull(0.4),
    arbOffset,
) { floorOrigin, unobservedBelow, lockOrigin, unobservedAbove ->
    WindowClip(floorOrigin, unobservedBelow, lockOrigin, unobservedAbove)
}

private val arbPoisonContributor: Arb<PoisonContributor> = Arb.bind(
    arbHostileString,
    arbHostileString.orNull(0.4),
    arbOffset,
    arbOffset,
    arbHostileString.orNull(0.4),
) { label, documentName, loc, endLoc, valueLiteral -> PoisonContributor(label, documentName, loc, endLoc, valueLiteral) }

private val arbActivationOrigin: Arb<ActivationOrigin> = Arb.bind(
    arbHostileString, arbOffset, arbOffset, arbHostileString,
) { documentName, loc, endLoc, layer -> ActivationOrigin(documentName, loc, endLoc, layer) }

private val arbDeclarationSite: Arb<DeclarationSite> = Arb.bind(
    arbHostileString, arbOffset, arbOffset,
) { documentName, loc, endLoc -> DeclarationSite(documentName, loc, endLoc) }

private val arbRemovedItem: Arb<RemovedItem> = Arb.bind(
    arbHostileString, arbCompositionOrigin, arbCompositionOrigin,
) { display, removedBy, addedBy -> RemovedItem(display, removedBy, addedBy) }
// endregion

// region The seven ProvenanceSpan kinds
private val arbPropertySpan: Arb<ProvenanceSpan> = Arb.bind(
    arbOffset, arbOffset, arbProvenance, arbHostileString.orNull(0.4), arbOffset, arbOffset,
    arbDeclarationSite.orNull(0.4),
) { start, end, provenance, branch, sourceLoc, sourceEndLoc, declaration ->
    ProvenanceSpan.Property(start, end, provenance, branch, sourceLoc, sourceEndLoc, declaration)
}

private val arbElementSpan: Arb<ProvenanceSpan> = Arb.bind(
    arbOffset, arbOffset, arbCompositionOrigin, arbCompositionOp, arbOffset, arbOffset,
) { start, end, origin, op, sourceLoc, sourceEndLoc ->
    ProvenanceSpan.Element(start, end, origin, op, sourceLoc, sourceEndLoc)
}

private val arbEntrySpan: Arb<ProvenanceSpan> = Arb.bind(
    arbOffset, arbOffset, arbCompositionOrigin, arbCompositionOp,
    Arb.list(arbCompositionOrigin, 0..3), Arb.list(arbCompositionOrigin, 0..3),
    arbOffset, arbOffset,
) { start, end, origin, op, overrides, agrees, sourceLoc, sourceEndLoc ->
    ProvenanceSpan.Entry(start, end, origin, op, overrides, agrees, sourceLoc, sourceEndLoc)
}

private val arbRemovedSpan: Arb<ProvenanceSpan> = Arb.bind(
    arbOffset, arbOffset, Arb.list(arbRemovedItem, 0..3),
) { start, end, items -> ProvenanceSpan.Removed(start, end, items) }

private val arbWindowSpan: Arb<ProvenanceSpan> = Arb.bind(
    arbOffset, arbOffset, arbWindowClip,
) { start, end, clip -> ProvenanceSpan.Window(start, end, clip) }

private val arbExtensionSpan: Arb<ProvenanceSpan> = Arb.bind(
    arbOffset, arbOffset, arbOffset, arbOffset, Arb.list(arbActivationOrigin, 0..3), arbDeclarationSite.orNull(0.4),
) { start, end, configLoc, configEndLoc, activators, declaration ->
    ProvenanceSpan.Extension(start, end, configLoc, configEndLoc, activators, declaration)
}

private val arbPoisonSpan: Arb<ProvenanceSpan> = Arb.bind(
    arbOffset, arbOffset, arbHostileString, Arb.list(arbPoisonContributor, 0..3), arbHostileString, Arb.list(arbHostileString, 0..3),
) { start, end, omitted, contributors, detail, escapes -> ProvenanceSpan.Poison(start, end, omitted, contributors, detail, escapes) }

private val arbSpan: Arb<ProvenanceSpan> = Arb.choice(
    arbPropertySpan, arbElementSpan, arbEntrySpan, arbRemovedSpan, arbWindowSpan, arbExtensionSpan, arbPoisonSpan,
)

private val arbSpans: Arb<List<ProvenanceSpan>> = Arb.list(arbSpan, 0..12)
// endregion
