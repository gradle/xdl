package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextEdit
import java.io.File
import xdl.eval.QName
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.crossFileFixture
import xdl.lsp.support.offsetOf
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.rangeOf
import xdl.lsp.support.uriOf

/**
 * The features of the language server at a qualified top-level head, `a.app { … }`, which names a root by its
 * qualified block name (`docs/specs/root-block-names.md` §2.1). The element of the head carries the dotted text over
 * the range of its last segment ([NamedElement.BodyName]), and a rename rewrites only that segment.
 *
 * Every test but the last two runs in two universes. In the first, only `a` declares the block name `app`. In the
 * second, `b` declares it too, and only the qualified head reaches a root (§4.2).
 */
class QualifiedTopLevelHeadSpec : FunSpec({

    val aSchema = """
        package a

        trait Named {
          label: String?
        }

        record Lib {
          path: String?
        }

        type LibNotation = String | Lib

        record Dep {
          version: String?
        }

        root App with Named {
          app {
            name: String?
            port: Int?
            lib: LibNotation?
          }
        }

        extension Metrics for App {
          metrics {
            enabled: Bool?
          }
        }

        root Host {
          host {
            defaults: [default]?
          }
        }

        root Settings {
          settings {
            defaults: [default]?
            presets: [String: default]?
          }
        }
    """.trimIndent() + "\n"

    val bSchema = """
        package b

        root App {
          app {
            other: Int?
          }
        }
    """.trimIndent() + "\n"

    val appText = """
        a.app {
          name "x"
          metrics {
            enabled true
          }
        }
    """.trimIndent() + "\n"

    class Workspace(val fx: CoordinatorFixture, val root: File) {
        fun uri(path: String): String = uriOf(File(root, path))

        fun open(path: String, text: String): String {
            val uri = uri(path)
            fx.coordinator.onDidOpen(TextDocumentItem(uri, "xdl", 1, text))
            fx.awaitIdle()
            return uri
        }
    }

    /**
     * A workspace with a build-scripts context over [schemas], written under `schemas/`. With [withDefaultsHost], the
     * context declares the settings script as its defaults host.
     */
    fun workspace(schemas: Map<String, String>, withDefaultsHost: Boolean = false): Workspace {
        val ws = tempdir().realpathed()
        val fx = CoordinatorFixture()
        val files = schemas.map { (name, text) -> File(ws, "schemas/$name").apply { parentFile.mkdirs(); writeText(text) } }
        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                ContextManifest(
                    id = "build:root", displayName = "build:root", kind = "buildScripts",
                    selectors = listOf(FileSelector.ConfigScripts(ws.toPath())),
                    members = files.map { MemberRef(uriOf(it), readOnly = false) },
                    defaultsHosts = if (withDefaultsHost) listOf(DefaultsHost(ws.toPath(), "settings.gradle.xdl")) else emptyList(),
                ),
            ),
        )
        fx.awaitIdle()
        return Workspace(fx, ws)
    }

    val universes = listOf(
        "app declared once" to mapOf("a.xdls" to aSchema),
        "app shared by two packages" to mapOf("a.xdls" to aSchema, "b.xdls" to bSchema),
    )

    for ((universe, schemas) in universes) {
        val shared = schemas.size > 1

        context(universe) {

            test("hover anywhere on the head names package a's root, over the last segment") {
                val w = workspace(schemas)
                val appUri = w.open("app.gradle.xdl", appText)

                val start = appText.offsetOf("a.app")
                for (offset in start until start + "a.app".length) {
                    val hover = w.fx.coordinator.computeHover(appUri, offsetToPosition(appText, offset)).shouldNotBeNull()
                    hover.contents.right.value shouldContain "**a.App**"
                    hover.range shouldBe appText.rangeOf("a.app", "app")
                }
            }

            test("goto on the head lands on package a's declaration") {
                val w = workspace(schemas)
                val appUri = w.open("app.gradle.xdl", appText)

                val location = w.fx.coordinator.computeDefinition(appUri, offsetToPosition(appText, appText.offsetOf("a.app")))
                    .shouldNotBeNull()
                location.uri shouldBe w.uri("schemas/a.xdls")
                location.range shouldBe aSchema.rangeOf("root App", "App")
            }

            test("find-references from the head reports its last segment, never the package") {
                val w = workspace(schemas)
                val appUri = w.open("app.gradle.xdl", appText)

                val refs = w.fx.coordinator.computeReferences(
                    appUri, offsetToPosition(appText, appText.offsetOf("a.app", "app")), includeDeclaration = false,
                )

                refs shouldContain Location(appUri, appText.rangeOf("a.app", "app"))
                refs.filter { it.uri == appUri } shouldBe listOf(Location(appUri, appText.rangeOf("a.app", "app")))
                refs.none { it.uri == w.uri("schemas/b.xdls") } shouldBe true
            }

            test("renaming the block name from the schema rewrites the head's last segment only") {
                val w = workspace(schemas)
                val appUri = w.open("app.gradle.xdl", appText)
                val aUri = w.uri("schemas/a.xdls")

                val edit = w.fx.coordinator.computeRename(aUri, offsetToPosition(aSchema, aSchema.offsetOf("app {")), "web").get()

                edit.changes[appUri] shouldBe listOf(TextEdit(appText.rangeOf("a.app", "app"), "web"))
                edit.changes[aUri] shouldBe listOf(TextEdit(aSchema.rangeOf("app {", "app"), "web"))
                edit.changes.keys shouldNotContain w.uri("schemas/b.xdls")
            }

            test("renaming from the head prepares and rewrites the last segment only") {
                val w = workspace(schemas)
                val appUri = w.open("app.gradle.xdl", appText)
                val onHead = offsetToPosition(appText, appText.offsetOf("a.app"))

                w.fx.coordinator.computePrepareRename(appUri, onHead).shouldNotBeNull().cursorRange shouldBe
                    appText.rangeOf("a.app", "app")
                val edit = w.fx.coordinator.computeRename(appUri, onHead, "web").get()

                edit.changes[appUri] shouldBe listOf(TextEdit(appText.rangeOf("a.app", "app"), "web"))
                edit.changes[w.uri("schemas/a.xdls")] shouldBe listOf(TextEdit(aSchema.rangeOf("app {", "app"), "web"))
            }

            test("completion inside the qualified body offers the root's root properties and activations") {
                val w = workspace(schemas)
                val text = "a.app {\n  \n}\n"
                val appUri = w.open("app.gradle.xdl", text)

                val labels = w.fx.coordinator.computeCompletion(appUri, Position(1, 2)).map { it.label }

                labels shouldContainAll listOf("name", "port", "lib", "label", "metrics")
                labels shouldNotContain "other"
            }

            test("completion at a value position inside the qualified body reads the property's type") {
                val w = workspace(schemas)
                val text = "a.app {\n  lib \n}\n"
                val appUri = w.open("app.gradle.xdl", text)

                w.fx.coordinator.computeCompletion(appUri, Position(1, 6)).shouldNotBeEmpty()
            }

            test("the outline names the head as written") {
                val w = workspace(schemas)
                val appUri = w.open("app.gradle.xdl", appText)

                val symbol = w.fx.coordinator.computeDocumentSymbols(appUri).single()
                symbol.name shouldBe "a.app"
                symbol.selectionRange shouldBe appText.rangeOf("a.app")
                symbol.children.map { it.name } shouldBe listOf("name", "metrics")
            }

            test("a qualified host's rule heads are references, from the rule and from the declaration") {
                // A host headed by its qualified block name keeps its rules (`docs/specs/root-block-names.md` §6.1).
                val w = workspace(schemas)
                val hostText = "a.host {\n  defaults [\n    Dep { version \"1\" }\n  ]\n}\n"
                val hostUri = w.open("host.gradle.xdl", hostText)
                val ruleHead = Location(hostUri, hostText.rangeOf("Dep {", "Dep"))

                w.fx.coordinator.computeReferences(
                    hostUri, offsetToPosition(hostText, hostText.offsetOf("Dep {")), includeDeclaration = true,
                ) shouldContain ruleHead
                w.fx.coordinator.computeReferences(
                    w.uri("schemas/a.xdls"), offsetToPosition(aSchema, aSchema.offsetOf("record Dep", "Dep")),
                    includeDeclaration = false,
                ) shouldContain ruleHead
            }

            test("a preset invoked inside a qualified body is one of its references") {
                val w = workspace(schemas, withDefaultsHost = true)
                val settingsText = "settings {\n  presets [\n    fast: metrics { enabled true }\n  ]\n}\n"
                val settingsUri = w.open("settings.gradle.xdl", settingsText)
                val projectText = "a.app {\n  fast {}\n}\n"
                val projectUri = w.open("app.gradle.xdl", projectText)

                val refs = w.fx.coordinator.computeReferences(
                    settingsUri, offsetToPosition(settingsText, settingsText.offsetOf("fast:")), includeDeclaration = true,
                )

                refs shouldContain Location(projectUri, projectText.rangeOf("fast {}", "fast"))
            }

            test("the effective view heads itself with a spelling that resolves, and hovers through it") {
                val w = workspace(schemas)
                val appUri = w.open("app.gradle.xdl", appText)

                val view = w.fx.showEffectiveDefinition(appUri)
                val head = if (shared) "a.app" else "app"
                view.lines().first() shouldBe "$head {"

                val viewFile = File(w.root, ".gradle/xdl/lsp/effective/app.effective.xdl")
                viewFile.readText() shouldBe view
                val viewUri = uriOf(viewFile)
                w.fx.coordinator.onDidOpen(TextDocumentItem(viewUri, "xdl", 1, view))
                w.fx.awaitIdle()

                fun hoverAt(needle: String): String =
                    w.fx.coordinator.computeHover(viewUri, offsetToPosition(view, view.offsetOf(needle)))
                        .shouldNotBeNull().contents.right.value

                hoverAt(head) shouldContain "**a.App**"
                hoverAt("name ").let { it shouldContain "name"; it shouldContain "String" }
                hoverAt("metrics ") shouldContain "a.Metrics"
                hoverAt("enabled ").let { it shouldContain "enabled"; it shouldContain "Bool" }
            }
        }
    }

    for ((universe, schemas) in universes) {
        context("$universe, live lane") {
            // The live lane reads the text where no cached tree classifies the cursor. That is the case in a document
            // being edited, at a position the tree does not cover, and in an effective view, which is not evaluated.
            val liveText = "a.app {\n  name \"x\"\n  metrics {\n    enabled true\n  }\n  lib {\n    path \"p\"\n  }\n}\n"
            val fx = crossFileFixture(
                *(schemas.map { (name, text) -> "file:///$name" to text } + ("file:///app.gradle.xdl" to liveText)).toTypedArray(),
            )
            val doc = fx.xdlDocs.single()
            val slots = RuleSlots.of(doc.file, fx.registry, doc.descriptorRole)

            fun hover(needle: String): String? {
                val element = NamedElementFinder.find(doc.file, liveText.offsetOf(needle), doc.sourceMap, slots) ?: return null
                return HoverProvider.compute(element, fx.registry, fx.index)?.contents?.right?.value
            }

            test("a property, an activation, and a property of the activation hover") {
                hover("name ").shouldNotBeNull() shouldContain "String"
                hover("metrics ").shouldNotBeNull() shouldContain "a.Metrics"
                hover("enabled ").shouldNotBeNull() shouldContain "Bool"
            }

            test("a property of an anonymous union-branch record resolves by structural inference") {
                hover("path ").shouldNotBeNull() shouldContain "String"
            }

            test("the head is a references and rename origin over its last segment") {
                val element = NamedElementFinder.find(doc.file, liveText.offsetOf("a.app"), doc.sourceMap, slots).shouldNotBeNull()

                val hit = CursorTarget.xdlHit(element, fx.registry, fx.index).shouldNotBeNull()

                hit.target shouldBe RefTarget.Decl(QName(listOf("a", "App")), DeclKind.Root)
                hit.range shouldBe liveText.rangeOf("a.app", "app")
                hit.currentText shouldBe "app"
                hit.facet shouldBe RenameFacet.BlockName
            }
        }
    }

    test("semantic tokens paint the package as namespace and the block name as a bare head") {
        // One universe, since the semantic tokens read no registry.
        val parsed = xdl.data.Parser.parse("app.gradle.xdl", appText) as xdl.data.ParseResult.Valid
        val tokens = SemanticTokens.forXdl(appText, parsed.sourceMap, parsed).filter { it.line == 0 }

        tokens.map { Triple(it.character, it.length, SemanticTokensLegend.tokenTypes[it.type]) } shouldBe listOf(
            Triple(0, 1, "namespace"),
            Triple(2, 3, "property"),
        )
    }

    test("a bare head naming a shared block name resolves nothing: no hover, no goto, no completion") {
        // The preset `app` stands for a preset that the shared block name shadows (`docs/specs/presets-spec.md` §6.1).
        val w = workspace(mapOf("a.xdls" to aSchema, "b.xdls" to bSchema), withDefaultsHost = true)
        w.open("settings.gradle.xdl", "settings {\n  presets [\n    app: a.App { port 1 }\n  ]\n}\n")
        val text = "app {\n  name \"x\"\n  \n}\n"
        val appUri = w.open("bare.gradle.xdl", text)
        val onHead = offsetToPosition(text, 0)

        w.fx.coordinator.computeHover(appUri, onHead).shouldBeNull()
        w.fx.coordinator.computeDefinition(appUri, onHead).shouldBeNull()
        w.fx.coordinator.computeHover(appUri, offsetToPosition(text, text.offsetOf("name"))).shouldBeNull()
        w.fx.coordinator.computeCompletion(appUri, Position(2, 2)).shouldBeEmpty()
    }
})
