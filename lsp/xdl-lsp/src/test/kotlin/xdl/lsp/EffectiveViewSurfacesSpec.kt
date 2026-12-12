package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentItem
import java.io.File
import java.nio.file.Files
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.CleanMapEntry
import xdl.eval.CompositionOrigin
import xdl.eval.CompositionOp
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveViewRenderer
import xdl.eval.ElementProvenance
import xdl.eval.Evaluator
import xdl.eval.PoisonContributor
import xdl.eval.PoisonedMapEntry
import xdl.eval.EffectivePrimitive
import xdl.eval.PrimitiveValue
import xdl.eval.Provenance
import xdl.eval.ResolvedMap
import xdl.lsp.internal.Uris
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildRegistry
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf

/**
 * The features of an opened effective view that its sidecar serves (`docs/specs/effective-view.md` §5): the chips,
 * the hover, goto-definition to an origin, the document lens, and what is left when the sidecar is absent. Each test
 * writes the view with the command, except one, which renders a hand-built tree.
 */
class EffectiveViewSurfacesSpec : FunSpec({

    val schema = """
        root Settings {
          settings {
            defaults: [default]?
            presets: [String: default]?
          }
        }
        root JavaLibrary {
          javaLib {
            name: String
            tags: [String]?
            deps: [Dep]?
          }
        }
        record Dep {
          name: String
          version: String = "1.0"
        }
    """.trimIndent() + "\n"

    fun fixtureWithSchema() = fixtureWithSchema(schema)

    /**
     * The URI and the text of the effective view of [sourceUri], which the command writes under [stem] and [fx] opens.
     */
    fun openEffectiveView(fx: CoordinatorFixture, ws: File, sourceUri: String, stem: String): Pair<String, String> {
        fx.showEffectiveDefinition(sourceUri)
        val textFile = File(ws, ".gradle/xdl/lsp/effective/$stem.effective.xdl")
        val text = textFile.readText()
        val viewUri = uriOf(textFile)
        fx.coordinator.onDidOpen(TextDocumentItem(viewUri, "xdl", 1, text))
        fx.awaitIdle()
        return viewUri to text
    }

    test("property-provenance inlay: config for a written property, single-site GOTO for a seedless (append-only) defaults-only one") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"a\"] } }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val (viewUri, _) = openEffectiveView(fx, ws, appUri, "app")
        val hints = fx.coordinator.computeInlayHints(viewUri)
        val labels = hints.map(::labelText)

        labels shouldContain "@ config"
        // The fold of `tags` has one site, the settings rule's append, and no seed.
        labels shouldContain "@ composed"
        val composedHint = hints.single { labelText(it) == "@ composed" }
        composedHint.label.isRight shouldBe true
        val command = composedHint.label.right.single().command.shouldNotBeNull()
        command.command shouldBe InlayHintCommands.GOTO
        val args = InlayHintCommands.parseGotoArgs(command.arguments).shouldNotBeNull()
        args.uri shouldBe settingsUri
    }

    context("the composed chip works like find-references (all sites)") {
        test("a config-seeded composed property's chip becomes a showReferences command over BOTH sites; location = the config seed") {
            // The settings rule's append keeps the fold composed (see `buildListValue` in `ContainerProjection.kt` of
            // `:xdl-eval`). The fold then has two sites, the seed and the append.
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"b\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { seed [\"a\"] }\n}\n")
            fx.awaitIdle()

            val (viewUri, _) = openEffectiveView(fx, ws, appUri, "app")
            val hints = fx.coordinator.computeInlayHints(viewUri)
            val composedHint = hints.single { labelText(it) == "@ composed" }

            composedHint.label.isRight shouldBe true
            val part = composedHint.label.right.single()
            // The fallback location is the seed's.
            val location = part.location.shouldNotBeNull()
            location.uri shouldBe appUri
            location.range.start.line shouldBe 2 // the line of the seed, counted from 0
            val command = part.command.shouldNotBeNull()
            command.command shouldBe InlayHintCommands.SHOW_REFERENCES
            // The third argument of the command is the list of sites.
            @Suppress("UNCHECKED_CAST")
            val sites = command.arguments[2] as List<Location>
            sites.size shouldBe 2
            sites.any { it.uri == appUri && it.range.start.line == 2 } shouldBe true
            // The settings rule is on line 2, counted from 0.
            sites.any { it.uri == settingsUri && it.range.start.line == 2 } shouldBe true
        }

        test("a settings-seeded composed property's chip navigates to the settings rule") {
            // The rule's `append` keeps the fold composed, as in the previous test. No `tags` is written in
            // the configuration.
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  defaults [\n    javaLib { tags { seed [\"a\"] append [\"b\"] } }\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            val (viewUri, _) = openEffectiveView(fx, ws, appUri, "app")
            val hints = fx.coordinator.computeInlayHints(viewUri)
            val composedHint = hints.single { labelText(it) == "@ composed" }

            composedHint.label.isRight shouldBe true
            val part = composedHint.label.right.single()
            val command = part.command.shouldNotBeNull()
            command.command shouldBe InlayHintCommands.GOTO
            val args = InlayHintCommands.parseGotoArgs(command.arguments).shouldNotBeNull()
            args.uri shouldBe settingsUri
            // The settings rule is on line 2, counted from 0.
            args.range.start.line shouldBe 2
        }
    }

    test("a composed element renders '@ appended by <basename>' (no layer parenthetical), its inlay chip navigates to the settings rule, and so does textDocument/definition") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        val settingsText = "settings {\n  defaults [\n    javaLib { tags { append [\"a\"] } }\n  ]\n}\n"
        fx.open(settingsUri, settingsText)
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")

        val hints = fx.coordinator.computeInlayHints(viewUri)
        val labels = hints.map(::labelText)
        labels shouldContain "@ appended by settings.gradle.xdl"

        val elementHint = hints.single { labelText(it) == "@ appended by settings.gradle.xdl" }
        elementHint.label.isRight shouldBe true
        val part = elementHint.label.right.single()
        val command = part.command.shouldNotBeNull()
        command.command shouldBe InlayHintCommands.GOTO
        val args = InlayHintCommands.parseGotoArgs(command.arguments).shouldNotBeNull()
        args.uri shouldBe settingsUri
        args.range.start.line shouldBe 2 // the line of the settings rule, counted from 0

        val elementOffset = viewText.indexOf("\"a\"") + 1 // inside the literal `"a"`
        val loc = fx.coordinator.computeDefinition(viewUri, offsetToPosition(viewText, elementOffset))

        loc.shouldNotBeNull()
        loc.uri shouldBe settingsUri
        loc.range.start.line shouldBe 2
    }

    test("a settings-contributed record element's inner property chip shows the settings origin (not config) and navigates there") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        val settingsText = "settings {\n  defaults [\n    javaLib { deps { prepend [{ name \"settings-lib\" }] } }\n  ]\n}\n"
        fx.open(settingsUri, settingsText)
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val (viewUri, _) = openEffectiveView(fx, ws, appUri, "app")
        val hints = fx.coordinator.computeInlayHints(viewUri)
        val labels = hints.map(::labelText)

        labels shouldContain "@ settings.gradle.xdl" // the chip of the element's `name`
        labels shouldContain "@ config" // the chip of the root's `name`

        val innerNameHint = hints.single { labelText(it) == "@ settings.gradle.xdl" }
        innerNameHint.label.isRight shouldBe true
        val part = innerNameHint.label.right.single()
        val command = part.command.shouldNotBeNull()
        command.command shouldBe InlayHintCommands.GOTO
        val args = InlayHintCommands.parseGotoArgs(command.arguments).shouldNotBeNull()
        args.uri shouldBe settingsUri
        args.range.start.line shouldBe 2 // the line of the settings rule, counted from 0
    }

    test("goto on an inner property name inside a composed record element always resolves to its schema declaration, never the origin") {
        // The span of an element covers its whole rendered record, the names in it included. Goto-definition on a
        // name resolves to its declaration whatever span encloses it (`docs/specs/effective-view.md` §5).
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        val settingsText = "settings {\n  defaults [\n    javaLib { deps { prepend [{ name \"settings-lib\" }] } }\n  ]\n}\n"
        fx.open(settingsUri, settingsText)
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")

        // The `name` of the element that the settings rule prepends, inside the element's span.
        val innerNameOffset = viewText.indexOf("name", viewText.indexOf("deps"))
        val nameLoc = fx.coordinator.computeDefinition(viewUri, offsetToPosition(viewText, innerNameOffset))
        nameLoc.shouldNotBeNull()
        val schemaUri = uriOf(File(ws, "schemas/s.xdls"))
        nameLoc.uri shouldBe schemaUri

        // The literal beside it has no declaration, and goto-definition resolves it to the rule.
        val valueOffset = viewText.indexOf("\"settings-lib\"") + 1
        val valueLoc = fx.coordinator.computeDefinition(viewUri, offsetToPosition(viewText, valueOffset))
        valueLoc.shouldNotBeNull()
        valueLoc.uri shouldBe settingsUri
    }

    test("goto on a config-written property's inlay chip navigates to the property's own site in the source config") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val (viewUri, _) = openEffectiveView(fx, ws, appUri, "app")
        val hints = fx.coordinator.computeInlayHints(viewUri)
        val configHint = hints.single { labelText(it) == "@ config" }

        configHint.label.isRight shouldBe true
        val part = configHint.label.right.single()
        val command = part.command.shouldNotBeNull()
        command.command shouldBe InlayHintCommands.GOTO
        val args = InlayHintCommands.parseGotoArgs(command.arguments).shouldNotBeNull()
        // The source document, where `name` is on line 1, counted from 0.
        args.uri shouldBe appUri
        args.range.start.line shouldBe 1
    }

    test("a preset-supplied property renders its chip with the origin doc, its goto lands on the rule's own leaf, and its hover names the preset") {
        // See `docs/specs/presets-spec.md` §7 and §10.
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        val settingsText = "settings {\n  presets [\n    java17Lib: javaLib { name \"app\" }\n  ]\n}\n"
        fx.open(settingsUri, settingsText)
        fx.open(appUri, "java17Lib {}\n")
        fx.awaitIdle()

        val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")
        val hints = fx.coordinator.computeInlayHints(viewUri)
        val labels = hints.map(::labelText)

        // The chip names the document, as a `UserDefault` chip does, and only the hover names the preset (see
        // `propertyLabel` in `EffectiveViewInlays.kt`).
        labels shouldContain "@ settings.gradle.xdl"
        val chip = hints.single { labelText(it) == "@ settings.gradle.xdl" }
        chip.label.isRight shouldBe true
        val command = chip.label.right.single().command.shouldNotBeNull()
        command.command shouldBe InlayHintCommands.GOTO
        val args = InlayHintCommands.parseGotoArgs(command.arguments).shouldNotBeNull()
        // The chip navigates to the assignment of the leaf in the rule's body, as a `UserDefault` chip does
        // (`Provenance.Preset.loc` in `:xdl-eval`), where `docs/specs/presets-spec.md` §7 names the key of the map
        // entry. Goto-definition at the invocation's head reaches that key, which `CoordinatorPresetsSpec` checks.
        args.uri shouldBe settingsUri
        val namePosInRule = offsetToPosition(settingsText, settingsText.indexOf("name \"app\""))
        args.range.start shouldBe namePosInRule

        val namePos = offsetToPosition(viewText, viewText.indexOf("name"))
        val hover = fx.coordinator.computeHover(viewUri, namePos)
        hover.shouldNotBeNull()
        val text = hover.contents.right.value
        text shouldContain "settings preset 'java17Lib' for root javaLib"
    }

    context("the hover overlay") {
        test("hovering a config-provenance property name appends the span section to the schema hover, never replacing it") {
            val (fx, ws) = fixtureWithSchema()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")
            val namePos = offsetToPosition(viewText, viewText.indexOf("name"))

            val hover = fx.coordinator.computeHover(viewUri, namePos)
            hover.shouldNotBeNull()
            val text = hover.contents.right.value

            // The hover of the declaration in the schema.
            text shouldContain "name"
            text shouldContain "String"
            // The section of the span, after a separator.
            text shouldContain "\n\n---\n"
            text shouldContain "— config"
        }

        test("hovering a composed element value (no schema-side element there) renders the span section alone") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"a\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")
            val elementPos = offsetToPosition(viewText, viewText.indexOf("\"a\"") + 1)

            val hover = fx.coordinator.computeHover(viewUri, elementPos)
            hover.shouldNotBeNull()
            val text = hover.contents.right.value
            text shouldContain "— appended by `settings.gradle.xdl` (settings)"
            text shouldNotContain "---" // no hover of a declaration here
        }
    }

    context("the always-on document lens") {
        test("the document lens reads 'Effective view of <source-basename> (generation N)' when fresh") {
            val (fx, ws) = fixtureWithSchema()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            val (viewUri, _) = openEffectiveView(fx, ws, appUri, "app")
            val lenses = fx.coordinator.computeCodeLenses(viewUri)

            lenses.size shouldBe 1
            lenses[0].command.title shouldBe "Effective view of app.gradle.xdl (generation 1)"
            lenses[0].command.command shouldBe InlayHintCommands.GOTO
            val args = InlayHintCommands.parseGotoArgs(lenses[0].command.arguments)
            args.shouldNotBeNull()
            args.uri shouldBe appUri
        }

        test("the document lens reads '⟳ Stale — Regenerate' once the source's cached generation moves past the sidecar's") {
            val (fx, ws) = fixtureWithSchema()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n", version = 1)
            fx.awaitIdle()

            val (viewUri, _) = openEffectiveView(fx, ws, appUri, "app")

            // The source is evaluated at version 2, and the view stays as it was written.
            fx.coordinator.onDidChange(appUri, 2, "javaLib {\n  name \"app2\"\n}\n")
            fx.awaitIdle()

            val lenses = fx.coordinator.computeCodeLenses(viewUri)
            lenses.size shouldBe 1
            lenses[0].command.title shouldBe "⟳ Stale — Regenerate"
            lenses[0].command.command shouldBe ExplainCommands.SHOW_EFFECTIVE_DEFINITION
            val uri = ExplainCommands.parseSingleString(lenses[0].command.arguments)
            uri.shouldNotBeNull()
            uri shouldBe appUri
        }
    }

    test("deleting the sidecar degrades to no inlays, no lens, no crash — hover/goto still run, with no leftover span text") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")
        val jsonFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.json")
        Files.isRegularFile(jsonFile.toPath()) shouldBe true
        jsonFile.delete()

        fx.coordinator.computeInlayHints(viewUri).shouldBeEmpty()
        fx.coordinator.computeCodeLenses(viewUri).shouldBeEmpty()

        val namePos = offsetToPosition(viewText, viewText.indexOf("name"))
        // Neither call throws (`docs/specs/effective-view.md` §2). The hover of the schema depends on the home
        // context of the view, and holds no text of a span.
        val hover = fx.coordinator.computeHover(viewUri, namePos)
        fx.coordinator.computeDefinition(viewUri, namePos)

        val hoverText = hover?.contents?.right?.value.orEmpty()
        hoverText shouldNotContain "— config"
        hoverText shouldNotContain "\n\n---\n"
    }

    context("completion declines always; references decline at a non-composed position") {
        // An effective view is served no completion (see `DocClass.evaluable`). References answer only at a composed
        // property, with its contribution sites.

        test("an effective view yields no completions ever, and no references at a NON-composed position") {
            val (fx, ws) = fixtureWithSchema()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")
            val namePos = offsetToPosition(viewText, viewText.indexOf("name"))

            fx.coordinator.computeCompletion(viewUri, namePos).shouldBeEmpty()
            // `name` is a property written in the configuration, not a composed one.
            fx.coordinator.computeReferences(viewUri, namePos, includeDeclaration = false).shouldBeEmpty()
        }

        test("references on a composed property in the effective view return every contribution site, in fold order") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { seed [\"a\"] append [\"from-config\"] }\n}\n")
            fx.awaitIdle()

            val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")
            val tagsPos = offsetToPosition(viewText, viewText.indexOf("tags"))

            val refs = fx.coordinator.computeReferences(viewUri, tagsPos, includeDeclaration = false)

            // The sites are in the order of the fold, on line 2 of each document, counted from 0. A site of the
            // configuration is the range of its literal (see `sourceElementOffsets` in `EffectiveViewRenderer.kt` of
            // `:xdl-eval`). A site of a rule is the range of the rule's assignment
            // (`CompositionOrigin.Contribution.loc`).
            refs shouldContainExactly listOf(
                Location(appUri, Range(Position(2, 15), Position(2, 18))), // the literal of the seed
                Location(settingsUri, Range(Position(2, 14), Position(2, 47))), // the assignment of the settings rule
                Location(appUri, Range(Position(2, 28), Position(2, 41))), // the literal of the configuration's append
            )
        }

        test("references at a non-composed position (an ordinary config-written value) in the effective view stay empty") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { seed [\"a\"] append [\"from-config\"] }\n}\n")
            fx.awaitIdle()

            val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")
            val namePos = offsetToPosition(viewText, viewText.indexOf("\"app\"") + 1)

            fx.coordinator.computeReferences(viewUri, namePos, includeDeclaration = false).shouldBeEmpty()
        }
    }

    context("the open document wins over disk") {
        // The open buffer of a view takes precedence over its file, which may be empty or old (see
        // `effectiveViewSession` in `Coordinator.kt`).

        test("an open effective-view buffer wins over an empty/stale disk file for the sidecar's hash check") {
            val (fx, ws) = fixtureWithSchema()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            val (viewUri, _) = openEffectiveView(fx, ws, appUri, "app")
            // The file is empty, as when the client created it and filled only its buffer. The open buffer holds the
            // text that the sidecar's hash matches.
            val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl")
            textFile.writeText("")

            val labels = fx.coordinator.computeInlayHints(viewUri).map(::labelText)
            // The empty file does not match the hash, so a chip shows that the sidecar was read against the buffer.
            labels shouldContain "@ config"
        }

        test("provenance inlays load straight off disk when the effective view was never opened via didOpen") {
            val (fx, ws) = fixtureWithSchema()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            // The command writes the view, which is not opened, so the server reads it from its file.
            fx.showEffectiveDefinition(appUri)
            val textFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.xdl")
            val viewUri = uriOf(textFile)

            val labels = fx.coordinator.computeInlayHints(viewUri).map(::labelText)
            labels shouldContain "@ config"
        }

        test("a corrupted sidecar (hash mismatch) degrades identically to a missing one") {
            val (fx, ws) = fixtureWithSchema()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            val (viewUri, _) = openEffectiveView(fx, ws, appUri, "app")
            val jsonFile = File(ws, ".gradle/xdl/lsp/effective/app.effective.json")
            jsonFile.writeText("{ not valid json")

            fx.coordinator.computeInlayHints(viewUri).shouldBeEmpty()
            fx.coordinator.computeCodeLenses(viewUri).shouldBeEmpty()
        }
    }

    test("a per-(key,leaf) poison renders a ⚠ inlay and a full contributors+detail hover at the map's anchor") {
        // A poisoned map entry has two contributors that do not depend on each other, which one `defaults` list
        // does not give. The test builds the tree by hand, and renders and writes it with no evaluation.
        val ws = tempdir().realpathed()
        val registry = buildRegistry(listOf(LspDoc("file:///s.xdls", "root T {\n  t {\n    name: String\n  }\n}\n")))
        val config = "t {\n  name \"x\"\n}\n"
        val parsed = DataParser.parse("file:///app.xdl", config)
        check(parsed is DataParseResult.Valid)
        val def = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap).definition!!
        val strType = def.record.properties.first { it.name == "name" }.type
        val mapType = ResolvedMap(strType, strType)
        val cleanEntry = CleanMapEntry(
            EffectivePrimitive(PrimitiveValue.Str("kotlin"), strType, -1, -1),
            EffectivePrimitive(PrimitiveValue.Str("1.9"), strType, -1, -1),
            ElementProvenance(CompositionOrigin.Config, CompositionOp.PUT),
        )
        val poisonedEntry = PoisonedMapEntry(
            EffectivePrimitive(PrimitiveValue.Str("groovy"), strType, -1, -1),
            listOf(PoisonContributor("plugin-a = \"4.0\""), PoisonContributor("plugin-b = \"5.0\"")),
            "incomparable — neither depends on the other",
        )
        val composed = EffectiveComposedMap(
            entries = listOf(poisonedEntry, cleanEntry), removed = emptyList(), type = mapType, loc = -1, endLoc = -1,
        )
        val prop = EffectiveProperty("versions", mapType, composed, Provenance.Composed, nameLoc = 6, nameEndLoc = 14)
        val doctored = def.copy(record = def.record.copy(properties = listOf(prop)))

        val rendered = EffectiveViewRenderer.render(doctored)
        val sourceUri = "file:///app.gradle.xdl"
        val header = EffectiveViewSidecarHeader(
            sourceUri = sourceUri,
            sourceGeneration = 1,
            renderedSha256 = EffectiveViewSidecarCodec.sha256(rendered.text),
            contextId = "build:root",
        )
        val sidecarText = EffectiveViewSidecarCodec.write(header, rendered.spans)
        val paths = EffectiveViewFiles.materialize(ws.toPath(), sourceUri, rendered.text, sidecarText)
        paths.shouldNotBeNull()

        val fx = CoordinatorFixture()
        val viewUri = Uris.toUri(paths.textFile)
        fx.coordinator.onDidOpen(TextDocumentItem(viewUri, "xdl", 1, rendered.text))
        fx.awaitIdle()

        val labels = fx.coordinator.computeInlayHints(viewUri).map(::labelText)
        labels shouldContain "⚠"

        val bracketOffset = rendered.text.indexOf('[', rendered.text.indexOf("versions"))
        val hover = fx.coordinator.computeHover(viewUri, offsetToPosition(rendered.text, bracketOffset))
        hover.shouldNotBeNull()
        hover.contents.right.value shouldBe
            "⚠ conflicting defaults: plugin-a = \"4.0\" vs plugin-b = \"5.0\" (incomparable — neither depends on the other)"
    }
})

/** The text of the label of [h], a string or a list of parts. */
private fun labelText(h: InlayHint): String =
    if (h.label.isLeft) h.label.left else h.label.right.joinToString("") { it.value }
