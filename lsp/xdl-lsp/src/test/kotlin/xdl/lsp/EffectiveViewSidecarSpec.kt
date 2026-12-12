package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import xdl.eval.ActivationOrigin
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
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
 * The sidecar codec, [EffectiveViewSidecarCodec], over each [xdl.eval.ProvenanceSpan] kind, with no coordinator and
 * no renderer (`docs/specs/effective-view.md` §4).
 */
class EffectiveViewSidecarSpec : FunSpec({

    val header = EffectiveViewSidecarHeader(
        sourceUri = "file:///ws/app.gradle.xdl",
        sourceGeneration = 7,
        renderedSha256 = EffectiveViewSidecarCodec.sha256("app { name \"x\" }\n"),
        contextId = "build:root",
    )
    val renderedText = "app { name \"x\" }\n"

    test("round trip: write then read reproduces the header exactly") {
        val text = EffectiveViewSidecarCodec.write(header, emptyList())
        val doc = EffectiveViewSidecarCodec.read(text, renderedText)

        doc.shouldNotBeNull()
        doc.header shouldBe header
        doc.spans shouldBe emptyList()
    }

    test("round trip: a Property span (config provenance, no union branch)") {
        val span = ProvenanceSpan.Property(2, 6, Provenance.Config, branch = null)
        val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(span)), renderedText)

        doc.shouldNotBeNull()
        doc.spans shouldBe listOf(ProvenanceSpan.Property(2, 6, Provenance.Config, branch = null))
    }

    test("round trip: a Property span with schema-default/composed provenance and a union branch") {
        val schemaDefault = ProvenanceSpan.Property(0, 4, Provenance.SchemaDefault, branch = "String")
        val composed = ProvenanceSpan.Property(8, 12, Provenance.Composed, branch = null)
        val doc = EffectiveViewSidecarCodec.read(
            EffectiveViewSidecarCodec.write(header, listOf(schemaDefault, composed)),
            renderedText,
        )

        doc.shouldNotBeNull()
        doc.spans shouldBe listOf(
            ProvenanceSpan.Property(0, 4, Provenance.SchemaDefault, branch = "String"),
            ProvenanceSpan.Property(8, 12, Provenance.Composed, branch = null),
        )
    }

    test("round trip: a Property span with UserDefault provenance reconstructs its ScopeKey") {
        val provenance = Provenance.UserDefault(
            source = ScopeKey.Root("javaLib"),
            documentName = "settings.gradle.xdl",
            loc = 5,
            endLoc = 12,
            layer = "settings",
        )
        val span = ProvenanceSpan.Property(20, 27, provenance, branch = null)
        val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(span)), renderedText)

        doc.shouldNotBeNull()
        doc.spans shouldBe listOf(ProvenanceSpan.Property(20, 27, provenance, branch = null))
    }

    test("round trip: every ScopeKey variant (root, extension, trait intersection, record)") {
        // The members are out of alphabetical order, which a codec that loses the order would change.
        val written = TraitMembers.of(QName(listOf("pkg", "Testable")), QName(listOf("pkg", "Component")))
        val scopes = listOf(
            ScopeKey.Root("javaLib"),
            ScopeKey.Extension("checkstyle"),
            ScopeKey.Trait(written),
            ScopeKey.Record(QName(listOf("pkg", "Library"))),
        )
        val spans = scopes.mapIndexed { i, scope ->
            ProvenanceSpan.Property(
                i * 10, i * 10 + 4,
                Provenance.UserDefault(scope, "settings.gradle.xdl", i, i + 1, "settings"),
                branch = null,
            )
        }
        val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, spans), renderedText)

        doc.shouldNotBeNull()
        val sources = doc.spans.map { (it as ProvenanceSpan.Property).provenance }
            .map { (it as Provenance.UserDefault).source }
        sources shouldBe scopes
        // The equality of keys ignores the order of members, so the test reads the written order apart.
        (sources[2] as ScopeKey.Trait).members shouldBe written
    }

    test("round trip: an Element span (composed list)") {
        val origin = CompositionOrigin.Contribution("settings.gradle.xdl", "settings", rank = 2, loc = 3, endLoc = 9)
        val span = ProvenanceSpan.Element(4, 15, origin, CompositionOp.APPEND)
        val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(span)), renderedText)

        doc.shouldNotBeNull()
        doc.spans shouldBe listOf(ProvenanceSpan.Element(4, 15, origin, CompositionOp.APPEND))
    }

    test("round trip: an Entry span with overrides/agrees (composed map)") {
        val origin = CompositionOrigin.Config
        val overrides = listOf(CompositionOrigin.Contribution("plugin-a.xdl", "plugin", rank = 1))
        val agrees = listOf(CompositionOrigin.Contribution("plugin-b.xdl", "plugin", rank = 0))
        val span = ProvenanceSpan.Entry(6, 20, origin, CompositionOp.PUT, overrides, agrees)
        val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(span)), renderedText)

        doc.shouldNotBeNull()
        doc.spans shouldBe listOf(ProvenanceSpan.Entry(6, 20, origin, CompositionOp.PUT, overrides, agrees))
    }

    context("sourceLoc and sourceEndLoc") {
        // See `docs/specs/effective-view.md` §3.5.

        test("round trip: a Property span with a real sourceLoc/sourceEndLoc (config-provenance, top-level frame)") {
            val span = ProvenanceSpan.Property(2, 6, Provenance.Config, branch = null, sourceLoc = 40, sourceEndLoc = 44)
            val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(span)), renderedText)

            doc.shouldNotBeNull()
            doc.spans shouldBe listOf(ProvenanceSpan.Property(2, 6, Provenance.Config, branch = null, sourceLoc = 40, sourceEndLoc = 44))
        }

        test("round trip: an Element/Entry span with a real sourceLoc/sourceEndLoc (config origin)") {
            val elementSpan = ProvenanceSpan.Element(4, 15, CompositionOrigin.Config, CompositionOp.APPEND, sourceLoc = 100, sourceEndLoc = 107)
            val entrySpan = ProvenanceSpan.Entry(6, 20, CompositionOrigin.Config, CompositionOp.PUT, sourceLoc = 200, sourceEndLoc = 205)
            val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(elementSpan, entrySpan)), renderedText)

            doc.shouldNotBeNull()
            doc.spans shouldBe listOf(
                ProvenanceSpan.Element(4, 15, CompositionOrigin.Config, CompositionOp.APPEND, sourceLoc = 100, sourceEndLoc = 107),
                ProvenanceSpan.Entry(6, 20, CompositionOrigin.Config, CompositionOp.PUT, sourceLoc = 200, sourceEndLoc = 205),
            )
        }

        test("round trip: Property/Element/Entry spans default sourceLoc/sourceEndLoc to -1 when absent (rule-frame / Contribution origin)") {
            val propertySpan = ProvenanceSpan.Property(2, 6, Provenance.Config, branch = null)
            val elementSpan = ProvenanceSpan.Element(4, 15, CompositionOrigin.Contribution("s.xdl", "settings", rank = 0), CompositionOp.APPEND)
            val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(propertySpan, elementSpan)), renderedText)

            doc.shouldNotBeNull()
            val readProperty = doc.spans[0] as ProvenanceSpan.Property
            readProperty.sourceLoc shouldBe -1
            readProperty.sourceEndLoc shouldBe -1
            val readElement = doc.spans[1] as ProvenanceSpan.Element
            readElement.sourceLoc shouldBe -1
            readElement.sourceEndLoc shouldBe -1
        }

        test("read tolerates a sidecar written before sourceLoc/sourceEndLoc existed (additive field, formatVersion unchanged)") {
            // A sidecar of an older writer, with no `sourceLoc` and no `sourceEndLoc` keys, which the reader reads as
            // `-1`. Such a sidecar stays on disk until a command writes the view again (`docs/specs/effective-view.md`
            // §2), and it has the current format version.
            val span = ProvenanceSpan.Property(2, 6, Provenance.Config, branch = null, sourceLoc = 40, sourceEndLoc = 44)
            val text = EffectiveViewSidecarCodec.write(header, listOf(span))
            val root = Json.parse(text) as Json.Obj
            val spans = root["spans"] as Json.Arr
            val spanObj = spans.items.single() as Json.Obj
            val strippedSpanObj = Json.Obj(spanObj.entries.filterNot { it.first == "sourceLoc" || it.first == "sourceEndLoc" })
            val withoutSourceFields = root.replacing("spans", Json.Arr(listOf(strippedSpanObj))).render()

            val doc = EffectiveViewSidecarCodec.read(withoutSourceFields, renderedText)

            doc.shouldNotBeNull()
            val readProperty = doc.spans.single() as ProvenanceSpan.Property
            readProperty.sourceLoc shouldBe -1
            readProperty.sourceEndLoc shouldBe -1
        }
    }

    test("round trip: a Removed span") {
        val removedBy = CompositionOrigin.Contribution("settings.gradle.xdl", "settings", rank = 0)
        val addedBy = CompositionOrigin.Contribution("plugin-a.xdl", "plugin", rank = 0)
        val span = ProvenanceSpan.Removed(0, 1, listOf(RemovedItem("\"dropped\"", removedBy, addedBy)))
        val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(span)), renderedText)

        doc.shouldNotBeNull()
        doc.spans shouldBe listOf(ProvenanceSpan.Removed(0, 1, listOf(RemovedItem("\"dropped\"", removedBy, addedBy))))
    }

    test("round trip: a Window span, including the null-origin (unclipped side) case") {
        val floorOrigin = CompositionOrigin.Contribution("plugin-b.xdl", "plugin", rank = 3)
        val clip = WindowClip(floorOrigin = floorOrigin, unobservedBelow = 1, lockOrigin = null, unobservedAbove = 0)
        val span = ProvenanceSpan.Window(0, 1, clip)
        val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(span)), renderedText)

        doc.shouldNotBeNull()
        doc.spans shouldBe listOf(ProvenanceSpan.Window(0, 1, clip))
    }

    test("round trip: a Poison span, including a null documentName/valueLiteral contributor") {
        val contributors = listOf(
            PoisonContributor("com.example:plugin-a:1.0 = \"from-a\"", "plugin-a.xdl", 1, 5, "\"from-a\""),
            PoisonContributor("com.example.plugin (plugin defaults)", documentName = null),
        )
        val span = ProvenanceSpan.Poison(0, 1, "version", contributors, "incomparable — neither depends on the other", listOf("own-value"))
        val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(span)), renderedText)

        doc.shouldNotBeNull()
        doc.spans shouldBe listOf(
            ProvenanceSpan.Poison(0, 1, "version", contributors, "incomparable — neither depends on the other", listOf("own-value")),
        )
    }

    context("ProvenanceSpan.Extension") {
        test("round trip: an Extension span with a config site and no rule activators") {
            val span = ProvenanceSpan.Extension(4, 13, configLoc = 20, configEndLoc = 29, activators = emptyList())
            val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(span)), renderedText)

            doc.shouldNotBeNull()
            doc.spans shouldBe listOf(ProvenanceSpan.Extension(4, 13, configLoc = 20, configEndLoc = 29, activators = emptyList()))
        }

        test("round trip: an Extension span with no config site and several rule activators, in order") {
            val activators = listOf(
                ActivationOrigin("settings.gradle.xdl", loc = 10, endLoc = 30, layer = "settings"),
                ActivationOrigin("plugin-a.xdl", loc = 1, endLoc = 5, layer = "plugin"),
            )
            val span = ProvenanceSpan.Extension(4, 13, configLoc = -1, configEndLoc = -1, activators = activators)
            val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(span)), renderedText)

            doc.shouldNotBeNull()
            doc.spans shouldBe listOf(ProvenanceSpan.Extension(4, 13, configLoc = -1, configEndLoc = -1, activators = activators))
        }

        test("read tolerates a sidecar written before the Extension kind existed (unknown-kind skip, no format bump)") {
            // A reader older than the `extension` kind skips such a span, as it skips any unrecognized kind, which the
            // test of an unrecognized span kind checks. This test reads an `extension` span beside a known one.
            val known = ProvenanceSpan.Property(0, 4, Provenance.Config, branch = null)
            val extension = ProvenanceSpan.Extension(9, 18, configLoc = 1, configEndLoc = 2)
            val doc = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, listOf(known, extension)), renderedText)

            doc.shouldNotBeNull()
            doc.spans shouldBe listOf(
                ProvenanceSpan.Property(0, 4, Provenance.Config, branch = null),
                ProvenanceSpan.Extension(9, 18, configLoc = 1, configEndLoc = 2),
            )
        }
    }

    context("corruption and forward compatibility") {
        test("read returns null when renderedSha256 does not match the actual rendered text") {
            val text = EffectiveViewSidecarCodec.write(header, emptyList())
            EffectiveViewSidecarCodec.read(text, "app { name \"DIFFERENT\" }\n").shouldBeNull()
        }

        test("read returns null for an unrecognized formatVersion") {
            val futureHeader = header.copy(formatVersion = EffectiveViewSidecarCodec.FORMAT_VERSION + 1)
            val text = EffectiveViewSidecarCodec.write(futureHeader, emptyList())
            EffectiveViewSidecarCodec.read(text, renderedText).shouldBeNull()
        }

        test("read returns null for malformed JSON") {
            EffectiveViewSidecarCodec.read("not json at all", renderedText).shouldBeNull()
        }

        test("read skips an unrecognized span kind but keeps the rest (forward-compat)") {
            val known = ProvenanceSpan.Property(0, 4, Provenance.Config, branch = null)
            val text = EffectiveViewSidecarCodec.write(header, listOf(known))
            // A span of an unrecognized kind, such as a later writer may add.
            val withUnknownKind = text.replaceFirst(
                "\"spans\": [\n",
                "\"spans\": [\n    {\n      \"kind\": \"fromTheFuture\",\n      \"start\": 9,\n      \"end\": 10\n    },\n",
            )

            val doc = EffectiveViewSidecarCodec.read(withUnknownKind, renderedText)

            doc.shouldNotBeNull()
            doc.spans shouldBe listOf(ProvenanceSpan.Property(0, 4, Provenance.Config, branch = null))
        }
    }
})
