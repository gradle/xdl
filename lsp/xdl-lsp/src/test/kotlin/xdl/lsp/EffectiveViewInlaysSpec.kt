package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.ActivationOrigin
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.DeclarationSite
import xdl.eval.PoisonContributor
import xdl.eval.Provenance
import xdl.eval.ProvenanceSpan
import xdl.eval.RemovedItem
import xdl.eval.ScopeKey
import xdl.eval.WindowClip
import xdl.text.SourceMap

/**
 * The chips of an effective view, by [EffectiveViewInlays] over hand-built [ProvenanceSpan]s, with no coordinator and
 * no sidecar (`docs/specs/effective-view.md` §5). [EffectiveViewSurfacesSpec] runs them through the coordinator.
 */
class EffectiveViewInlaysSpec : FunSpec({

    /** The rendered effective-view text that the spans of the tests index. */
    val viewText = "javaLib {\n  name \"app\"\n}\n"
    val viewUri = "file:///view.effective.xdl"

    fun sourceMapFor(text: String): SourceMap {
        val parsed = DataParser.parse("file:///app.effective.xdl", text)
        check(parsed is DataParseResult.Valid) { "fixture text must parse" }
        return parsed.sourceMap
    }

    /** A resolver that resolves nothing, for a test that does not check navigation. */
    val noResolve: (String, Int, Int) -> Location? = { _, _, _ -> null }

    fun labelsFor(spans: List<ProvenanceSpan>, text: String = viewText): List<String> =
        EffectiveViewInlays.compute(
            spans, sourceMapFor(text), sourceUri = "", viewUri = viewUri, preserveLocations = false, resolve = noResolve,
        ).map { it.label.left }

    /**
     * A resolver that stands in for the server's [DocumentRangeResolver]. Its [Location] holds the document name and
     * the offsets it is given, so that a test reads which origin a chip resolved.
     */
    fun echoResolve(documentName: String, loc: Int, endLoc: Int): Location =
        Location(documentName, Range(Position(0, loc), Position(0, endLoc)))

    test("a rangeless config-provenance property renders plain 'config', no '@' (owner ruling: '@' strictly means navigable)") {
        labelsFor(listOf(ProvenanceSpan.Property(9, 13, Provenance.Config, null))) shouldBe listOf("config")
    }

    test("a schema-default property with NO recorded declaration renders plain 'schema default', no '@'") {
        labelsFor(listOf(ProvenanceSpan.Property(9, 13, Provenance.SchemaDefault, null))) shouldBe listOf("schema default")
    }

    test("a schema-default property WITH a declaration renders '@ schema default' and gotos the declaration") {
        // A schema default's origin is its declaration (`docs/specs/effective-view.md` §5).
        val declaration = DeclarationSite("file:///ws/app.xdls", 42, 46)
        val hints = EffectiveViewInlays.compute(
            listOf(ProvenanceSpan.Property(9, 13, Provenance.SchemaDefault, null, declaration = declaration)),
            sourceMapFor(viewText),
            sourceUri = "file:///ws/app.gradle.xdl",
            viewUri = viewUri,
            // With `preserveLocations`, the target is the label part's `location`, which the test reads, and not a
            // command.
            preserveLocations = true,
            resolve = ::echoResolve,
        )
        val part = hints.single().label.right.single()
        part.value shouldBe "@ schema default"
        part.location shouldBe Location("file:///ws/app.xdls", Range(Position(0, 42), Position(0, 46)))
    }

    test("a config property with no source range does NOT fall back to its declaration") {
        // A declaration is not where the property is written in the configuration (`docs/specs/effective-view.md` §5).
        val declaration = DeclarationSite("file:///ws/app.xdls", 42, 46)
        labelsFor(
            listOf(ProvenanceSpan.Property(9, 13, Provenance.Config, null, declaration = declaration)),
        ) shouldBe listOf("config")
    }

    test("a composed property with no seed contribution renders plain 'composed', un-navigable") {
        labelsFor(listOf(ProvenanceSpan.Property(9, 13, Provenance.Composed, null))) shouldBe listOf("composed")
    }

    test("a navigable user-default property renders '@ <basename>' — no layer parenthetical, no branch") {
        // A chip navigates only when the resolver gives a `Location`, so this test passes `echoResolve` and not
        // `noResolve`.
        val provenance = Provenance.UserDefault(
            source = ScopeKey.Root("JavaLibrary"),
            documentName = "file:///ws/settings.gradle.xdl",
            loc = 0,
            endLoc = 1,
            layer = "settings",
        )
        val hints = EffectiveViewInlays.compute(
            listOf(ProvenanceSpan.Property(9, 13, provenance, null)),
            sourceMapFor(viewText),
            sourceUri = "",
            viewUri = viewUri,
            preserveLocations = false,
            resolve = ::echoResolve,
        )
        hints.map { it.label.right.single().value } shouldBe listOf("@ settings.gradle.xdl")
    }

    test("a union-typed property's branch no longer rides the chip (IntelliJ truncation nit — hover carries it instead)") {
        labelsFor(listOf(ProvenanceSpan.Property(9, 13, Provenance.Config, branch = "Small"))) shouldBe
            listOf("config")
    }

    test("a composed-list element renders '@ <verb> by <basename>' — no layer parenthetical") {
        // TODO: Expect `appended by settings.gradle.xdl`, with no `@`, when `EffectiveViewInlays.labelFor` gives the
        // `@` only to a chip that navigates (`docs/specs/effective-view.md` §5). Today it gives the `@` to every
        // element and entry chip, and this one does not navigate.
        val origin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0)
        labelsFor(listOf(ProvenanceSpan.Element(9, 13, origin, CompositionOp.APPEND))) shouldBe
            listOf("@ appended by settings.gradle.xdl")
    }

    test("a config-origin composed-map entry renders '@ put by config'") {
        // TODO: Expect `put by config`, with no `@`, when `EffectiveViewInlays.labelFor` gives the `@` only to a chip
        // that navigates (`docs/specs/effective-view.md` §5). Today it gives the `@` to every element and entry
        // chip, and this one does not navigate.
        labelsFor(listOf(ProvenanceSpan.Entry(9, 13, CompositionOrigin.Config, CompositionOp.PUT))) shouldBe
            listOf("@ put by config")
    }

    test("a removed sidecar renders '⊖N'") {
        val items = listOf(
            RemovedItem("\"a\"", CompositionOrigin.Config, CompositionOrigin.Config),
            RemovedItem("\"b\"", CompositionOrigin.Config, CompositionOrigin.Config),
        )
        labelsFor(listOf(ProvenanceSpan.Removed(9, 10, items))) shouldBe listOf("⊖2")
    }

    test("a window clip renders ⌊ (floored), ⌉ (locked), or both") {
        val origin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0)
        labelsFor(listOf(ProvenanceSpan.Window(9, 10, WindowClip(origin, 1, null, 0)))) shouldBe listOf("⌊")
        labelsFor(listOf(ProvenanceSpan.Window(9, 10, WindowClip(null, 0, origin, 1)))) shouldBe listOf("⌉")
        labelsFor(listOf(ProvenanceSpan.Window(9, 10, WindowClip(origin, 1, origin, 1)))) shouldBe listOf("⌊⌉")
    }

    test("a poison renders '⚠'") {
        val contributors = listOf(PoisonContributor("a = 1"), PoisonContributor("b = 2"))
        labelsFor(listOf(ProvenanceSpan.Poison(9, 10, "x", contributors, "incomparable"))) shouldBe listOf("⚠")
    }

    test("a hint's position lands right after the span's end offset") {
        val text = viewText
        val nameEnd = text.indexOf("name") + "name".length
        val hints = EffectiveViewInlays.compute(
            listOf(ProvenanceSpan.Property(text.indexOf("name"), nameEnd, Provenance.Config, null)),
            sourceMapFor(text),
            sourceUri = "",
            viewUri = viewUri,
            preserveLocations = false,
            resolve = noResolve,
        )
        hints.single().position shouldBe Position(1, 6) // the end of `name`, 0-based
    }

    context("navigable chips") {
        // A chip navigates to the origin of its value (`docs/specs/effective-view.md` §5).

        test("a UserDefault property chip with a real range carries a label part with Location + GOTO command") {
            val provenance = Provenance.UserDefault(
                source = ScopeKey.Root("JavaLibrary"),
                documentName = "file:///ws/settings.gradle.xdl",
                loc = 40,
                endLoc = 43,
                layer = "settings",
            )
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Property(9, 13, provenance, null)),
                sourceMapFor(viewText),
                sourceUri = "",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val part = hints.single().label.right.single()
            part.value shouldBe "@ settings.gradle.xdl"
            // Without `preserveLocations`, the target is a command (see `linkTo` in `InlayHintCommands.kt`).
            part.location.shouldBeNull()
            val command = part.command.shouldNotBeNull()
            command.command shouldBe InlayHintCommands.GOTO
            InlayHintCommands.parseGotoArgs(command.arguments) shouldBe
                InlayHintCommands.GotoArgs("file:///ws/settings.gradle.xdl", Range(Position(0, 40), Position(0, 43)))
        }

        test("preserveLocations=true sets location directly instead of a GOTO command") {
            val provenance = Provenance.UserDefault(ScopeKey.Root("JavaLibrary"), "file:///ws/settings.gradle.xdl", 40, 43, "settings")
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Property(9, 13, provenance, null)),
                sourceMapFor(viewText),
                sourceUri = "",
                viewUri = viewUri,
                preserveLocations = true,
                resolve = ::echoResolve,
            )
            val part = hints.single().label.right.single()
            part.location.shouldNotBeNull()
            part.command.shouldBeNull()
        }

        test("a config-provenance property chip has no location and no command, even when a resolver is supplied") {
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Property(9, 13, Provenance.Config, null)),
                sourceMapFor(viewText),
                sourceUri = "",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val hint = hints.single()
            hint.label.isLeft shouldBe true
            // The span has no source range.
            hint.label.left shouldBe "config"
        }

        test("a declaration-less schema-default / composed property chip stays non-navigable too") {
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Property(9, 13, Provenance.SchemaDefault, null),
                    ProvenanceSpan.Property(9, 13, Provenance.Composed, null),
                ),
                sourceMapFor(viewText),
                sourceUri = "",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            hints.forEach { it.label.isLeft shouldBe true }
            hints.map { it.label.left } shouldBe listOf("schema default", "composed")
        }

        test("a rangeless UserDefault (loc/endLoc still at -1) stays non-navigable, and drops the '@' prefix too") {
            val provenance = Provenance.UserDefault(ScopeKey.Root("JavaLibrary"), "file:///ws/settings.gradle.xdl", -1, -1, "settings")
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Property(9, 13, provenance, null)),
                sourceMapFor(viewText),
                sourceUri = "",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val hint = hints.single()
            hint.label.isLeft shouldBe true
            hint.label.left shouldBe "settings.gradle.xdl"
        }

        test("a composed-element chip with a Contribution origin carrying a real range is navigable") {
            val origin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0, loc = 10, endLoc = 20)
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Element(9, 13, origin, CompositionOp.APPEND)),
                sourceMapFor(viewText),
                sourceUri = "",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val part = hints.single().label.right.single()
            part.value shouldBe "@ appended by settings.gradle.xdl"
            val command = part.command.shouldNotBeNull()
            InlayHintCommands.parseGotoArgs(command.arguments) shouldBe
                InlayHintCommands.GotoArgs("file:///ws/settings.gradle.xdl", Range(Position(0, 10), Position(0, 20)))
        }

        test("a composed-entry chip with a Contribution origin carrying a real range is navigable") {
            val origin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0, loc = 10, endLoc = 20)
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Entry(9, 13, origin, CompositionOp.PUT)),
                sourceMapFor(viewText),
                sourceUri = "",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            hints.single().label.right.single().command.shouldNotBeNull()
        }

        test("a config-origin composed-element/entry chip stays non-navigable, even when a resolver is supplied") {
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Element(9, 13, CompositionOrigin.Config, CompositionOp.APPEND),
                    ProvenanceSpan.Entry(9, 13, CompositionOrigin.Config, CompositionOp.PUT),
                ),
                sourceMapFor(viewText),
                sourceUri = "",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            hints.forEach { it.label.isLeft shouldBe true }
        }
    }

    context("the composed chip works like find-references (all sites)") {
        // See `docs/specs/effective-view.md` §5.
        //
        // The offsets of a span below are in `viewText`, increasing and small enough for it, and match no token
        // of it. The `sourceLoc` and the `loc` of an origin are offsets in a source document, which only the
        // resolver reads.

        test("a composed property with THREE resolvable sites gets a showReferences command; location = the seed") {
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Property(9, 13, Provenance.Composed, null),
                    ProvenanceSpan.Element(14, 15, CompositionOrigin.Config, CompositionOp.SEED, sourceLoc = 100, sourceEndLoc = 107),
                    ProvenanceSpan.Element(16, 17, CompositionOrigin.Config, CompositionOp.SEED, sourceLoc = 108, sourceEndLoc = 115),
                    ProvenanceSpan.Element(
                        18, 19,
                        CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0, loc = 5, endLoc = 9),
                        CompositionOp.APPEND,
                    ),
                ),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val propertyHint = hints[0]
            val part = propertyHint.label.right.single()
            part.value shouldBe "@ composed"
            // The fallback location is the first seed's.
            part.location shouldBe Location("file:///ws/app.gradle.xdl", Range(Position(0, 100), Position(0, 107)))
            val command = part.command.shouldNotBeNull()
            command.command shouldBe InlayHintCommands.SHOW_REFERENCES
            command.title shouldBe "3 references"
            command.arguments.size shouldBe 3
            command.arguments[0] shouldBe viewUri
            command.arguments[1] shouldBe propertyHint.position
            // The third argument of the command is the list of sites.
            @Suppress("UNCHECKED_CAST")
            val sites = command.arguments[2] as List<Location>
            sites.size shouldBe 3
            sites.first() shouldBe Location("file:///ws/app.gradle.xdl", Range(Position(0, 100), Position(0, 107)))
            sites.last() shouldBe Location("file:///ws/settings.gradle.xdl", Range(Position(0, 5), Position(0, 9)))
        }

        test("a composed property with TWO resolvable sites (one a settings SEED) gets a showReferences command; location = the seed") {
            val seedOrigin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0, loc = 10, endLoc = 20)
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Property(9, 13, Provenance.Composed, null),
                    ProvenanceSpan.Element(14, 15, seedOrigin, CompositionOp.SEED),
                    ProvenanceSpan.Element(16, 17, CompositionOrigin.Config, CompositionOp.APPEND, sourceLoc = 20, sourceEndLoc = 23),
                ),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val propertyHint = hints[0]
            val part = propertyHint.label.right.single()
            part.value shouldBe "@ composed"
            part.location shouldBe Location("file:///ws/settings.gradle.xdl", Range(Position(0, 10), Position(0, 20)))
            val command = part.command.shouldNotBeNull()
            command.command shouldBe InlayHintCommands.SHOW_REFERENCES
            // The third argument of the command is the list of sites.
            @Suppress("UNCHECKED_CAST")
            val sites = command.arguments[2] as List<Location>
            sites.size shouldBe 2
            sites shouldBe listOf(
                Location("file:///ws/settings.gradle.xdl", Range(Position(0, 10), Position(0, 20))),
                Location("file:///ws/app.gradle.xdl", Range(Position(0, 20), Position(0, 23))),
            )
        }

        test("a seedless (append-only) composed property with TWO resolvable sites is navigable too — no seed, so location falls back to the first site") {
            val origin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0, loc = 10, endLoc = 20)
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Property(9, 13, Provenance.Composed, null),
                    ProvenanceSpan.Element(14, 15, origin, CompositionOp.APPEND),
                    ProvenanceSpan.Element(16, 17, CompositionOrigin.Config, CompositionOp.APPEND, sourceLoc = 20, sourceEndLoc = 23),
                ),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val propertyHint = hints[0]
            val part = propertyHint.label.right.single()
            part.value shouldBe "@ composed"
            // With no seed in the fold, the fallback location is the first site's.
            part.location shouldBe Location("file:///ws/settings.gradle.xdl", Range(Position(0, 10), Position(0, 20)))
            val command = part.command.shouldNotBeNull()
            command.command shouldBe InlayHintCommands.SHOW_REFERENCES
            // The third argument of the command is the list of sites.
            @Suppress("UNCHECKED_CAST")
            val sites = command.arguments[2] as List<Location>
            sites.size shouldBe 2
        }

        test("preserveLocations=true on a multi-site composed chip sets location only, no command") {
            val origin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0, loc = 10, endLoc = 20)
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Property(9, 13, Provenance.Composed, null),
                    ProvenanceSpan.Element(14, 15, origin, CompositionOp.APPEND),
                    ProvenanceSpan.Element(16, 17, CompositionOrigin.Config, CompositionOp.APPEND, sourceLoc = 20, sourceEndLoc = 23),
                ),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = true,
                resolve = ::echoResolve,
            )
            val part = hints[0].label.right.single()
            part.location.shouldNotBeNull()
            part.command.shouldBeNull()
        }

        test("a composed property with exactly ONE resolvable site gets plain GOTO, not showReferences") {
            // The only site is an append of the configuration, not a seed.
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Property(9, 13, Provenance.Composed, null),
                    ProvenanceSpan.Element(14, 15, CompositionOrigin.Config, CompositionOp.APPEND, sourceLoc = 20, sourceEndLoc = 23),
                ),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val part = hints[0].label.right.single()
            part.value shouldBe "@ composed"
            val command = part.command.shouldNotBeNull()
            command.command shouldBe InlayHintCommands.GOTO
            InlayHintCommands.parseGotoArgs(command.arguments) shouldBe
                InlayHintCommands.GotoArgs("file:///ws/app.gradle.xdl", Range(Position(0, 20), Position(0, 23)))
        }

        test("the direct-children scan for one composed property never crosses into the NEXT property's own container") {
            // `prop1` has one site, an append of the configuration, and `prop2` after it has one site, a seed. In the
            // flat list of spans, `prop2`'s seed is the next seed after `prop1`.
            val seedOrigin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0, loc = 10, endLoc = 20)
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Property(9, 13, Provenance.Composed, null), // prop1
                    ProvenanceSpan.Element(14, 15, CompositionOrigin.Config, CompositionOp.APPEND, sourceLoc = 20, sourceEndLoc = 23),
                    ProvenanceSpan.Property(16, 17, Provenance.Composed, null), // prop2
                    ProvenanceSpan.Element(18, 19, seedOrigin, CompositionOp.SEED),
                ),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val prop1Part = hints[0].label.right.single()
            prop1Part.value shouldBe "@ composed"
            val prop1Command = prop1Part.command.shouldNotBeNull()
            prop1Command.command shouldBe InlayHintCommands.GOTO
            InlayHintCommands.parseGotoArgs(prop1Command.arguments) shouldBe
                InlayHintCommands.GotoArgs("file:///ws/app.gradle.xdl", Range(Position(0, 20), Position(0, 23)))

            val prop2Part = hints[2].label.right.single()
            prop2Part.value shouldBe "@ composed"
            val prop2Command = prop2Part.command.shouldNotBeNull()
            prop2Command.command shouldBe InlayHintCommands.GOTO
            InlayHintCommands.parseGotoArgs(prop2Command.arguments) shouldBe
                InlayHintCommands.GotoArgs("file:///ws/settings.gradle.xdl", Range(Position(0, 10), Position(0, 20)))
        }
    }

    context("'@ config' chips navigate") {
        test("a config-provenance property chip WITH a real source range is navigable to the sidecar's sourceUri") {
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Property(9, 13, Provenance.Config, null, sourceLoc = 40, sourceEndLoc = 43)),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val part = hints.single().label.right.single()
            part.value shouldBe "@ config"
            val command = part.command.shouldNotBeNull()
            InlayHintCommands.parseGotoArgs(command.arguments) shouldBe
                InlayHintCommands.GotoArgs("file:///ws/app.gradle.xdl", Range(Position(0, 40), Position(0, 43)))
        }

        test("a config-provenance property chip with NO source range stays non-navigable even given a sourceUri, and renders plain 'config'") {
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Property(9, 13, Provenance.Config, null)),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val hint = hints.single()
            hint.label.isLeft shouldBe true
            hint.label.left shouldBe "config"
        }

        test("a config-origin composed-element/entry chip WITH a real source range is navigable to the sidecar's sourceUri") {
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Element(9, 13, CompositionOrigin.Config, CompositionOp.APPEND, sourceLoc = 100, sourceEndLoc = 107),
                    ProvenanceSpan.Entry(9, 13, CompositionOrigin.Config, CompositionOp.PUT, sourceLoc = 200, sourceEndLoc = 205),
                ),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val elementPart = hints[0].label.right.single()
            elementPart.value shouldBe "@ appended by config"
            InlayHintCommands.parseGotoArgs(elementPart.command.shouldNotBeNull().arguments) shouldBe
                InlayHintCommands.GotoArgs("file:///ws/app.gradle.xdl", Range(Position(0, 100), Position(0, 107)))

            val entryPart = hints[1].label.right.single()
            entryPart.value shouldBe "@ put by config"
            InlayHintCommands.parseGotoArgs(entryPart.command.shouldNotBeNull().arguments) shouldBe
                InlayHintCommands.GotoArgs("file:///ws/app.gradle.xdl", Range(Position(0, 200), Position(0, 205)))
        }

        test("a Contribution-origin element still prefers its OWN origin over the sourceUri, even if a source range were also present") {
            // A rangeless contributed origin, with a `sourceUri` given. The span of a contributed element has no source
            // range (see `xdl.eval.ProvenanceSpan.Element.sourceLoc`), and the chip navigates neither to the origin
            // nor to `sourceUri`.
            val origin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0)
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Element(9, 13, origin, CompositionOp.APPEND)),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            hints.single().label.isLeft shouldBe true
        }

        test("a rangeless Contribution origin (loc/endLoc still at -1) stays non-navigable") {
            val origin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0)
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Element(9, 13, origin, CompositionOp.APPEND)),
                sourceMapFor(viewText),
                sourceUri = "",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            hints.single().label.isLeft shouldBe true
        }
    }

    context("the activation chip's 0/1/N ladder") {
        // See `docs/specs/effective-view.md` §5.

        test("zero resolvable activation sites renders plain 'activated', unprefixed, unnavigable") {
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Extension(9, 18, configLoc = -1, configEndLoc = -1, activators = emptyList())),
                sourceMapFor(viewText),
                sourceUri = "",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = noResolve,
            )
            val hint = hints.single()
            hint.label.isLeft shouldBe true
            hint.label.left shouldBe "activated"
        }

        test("a single config-only activation site renders '@ config' with a plain GOTO command") {
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Extension(9, 18, configLoc = 40, configEndLoc = 49, activators = emptyList())),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val part = hints.single().label.right.single()
            part.value shouldBe "@ config"
            val command = part.command.shouldNotBeNull()
            command.command shouldBe InlayHintCommands.GOTO
            InlayHintCommands.parseGotoArgs(command.arguments) shouldBe
                InlayHintCommands.GotoArgs("file:///ws/app.gradle.xdl", Range(Position(0, 40), Position(0, 49)))
        }

        test("a single rule-activator site (no config) renders '@ <doc-basename>' with a plain GOTO command") {
            val activator = ActivationOrigin("file:///ws/settings.gradle.xdl", loc = 10, endLoc = 20, layer = "settings")
            val hints = EffectiveViewInlays.compute(
                listOf(ProvenanceSpan.Extension(9, 18, configLoc = -1, configEndLoc = -1, activators = listOf(activator))),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val part = hints.single().label.right.single()
            part.value shouldBe "@ settings.gradle.xdl"
            val command = part.command.shouldNotBeNull()
            command.command shouldBe InlayHintCommands.GOTO
            InlayHintCommands.parseGotoArgs(command.arguments) shouldBe
                InlayHintCommands.GotoArgs("file:///ws/settings.gradle.xdl", Range(Position(0, 10), Position(0, 20)))
        }

        test("config plus TWO rule activators (three sites total) renders '@ 3 activation sites' with showReferences; location = config") {
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Extension(
                        9, 18,
                        configLoc = 40, configEndLoc = 49,
                        activators = listOf(
                            ActivationOrigin("file:///ws/plugin-a.xdl", loc = 1, endLoc = 5, layer = "plugin"),
                            ActivationOrigin("file:///ws/plugin-b.xdl", loc = 2, endLoc = 6, layer = "plugin"),
                        ),
                    ),
                ),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val hint = hints.single()
            val part = hint.label.right.single()
            part.value shouldBe "@ 3 activation sites"
            part.location shouldBe Location("file:///ws/app.gradle.xdl", Range(Position(0, 40), Position(0, 49)))
            val command = part.command.shouldNotBeNull()
            command.command shouldBe InlayHintCommands.SHOW_REFERENCES
            command.title shouldBe "3 references"
            command.arguments[0] shouldBe viewUri
            command.arguments[1] shouldBe hint.position
            // The third argument of the command is the list of sites.
            @Suppress("UNCHECKED_CAST")
            val sites = command.arguments[2] as List<Location>
            sites shouldBe listOf(
                Location("file:///ws/app.gradle.xdl", Range(Position(0, 40), Position(0, 49))),
                Location("file:///ws/plugin-a.xdl", Range(Position(0, 1), Position(0, 5))),
                Location("file:///ws/plugin-b.xdl", Range(Position(0, 2), Position(0, 6))),
            )
        }

        test("two rule activators, no config, renders '@ N activation sites'; location falls back to the first rule site") {
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Extension(
                        9, 18,
                        configLoc = -1, configEndLoc = -1,
                        activators = listOf(
                            ActivationOrigin("file:///ws/plugin-a.xdl", loc = 1, endLoc = 5, layer = "plugin"),
                            ActivationOrigin("file:///ws/plugin-b.xdl", loc = 2, endLoc = 6, layer = "plugin"),
                        ),
                    ),
                ),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = false,
                resolve = ::echoResolve,
            )
            val part = hints.single().label.right.single()
            part.value shouldBe "@ 2 activation sites"
            part.location shouldBe Location("file:///ws/plugin-a.xdl", Range(Position(0, 1), Position(0, 5)))
            part.command.shouldNotBeNull().command shouldBe InlayHintCommands.SHOW_REFERENCES
        }

        test("preserveLocations=true on a multi-site activation chip sets location only, no command") {
            val hints = EffectiveViewInlays.compute(
                listOf(
                    ProvenanceSpan.Extension(
                        9, 18,
                        configLoc = 40, configEndLoc = 49,
                        activators = listOf(ActivationOrigin("file:///ws/plugin-a.xdl", loc = 1, endLoc = 5, layer = "plugin")),
                    ),
                ),
                sourceMapFor(viewText),
                sourceUri = "file:///ws/app.gradle.xdl",
                viewUri = viewUri,
                preserveLocations = true,
                resolve = ::echoResolve,
            )
            val part = hints.single().label.right.single()
            part.location.shouldNotBeNull()
            part.command.shouldBeNull()
        }
    }

    test("the ⊖/⌊⌉/⚠ anchors stay non-navigable, even when a resolver is supplied") {
        val origin = CompositionOrigin.Contribution("file:///ws/settings.gradle.xdl", "settings", rank = 0, loc = 10, endLoc = 20)
        val items = listOf(RemovedItem("\"a\"", CompositionOrigin.Config, CompositionOrigin.Config))
        val contributors = listOf(PoisonContributor("a = 1", documentName = "file:///ws/settings.gradle.xdl", loc = 10, endLoc = 20))
        val hints = EffectiveViewInlays.compute(
            listOf(
                ProvenanceSpan.Removed(9, 10, items),
                ProvenanceSpan.Window(9, 10, WindowClip(origin, 1, null, 0)),
                ProvenanceSpan.Poison(9, 10, "x", contributors, "incomparable"),
            ),
            sourceMapFor(viewText),
            sourceUri = "",
            viewUri = viewUri,
            preserveLocations = false,
            resolve = ::echoResolve,
        )
        hints.forEach { it.label.isLeft shouldBe true }
    }
})
