package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Range
import xdl.eval.ActivationOrigin
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.PoisonContributor
import xdl.eval.Provenance
import xdl.eval.ProvenanceSpan
import xdl.eval.RemovedItem
import xdl.eval.ScopeKey
import xdl.eval.WindowClip

/**
 * The reads of [EffectiveViewSpans] over hand-built [ProvenanceSpan]s, with no coordinator and no sidecar file: the
 * spans at an offset, the text of a hover, and the origin that a value navigates to (`docs/specs/effective-view.md`
 * §5). [EffectiveViewSurfacesSpec] runs them through the coordinator.
 */
class EffectiveViewSpansSpec : FunSpec({

    val contributionOrigin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0, loc = 40, endLoc = 43)

    test("at() finds every span whose [start, end) contains the cursor, including shared-anchor spans") {
        val removed = ProvenanceSpan.Removed(10, 11, listOf(RemovedItem("\"a\"", CompositionOrigin.Config, CompositionOrigin.Config)))
        val window = ProvenanceSpan.Window(10, 11, WindowClip(contributionOrigin, 1, null, 0))
        val poison = ProvenanceSpan.Poison(10, 11, "k", listOf(PoisonContributor("a"), PoisonContributor("b")), "incomparable")
        val unrelated = ProvenanceSpan.Property(20, 24, Provenance.Config, null)

        val hitsAtAnchor = EffectiveViewSpans.at(listOf(removed, window, poison, unrelated), 10)
        hitsAtAnchor shouldContainExactly listOf(removed, window, poison)

        EffectiveViewSpans.at(listOf(removed, window, poison, unrelated), 22) shouldContainExactly listOf(unrelated)
        EffectiveViewSpans.at(listOf(removed, window, poison, unrelated), 11).shouldBeEmpty() // end is exclusive
        EffectiveViewSpans.at(listOf(removed, window, poison, unrelated), 99).shouldBeEmpty()
    }

    test("render() is null for no spans") {
        EffectiveViewSpans.render(emptyList()).shouldBeNull()
    }

    test("render() of a Property span uses the dump's fuller provenance wording") {
        val span = ProvenanceSpan.Property(0, 4, Provenance.Config, null)
        EffectiveViewSpans.render(listOf(span)) shouldBe "— config"
    }

    test("render() of a Property span still shows the union branch in HOVER, even though the inlay chip dropped it (IntelliJ truncation nit)") {
        val span = ProvenanceSpan.Property(0, 4, Provenance.Config, branch = "Small")
        EffectiveViewSpans.render(listOf(span)) shouldBe "— config (Small)"
    }

    test("render() of a UserDefault Property span still shows the layer in HOVER, even though the inlay chip dropped it (IntelliJ truncation nit)") {
        val provenance = Provenance.UserDefault(
            source = ScopeKey.Root("JavaLibrary"),
            documentName = "file:///ws/settings.gradle.xdl",
            loc = 0,
            endLoc = 1,
            layer = "settings",
        )
        val span = ProvenanceSpan.Property(0, 4, provenance, null)
        EffectiveViewSpans.render(listOf(span)) shouldBe "— settings default for root JavaLibrary"
    }

    test("render() of an Element span reuses EffectiveValueHover's op-verb + origin tail") {
        val span = ProvenanceSpan.Element(0, 4, contributionOrigin, CompositionOp.APPEND)
        EffectiveViewSpans.render(listOf(span)) shouldBe "— appended by `settings.gradle.xdl` (settings)"
    }

    test("render() of an Entry span includes overrides/agrees when present") {
        val span = ProvenanceSpan.Entry(
            0, 4, CompositionOrigin.Config, CompositionOp.PUT,
            overrides = listOf(contributionOrigin),
            agrees = emptyList(),
        )
        EffectiveViewSpans.render(listOf(span)) shouldBe "— put by config; overrides `settings.gradle.xdl` (settings)"
    }

    test("render() of a Removed span names every dropped item with removed-by/added-by") {
        val items = listOf(RemovedItem("\"a\"", contributionOrigin, CompositionOrigin.Config))
        EffectiveViewSpans.render(listOf(ProvenanceSpan.Removed(0, 1, items))) shouldBe
            "removed: \"a\" (removed by settings.gradle.xdl, settings; added by config)"
    }

    test("render() of a Window span reuses CompositionRendering.windowClipLines") {
        val span = ProvenanceSpan.Window(0, 1, WindowClip(contributionOrigin, 2, null, 0))
        EffectiveViewSpans.render(listOf(span)) shouldBe
            "window: floored at settings.gradle.xdl, settings ('reset') — 2 contributions below unobserved"
    }

    test("render() of a Poison span includes contributors, detail, and escapes") {
        val span = ProvenanceSpan.Poison(
            0, 1, "x",
            listOf(PoisonContributor("a = 1"), PoisonContributor("b = 2")),
            "incomparable — neither depends on the other",
            escapes = listOf("opposite-plane"),
        )
        EffectiveViewSpans.render(listOf(span)) shouldBe
            "⚠ conflicting defaults: a = 1 vs b = 2 (incomparable — neither depends on the other); escapes: opposite-plane"
    }

    test("render() joins multiple spans sharing one anchor (removed + window + poison)") {
        val removed = ProvenanceSpan.Removed(0, 1, listOf(RemovedItem("\"a\"", CompositionOrigin.Config, CompositionOrigin.Config)))
        val window = ProvenanceSpan.Window(0, 1, WindowClip(null, 0, contributionOrigin, 3))
        val text = EffectiveViewSpans.render(listOf(removed, window))
        text.shouldNotBeNull()
        text shouldBe "removed: \"a\" (removed by config; added by config)\n\n" +
            "window: locked at settings.gradle.xdl, settings ('restrict') — 3 contributions above unobserved"
    }

    fun stubResolve(documentName: String, loc: Int, endLoc: Int): Location? =
        Location(documentName, Range(org.eclipse.lsp4j.Position(0, loc), org.eclipse.lsp4j.Position(0, endLoc)))

    context("originLocation") {
        // See `docs/specs/effective-view.md` §5.

        test("originLocation resolves an Element's Contribution origin, and is null for a Config origin") {
            val elementSpan = ProvenanceSpan.Element(0, 4, contributionOrigin, CompositionOp.APPEND)
            val loc = EffectiveViewSpans.originLocation(elementSpan, ::stubResolve)
            loc.shouldNotBeNull()
            loc.uri shouldBe "file:///ws/settings.gradle.xdl"
            loc.range.start.character shouldBe 40
            loc.range.end.character shouldBe 43

            val configSpan = ProvenanceSpan.Element(0, 4, CompositionOrigin.Config, CompositionOp.APPEND)
            EffectiveViewSpans.originLocation(configSpan, ::stubResolve).shouldBeNull()
        }

        test("originLocation resolves an Entry's Contribution origin") {
            val entrySpan = ProvenanceSpan.Entry(0, 4, contributionOrigin, CompositionOp.PUT)
            EffectiveViewSpans.originLocation(entrySpan, ::stubResolve).shouldNotBeNull()
        }

        test("originLocation resolves a Poison's first contributor naming a document") {
            val contributors = listOf(
                PoisonContributor("a = 1", documentName = null),
                PoisonContributor("b = 2", documentName = "file:///ws/plugin.xdl", loc = 5, endLoc = 9),
            )
            val span = ProvenanceSpan.Poison(0, 1, "x", contributors, "incomparable")
            val loc = EffectiveViewSpans.originLocation(span, ::stubResolve)
            loc.shouldNotBeNull()
            loc.uri shouldBe "file:///ws/plugin.xdl"
        }

        test("originLocation returns null, not a crash, for a Poison whose only contributor names a document but carries no range") {
            // A contributor with a document name and no range, which `originLocation` passes to no resolver.
            val contributors = listOf(PoisonContributor("a = 1", documentName = "file:///ws/plugin-a.xdl"))
            val span = ProvenanceSpan.Poison(0, 1, "x", contributors, "incomparable")
            EffectiveViewSpans.originLocation(span, ::stubResolve).shouldBeNull()
        }

        test("originLocation skips a rangeless contributor and still resolves the next one with a real range") {
            val contributors = listOf(
                PoisonContributor("a = 1", documentName = "file:///ws/plugin-a.xdl"), // with no range
                PoisonContributor("b = 2", documentName = "file:///ws/plugin-b.xdl", loc = 5, endLoc = 9),
            )
            val span = ProvenanceSpan.Poison(0, 1, "x", contributors, "incomparable")
            val loc = EffectiveViewSpans.originLocation(span, ::stubResolve)
            loc.shouldNotBeNull()
            loc.uri shouldBe "file:///ws/plugin-b.xdl"
        }

        test("originLocation is null for Property, Removed, and Window spans (schema-goto / no single origin)") {
            EffectiveViewSpans.originLocation(ProvenanceSpan.Property(0, 1, Provenance.Config, null), ::stubResolve).shouldBeNull()
            EffectiveViewSpans.originLocation(
                ProvenanceSpan.Removed(0, 1, listOf(RemovedItem("\"a\"", CompositionOrigin.Config, CompositionOrigin.Config))),
                ::stubResolve,
            ).shouldBeNull()
            EffectiveViewSpans.originLocation(ProvenanceSpan.Window(0, 1, WindowClip(contributionOrigin, 1, null, 0)), ::stubResolve).shouldBeNull()
        }

        test("originLocation is null for an Extension span too (its sites are a references-shaped fact, not a single goto target)") {
            val span = ProvenanceSpan.Extension(0, 9, configLoc = 20, configEndLoc = 29)
            EffectiveViewSpans.originLocation(span, ::stubResolve).shouldBeNull()
        }
    }

    context("render() and extensionActivationSites over ProvenanceSpan.Extension") {
        test("render() of an Extension span lists 'activated by' lines for config and every rule activator") {
            val span = ProvenanceSpan.Extension(
                0, 9,
                configLoc = 20, configEndLoc = 29,
                activators = listOf(ActivationOrigin("settings.gradle.xdl", loc = 5, endLoc = 10, layer = "settings")),
            )
            EffectiveViewSpans.render(listOf(span)) shouldBe
                "activated by config\nactivated by settings.gradle.xdl, settings"
        }

        test("render() of a defaults-only Extension span (no config site) lists only its rule activators") {
            val span = ProvenanceSpan.Extension(
                0, 9,
                configLoc = -1, configEndLoc = -1,
                activators = listOf(ActivationOrigin("plugin-a.xdl", loc = 1, endLoc = 5, layer = "plugin")),
            )
            EffectiveViewSpans.render(listOf(span)) shouldBe "activated by plugin-a.xdl, plugin"
        }

        test("extensionActivationSites: config-only yields one 'config'-labeled site") {
            val span = ProvenanceSpan.Extension(0, 9, configLoc = 20, configEndLoc = 29, activators = emptyList())
            val sites = EffectiveViewSpans.extensionActivationSites(span, sourceUri = "file:///ws/app.gradle.xdl", resolve = ::stubResolve)
            sites.map { it.label } shouldBe listOf("config")
            sites.single().location.uri shouldBe "file:///ws/app.gradle.xdl"
        }

        test("extensionActivationSites: a single rule activator yields one doc-basename-labeled site") {
            val span = ProvenanceSpan.Extension(
                0, 9, configLoc = -1, configEndLoc = -1,
                activators = listOf(ActivationOrigin("file:///ws/settings.gradle.xdl", loc = 5, endLoc = 10, layer = "settings")),
            )
            val sites = EffectiveViewSpans.extensionActivationSites(span, sourceUri = "file:///ws/app.gradle.xdl", resolve = ::stubResolve)
            sites.map { it.label } shouldBe listOf("settings.gradle.xdl")
        }

        test("extensionActivationSites: config plus several rule activators are all retained, in order") {
            val span = ProvenanceSpan.Extension(
                0, 9, configLoc = 20, configEndLoc = 29,
                activators = listOf(
                    ActivationOrigin("file:///ws/plugin-a.xdl", loc = 1, endLoc = 5, layer = "plugin"),
                    ActivationOrigin("file:///ws/plugin-b.xdl", loc = 2, endLoc = 6, layer = "plugin"),
                ),
            )
            val sites = EffectiveViewSpans.extensionActivationSites(span, sourceUri = "file:///ws/app.gradle.xdl", resolve = ::stubResolve)
            sites.map { it.label } shouldBe listOf("config", "plugin-a.xdl", "plugin-b.xdl")
        }

        test("extensionActivationSites is empty when nothing resolves (defensive, never a crash)") {
            val span = ProvenanceSpan.Extension(0, 9, configLoc = -1, configEndLoc = -1, activators = emptyList())
            EffectiveViewSpans.extensionActivationSites(span, sourceUri = "file:///ws/app.gradle.xdl") { _, _, _ -> null }.shouldBeEmpty()
        }
    }

    context("references as a fold") {
        // The fixture is a composed list `deps` whose first element is a record with a composed list `tags` of its
        // own. The spans are in the order in which the renderer appends them (see `xdl.eval.EffectiveViewRenderer`).
        // In that order, the spans of `tags` come between `deps` and the element that holds them, and only the
        // containment of the ranges gives each element its property.

        val originDeps0 = CompositionOrigin.Contribution("file:///ws/a.xdl", "settings", rank = 0, loc = 100, endLoc = 110)
        val originTagsA = CompositionOrigin.Contribution("file:///ws/b.xdl", "settings", rank = 0, loc = 200, endLoc = 210)
        val originTagsB = CompositionOrigin.Contribution("file:///ws/c.xdl", "settings", rank = 0, loc = 300, endLoc = 310)
        val originDeps1 = CompositionOrigin.Contribution("file:///ws/d.xdl", "settings", rank = 0, loc = 400, endLoc = 410)

        val propertyDeps = ProvenanceSpan.Property(9, 13, Provenance.Composed, null)
        val propertyName0 = ProvenanceSpan.Property(20, 24, Provenance.Config, null)
        val propertyTags0 = ProvenanceSpan.Property(30, 34, Provenance.Composed, null)
        val elementTags0a = ProvenanceSpan.Element(40, 41, originTagsA, CompositionOp.APPEND)
        val elementTags0b = ProvenanceSpan.Element(42, 43, originTagsB, CompositionOp.APPEND)
        // The first element of `deps`, a record that holds the spans from offset 20 to 43.
        val elementDeps0 = ProvenanceSpan.Element(15, 50, originDeps0, CompositionOp.APPEND)
        val propertyName1 = ProvenanceSpan.Property(58, 62, Provenance.Config, null)
        val elementDeps1 = ProvenanceSpan.Element(55, 70, originDeps1, CompositionOp.APPEND)

        // `elementDeps0` follows the spans nested in it, since the renderer appends an element after its value.
        val nestedSpans = listOf(
            propertyDeps, propertyName0, propertyTags0, elementTags0a, elementTags0b, elementDeps0, propertyName1, elementDeps1,
        )

        test("directChildrenOf finds only the DIRECT elements of a composed property, never a nested sub-property's own elements") {
            EffectiveViewSpans.directChildrenOf(nestedSpans, propertyDeps) shouldContainExactly listOf(elementDeps0, elementDeps1)
            EffectiveViewSpans.directChildrenOf(nestedSpans, propertyTags0) shouldContainExactly listOf(elementTags0a, elementTags0b)
        }

        test("ownerOf resolves an Element to its OWN nearest composed property, never an outer one") {
            EffectiveViewSpans.ownerOf(nestedSpans, elementTags0a) shouldBe propertyTags0
            EffectiveViewSpans.ownerOf(nestedSpans, elementTags0b) shouldBe propertyTags0
            EffectiveViewSpans.ownerOf(nestedSpans, elementDeps0) shouldBe propertyDeps
            EffectiveViewSpans.ownerOf(nestedSpans, elementDeps1) shouldBe propertyDeps
        }

        test("composedPropertyAt resolves a cursor on a composed property's own name directly") {
            EffectiveViewSpans.composedPropertyAt(nestedSpans, 11) shouldBe propertyDeps // inside offsets 9 to 12
            EffectiveViewSpans.composedPropertyAt(nestedSpans, 32) shouldBe propertyTags0 // inside offsets 30 to 33
        }

        test("composedPropertyAt resolves a cursor inside a nested element to its OWN owning property, not the outer one") {
            EffectiveViewSpans.composedPropertyAt(nestedSpans, 40) shouldBe propertyTags0 // inside elementTags0a
            // 65 is inside `elementDeps1`, offsets 55 to 69, and outside `propertyName1`, offsets 58 to 61, where no
            // narrower span is.
            EffectiveViewSpans.composedPropertyAt(nestedSpans, 65) shouldBe propertyDeps
            // 45 is inside `elementDeps0`, offsets 15 to 49, and outside every span nested in it.
            EffectiveViewSpans.composedPropertyAt(nestedSpans, 45) shouldBe propertyDeps
        }

        test("composedPropertyAt is null at a non-composed property's own name, and at an empty position") {
            EffectiveViewSpans.composedPropertyAt(nestedSpans, 22).shouldBeNull() // on `propertyName0`
            EffectiveViewSpans.composedPropertyAt(nestedSpans, 999).shouldBeNull()
        }

        test("contributionSites returns every DIRECT child's resolvable Location, in fold order, never a nested sub-property's own sites") {
            val depsSites = EffectiveViewSpans.contributionSites(nestedSpans, propertyDeps, sourceUri = "", resolve = ::stubResolve)
            depsSites shouldContainExactly listOf(
                Location("file:///ws/a.xdl", Range(org.eclipse.lsp4j.Position(0, 100), org.eclipse.lsp4j.Position(0, 110))),
                Location("file:///ws/d.xdl", Range(org.eclipse.lsp4j.Position(0, 400), org.eclipse.lsp4j.Position(0, 410))),
            )

            val tagsSites = EffectiveViewSpans.contributionSites(nestedSpans, propertyTags0, sourceUri = "", resolve = ::stubResolve)
            tagsSites shouldContainExactly listOf(
                Location("file:///ws/b.xdl", Range(org.eclipse.lsp4j.Position(0, 200), org.eclipse.lsp4j.Position(0, 210))),
                Location("file:///ws/c.xdl", Range(org.eclipse.lsp4j.Position(0, 300), org.eclipse.lsp4j.Position(0, 310))),
            )
        }

        test("contributionSites includes a Removed item's Contribution origin, resolves nothing for a Config one, and dedupes overlap") {
            val removedOrigin = CompositionOrigin.Contribution("file:///ws/e.xdl", "settings", rank = 0, loc = 500, endLoc = 510)
            val property = ProvenanceSpan.Property(9, 13, Provenance.Composed, null)
            // `stubResolve` resolves its origin to `settings.gradle.xdl`, offsets 40 to 43.
            val element = ProvenanceSpan.Element(14, 15, contributionOrigin, CompositionOp.APPEND)
            val removed = ProvenanceSpan.Removed(
                16, 17,
                listOf(
                    // The `addedBy` of the configuration has no range, and resolves to nothing.
                    RemovedItem("\"x\"", removedBy = removedOrigin, addedBy = CompositionOrigin.Config),
                    // A `removedBy` at the site of `element`, which the sites hold once.
                    RemovedItem("\"y\"", removedBy = contributionOrigin, addedBy = CompositionOrigin.Config),
                ),
            )
            val sites = EffectiveViewSpans.contributionSites(listOf(property, element, removed), property, sourceUri = "", resolve = ::stubResolve)
            sites shouldContainExactly listOf(
                Location("file:///ws/settings.gradle.xdl", Range(org.eclipse.lsp4j.Position(0, 40), org.eclipse.lsp4j.Position(0, 43))),
                Location("file:///ws/e.xdl", Range(org.eclipse.lsp4j.Position(0, 500), org.eclipse.lsp4j.Position(0, 510))),
            )
        }

        test("contributionSites is empty for a composed property with no direct children at all") {
            val property = ProvenanceSpan.Property(9, 13, Provenance.Composed, null)
            EffectiveViewSpans.contributionSites(listOf(property), property, sourceUri = "", resolve = ::stubResolve).shouldBeEmpty()
        }
    }
})
