package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.MarkupContent
import org.eclipse.lsp4j.Position
import xdl.eval.DiagnosticCodes
import xdl.lsp.support.CoordinatorFixture

/**
 * The `///` doc references of a schema through the [Coordinator], by the rules of
 * `docs/specs/xdls-doc-references.md` §5: their two warnings, published with the other schema diagnostics of the
 * document and withdrawn when the reference resolves, and their hover, goto and hover links. The warnings come from
 * the universe build ([Universe.docWarnings]).
 */
class CoordinatorDocReferencesSpec : FunSpec({

    fun docDiagnostics(fx: CoordinatorFixture, uri: String) =
        fx.client.latestDiagnostics(uri).filter { Diagnostics.codeOf(it)?.startsWith("W-DOC-") == true }

    test("an unresolved doc reference publishes a located W-class warning") {
        val fx = CoordinatorFixture()
        fx.openSchema(
            "file:///a.xdls",
            """
            /// See [Missing].
            record Cake {
              size: Int
            }
            """.trimIndent() + "\n",
        )
        fx.awaitIdle()

        val diagnostics = docDiagnostics(fx, "file:///a.xdls")
        diagnostics.size shouldBe 1
        val d = diagnostics.single()
        d.severity shouldBe DiagnosticSeverity.Warning
        Diagnostics.codeOf(d) shouldBe DiagnosticCodes.W_DOC_UNRESOLVED_REFERENCE
        Diagnostics.messageText(d) shouldBe "unresolved doc reference 'Missing'"
        d.source shouldBe Diagnostics.SOURCE_XDL_EVAL
        // The whole `[Missing]` form, after the 8 characters of `/// See `.
        d.range.start.line shouldBe 0
        d.range.start.character shouldBe 8
        d.range.end.line shouldBe 0
        d.range.end.character shouldBe 17
    }

    test("a resolvable reference publishes nothing, and fixing one withdraws the warning") {
        val fx = CoordinatorFixture()
        fx.openSchema(
            "file:///a.xdls",
            "/// See [Cak].\nrecord Cake {\n  size: Int\n}\n",
        )
        fx.awaitIdle()
        Diagnostics.messageText(docDiagnostics(fx, "file:///a.xdls").single()) shouldBe
            "unresolved doc reference 'Cak'; did you mean 'Cake'?"

        fx.change("file:///a.xdls", "/// See [Cake].\nrecord Cake {\n  size: Int\n}\n", version = 2)
        fx.awaitIdle()
        docDiagnostics(fx, "file:///a.xdls") shouldBe emptyList()
    }

    test("an ambiguous reference is reported with the R5 sentence") {
        val fx = CoordinatorFixture()
        fx.openSchema("file:///x.xdls", "package a\n\nrecord Dep { name: String }\n")
        fx.openSchema("file:///y.xdls", "package b\n\nrecord Dep { name: String }\n")
        fx.openSchema(
            "file:///c.xdls",
            "package c\n\nimport a\nimport b\n\n/// Holds a [Dep].\nrecord Box { size: Int }\n",
        )
        fx.awaitIdle()

        val d = docDiagnostics(fx, "file:///c.xdls").single()
        Diagnostics.codeOf(d) shouldBe DiagnosticCodes.W_DOC_AMBIGUOUS_REFERENCE
        Diagnostics.messageText(d) shouldBe "ambiguous doc reference 'Dep'; defined in 'a', 'b'"
    }

    test("a warning in another member document lands on that document's own uri") {
        val fx = CoordinatorFixture()
        fx.openSchema("file:///lib.xdls", "package lib\n\n/// Part of [Nope].\nrecord Dep { name: String }\n")
        fx.openSchema("file:///app.xdls", "package app\n\nimport lib\n\nrecord Box { dep: Dep }\n")
        fx.awaitIdle()

        docDiagnostics(fx, "file:///app.xdls") shouldBe emptyList()
        Diagnostics.messageText(docDiagnostics(fx, "file:///lib.xdls").single()) shouldBe "unresolved doc reference 'Nope'"
    }

    test("hover and goto reach a doc reference through the request path") {
        // The request path resolves the references of the document against the registry of its home universe.
        val fx = CoordinatorFixture()
        fx.openSchema(
            "file:///a.xdls",
            "/// Baked by [Bakery].\nrecord Cake {\n  size: Int\n}\n\n/// The place.\nroot Bakery {\n  bakery {\n    cake: Cake\n  }\n}\n",
        )
        fx.awaitIdle()

        val hover = fx.coordinator.computeHover("file:///a.xdls", Position(0, 16)).shouldNotBeNull()
        (hover.contents.right as MarkupContent).value shouldBe "**Bakery** (root)\n\nThe place."

        val location = fx.coordinator.computeDefinition("file:///a.xdls", Position(0, 16)).shouldNotBeNull()
        location.uri shouldBe "file:///a.xdls"
        location.range.start.line shouldBe 6
        location.range.start.character shouldBe 5
    }

    /** The position that the first doc-reference link of [hover] names (`docs/specs/xdls-doc-references.md` §5). */
    fun linkedPosition(hover: org.eclipse.lsp4j.Hover): Position {
        val markdown = (hover.contents.right as MarkupContent).value
        val m = Regex("""]\(file://[^)]*#L(\d+):(\d+)\)""").find(markdown)
        checkNotNull(m) { "hover carried no doc-reference link: $markdown" }
        // The line of the fragment is 1-based, and its character 0-based.
        return Position(m.groupValues[1].toInt() - 1, m.groupValues[2].toInt())
    }

    test("a hover link aims at the name, and its line start hovers the same declaration") {
        val fx = CoordinatorFixture()
        fx.openSchema(
            "file:///a.xdls",
            """
            /// Marks a Java component.
            trait JavaComponent

            /// Java library, see [JavaComponent].
            root JavaLibrary {
              javaLib {
                version: Int
              }
            }
            """.trimIndent() + "\n",
        )
        fx.awaitIdle()

        // The cursor is on the name `JavaLibrary`, whose hover holds its doc with the link.
        val source = fx.coordinator.computeHover("file:///a.xdls", Position(4, 12)).shouldNotBeNull()
        val target = linkedPosition(source)
        target shouldBe Position(1, 6) // the name of `JavaComponent`, not the start of its line

        val expected = "**JavaComponent** (trait)\n\nMarks a Java component."
        // The position of the link, and the start of its line, where a client that reads only the line opens it.
        for (position in listOf(target, Position(target.line, 0))) {
            val landed = fx.coordinator.computeHover("file:///a.xdls", position).shouldNotBeNull()
            (landed.contents.right as MarkupContent).value shouldBe expected
        }
    }

    test("a link to an undocumented declaration still hovers its declaration line") {
        val fx = CoordinatorFixture()
        fx.openSchema(
            "file:///a.xdls",
            """
            trait JavaComponent

            /// Java library, see [JavaComponent].
            root JavaLibrary {
              javaLib {
                version: Int
              }
            }
            """.trimIndent() + "\n",
        )
        fx.awaitIdle()

        val target = linkedPosition(fx.coordinator.computeHover("file:///a.xdls", Position(3, 12)).shouldNotBeNull())
        target shouldBe Position(0, 6)
        for (position in listOf(target, Position(target.line, 0))) {
            val landed = fx.coordinator.computeHover("file:///a.xdls", position).shouldNotBeNull()
            (landed.contents.right as MarkupContent).value shouldBe "**JavaComponent** (trait)"
        }
    }

    test("a link to a property aims at its name, and its indentation hovers the same property") {
        val fx = CoordinatorFixture()
        fx.openSchema(
            "file:///a.xdls",
            """
            record Cake {
              /// How many centimetres.
              size: Int
            }

            /// As wide as [Cake.size].
            record Tray {
              width: Int
            }
            """.trimIndent() + "\n",
        )
        fx.awaitIdle()

        val target = linkedPosition(fx.coordinator.computeHover("file:///a.xdls", Position(6, 9)).shouldNotBeNull())
        target shouldBe Position(2, 2) // the name of `size`, after the indentation

        val expected = "**Cake.size**: `Int`\n\nHow many centimetres."
        for (position in listOf(target, Position(target.line, 0))) {
            val landed = fx.coordinator.computeHover("file:///a.xdls", position).shouldNotBeNull()
            (landed.contents.right as MarkupContent).value shouldBe expected
        }
    }

    test("a declaration keyword is not a rename or find-references origin") {
        // A keyword and an indentation are hover positions only (`docs/specs/xdls-doc-references.md` §5).
        val fx = CoordinatorFixture()
        fx.openSchema(
            "file:///a.xdls",
            "record Cake {\n  size: Int\n}\n\nrecord Tray {\n  cake: Cake\n}\n",
        )
        fx.awaitIdle()

        // The name on the same line is both.
        fx.coordinator.computePrepareRename("file:///a.xdls", Position(0, 8)).shouldNotBeNull()
        fx.coordinator.computeReferences("file:///a.xdls", Position(0, 8), true).shouldNotBeEmpty()

        fx.coordinator.computePrepareRename("file:///a.xdls", Position(0, 2)).shouldBeNull()
        fx.coordinator.computeReferences("file:///a.xdls", Position(0, 2), true).shouldBeEmpty()

        // The indentation of a property line.
        fx.coordinator.computePrepareRename("file:///a.xdls", Position(1, 3)).shouldNotBeNull()
        fx.coordinator.computePrepareRename("file:///a.xdls", Position(1, 0)).shouldBeNull()
        fx.coordinator.computeReferences("file:///a.xdls", Position(1, 0), true).shouldBeEmpty()
    }
})
