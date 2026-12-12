package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.InsertTextFormat
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import xdl.defaults.DefaultsComposer
import xdl.defaults.PresetTable
import xdl.lsp.support.crossFileFixture

/**
 * Completion at a qualified head, at a dotted partial and in a symbol literal with dots
 * (`docs/specs/defaults-as-typed-data.md` §3.1).
 *
 * Each position that offers a dotted partial nothing has a control, a bare partial that completes, since
 * [crossFileFixture] gives an empty registry when the schemas do not build.
 */
class QualifiedHeadCompletionSpec : FunSpec({

    val x = """
        package x

        type Scope = Symbol where it in [:api, :impl]

        type Dotted = Symbol where it in [:a.b, :a.c]

        record Dep { version: String?, scope: Scope? }

        record Other { flag: Bool? }

        type U = Dep | Other

        type UD = Dep | Dotted

        /// Record branches in three packages, one of them nested.
        type W = a.Coord | Other | com.example.Deep

        root Host {
          host {
            defaults: [default]?
            presets: [String: default]?
            name: String?
            m: [String: Int]?
            w: W?
            ws: [W]?
            wm: [String: W]?
            coord: a.Coord?
          }
        }

        root T {
          t {
            u: U?
            scopes: [Dotted]?
            d: Dotted?
            ud: UD?
            uds: [UD]?
            dm: [String: Dotted]?
            udm: [String: UD]?
          }
        }
    """.trimIndent()

    // `a` and `b` both declare a root with the block name `app`.
    val a = """
        package a

        record Coord { version: String? }

        trait Named { name: String? }

        /// Quotation-only: every property a rule slot, so it heads no solo rule.
        trait Rules { rules: [default]? }

        root App {
          app {
            fromA: Int?
          }
        }

        extension Extra for App {
          extra {
            e: Int?
          }
        }
    """.trimIndent()

    val b = """
        package b

        root App {
          app {
            fromB: Int?
          }
        }
    """.trimIndent()

    // A package that declares the block name `dup` twice.
    val d = """
        package d

        root One { dup { one: Int? } }

        root Two { dup { two: Int? } }

        root Three { three { t: Int? } }
    """.trimIndent()

    val deep = """
        package com.example

        root Lib { lib { v: Int? } }

        record Deep { v: Int? }

        trait DeepTrait { t: Int? }
    """.trimIndent()

    val fx = crossFileFixture(
        "file:///x.xdls" to x,
        "file:///a.xdls" to a,
        "file:///b.xdls" to b,
        "file:///d.xdls" to d,
        "file:///deep.xdls" to deep,
    )

    /** The completion context at the `|` caret of [text]. */
    fun probe(text: String): CompletionContext {
        val cursor = text.indexOf('|').also { check(it >= 0) { "mark the cursor with '|'" } }
        return CompletionContext.probe(text.removeRange(cursor, cursor + 1), cursor)
    }

    /** The completion context and the items at the `|` caret of [text]. */
    fun completeItems(text: String, presets: PresetTable = PresetTable.EMPTY): Pair<CompletionContext, List<CompletionItem>> {
        val ctx = probe(text)
        val source = text.replace("|", "")
        val sourceMap = xdl.data.Parser.parse("file:///t.xdl", source).sourceMap
        return ctx to Completions.computeFor(ctx, fx.registry, fx.index, presets, sourceMap)
    }

    /** [completeItems], with each item by its label. */
    fun complete(text: String, presets: PresetTable = PresetTable.EMPTY): Pair<CompletionContext, List<String>> {
        val (ctx, items) = completeItems(text, presets)
        return ctx to items.map { it.label }
    }

    /**
     * The LSP range that a qualified item replaces in [text], whose `|` marks the caret. It runs from after the last
     * dot before the caret to the end of the dotted name.
     */
    fun lastSegmentRange(text: String): Range {
        val cursor = text.indexOf('|')
        val source = text.removeRange(cursor, cursor + 1)
        val start = source.lastIndexOf('.', cursor - 1) + 1
        var end = cursor
        while (end < source.length && (source[end].isLetterOrDigit() || source[end] in "_-.")) end++
        fun position(offset: Int): Position {
            val lineStart = source.lastIndexOf('\n', offset - 1) + 1
            return Position(source.substring(0, offset).count { it == '\n' }, offset - lineStart)
        }
        return Range(position(start), position(end))
    }

    /** Asserts that each item replaces only the last segment of [text], and that its `filterText` is its label. */
    fun List<CompletionItem>.shouldReplaceLastSegmentOf(text: String) {
        shouldNotBeEmpty()
        for (item in this) withClue(item.label) {
            val edit = item.textEdit.shouldNotBeNull().left
            edit.range shouldBe lastSegmentRange(text)
            edit.newText shouldBe item.insertText
            item.filterText shouldBe item.label
        }
    }

    /** The package segments of the schemas, none of which completion offers at a bare partial. */
    val packageNames = setOf("a", "b", "d", "x", "com", "example")

    // The value positions of a symbol member, each for only the `Symbol` set and for a union of the set and a record
    // branch. `%` marks the partial.
    val set = listOf(":a.b", ":a.c")
    val union = listOf(":a.b", ":a.c", "Dep")
    val symbolPositions = listOf(
        "d %|" to set, "ud %|" to union, // a property's own value
        "scopes [ %| ]" to set, "uds [ %| ]" to union, // a list element
        "dm [ k: %| ]" to set, "udm [ k: %| ]" to union, // a map value
    )
    // A bare `:` stands for a literal whose name is not typed yet.
    val symbolPartials = listOf(":", ":a", ":a.", ":a.b")

    test("a dotted head reads as ONE component, so its body still completes") {
        val (ctx, labels) = complete("host {\n  defaults [\n    x.Dep {\n      |\n    }\n  ]\n}\n")

        val record = ctx.shouldBeInstanceOf<CompletionContext.TypedRecordValue>()
        // One component as written, and not the two components `x` and `Dep` of an intersection.
        record.recordName shouldBe "x.Dep"
        record.compoundNames shouldBe listOf("x.Dep")
        labels shouldBe listOf("scope", "version")
    }

    test("a dotted head at a named rule reads as ONE component too, so its body still completes") {
        val (ctx, labels) = complete("host {\n  presets [\n    k: x.Dep {\n      |\n    }\n  ]\n}\n")

        val record = ctx.shouldBeInstanceOf<CompletionContext.TypedRecordValue>()
        record.recordName shouldBe "x.Dep"
        record.compoundNames shouldBe listOf("x.Dep")
        labels shouldBe listOf("scope", "version")
    }

    test("a qualified typed record at VALUE position completes its body") {
        // A union-typed property outside any `[default]` list, and not a rule head.
        val (ctx, labels) = complete("t {\n  u x.Dep {\n    |\n  }\n}\n")

        ctx.shouldBeInstanceOf<CompletionContext.TypedRecordValue>().recordName shouldBe "x.Dep"
        labels shouldBe listOf("scope", "version")
    }

    test("a property inside a qualified typed record completes its values") {
        complete("t {\n  u x.Dep {\n    scope |\n  }\n}\n").second shouldBe listOf(":api", ":impl")
    }

    test("a compound head of qualified components still reads as two") {
        val record = probe("host {\n  defaults [\n    a.T & b.U {\n      |\n    }\n  ]\n}\n")
            .shouldBeInstanceOf<CompletionContext.TypedRecordValue>()

        record.compoundNames shouldBe listOf("a.T", "b.U")
        record.recordName shouldBe "b.U"
    }

    test("the probe records the qualifier typed and the span to the end of the dotted run") {
        // A cursor after a trailing dot, and cursors inside a segment, whose span runs past them; see
        // `CompletionContext.QualifiedPartial`.
        for ((text, expected) in listOf(
            "a.|\n" to CompletionContext.QualifiedPartial(listOf("a"), 2, 2),
            "a.a|pp\n" to CompletionContext.QualifiedPartial(listOf("a"), 2, 5),
            "com.example.l|\n" to CompletionContext.QualifiedPartial(listOf("com", "example"), 12, 13),
            // A cursor in an inner segment, whose span holds `example.lib`.
            "com.ex|ample.lib\n" to CompletionContext.QualifiedPartial(listOf("com"), 4, 15),
        )) withClue(text) {
            probe(text).shouldBeInstanceOf<CompletionContext.TopLevel>().qualifiedPartial shouldBe expected
        }
    }

    test("a dot AFTER the cursor does not make the partial qualified") {
        probe("host {\n  defaults [\n    |x.Dep\n  ]\n}\n")
            .shouldBeInstanceOf<CompletionContext.ValuePosition>().qualifiedPartial shouldBe null
    }

    context("the top level") {
        test("the top level offers a package's qualified block names, a shared one included") {
            // `app` is the block name that `a` and `b` share.
            for ((partial, expected) in listOf(
                "a." to listOf("app"),
                "a.ap" to listOf("app"),
                "b." to listOf("app"),
                "x." to listOf("host", "t"),
                // `d` declares the block name `dup` twice.
                "d." to listOf("three"),
            )) withClue(partial) {
                val text = "$partial|\n"
                val (ctx, items) = completeItems(text)

                ctx.shouldBeInstanceOf<CompletionContext.TopLevel>().qualifiedPartial.shouldNotBeNull()
                items.map { it.label } shouldBe expected
                items.shouldReplaceLastSegmentOf(text)
            }
        }

        test("a qualified block name item scaffolds the body as a bare one does, over the last segment only") {
            val text = "a.a|pp\n"
            val item = completeItems(text).second.single()

            item.kind shouldBe CompletionItemKind.Class
            item.detail shouldBe "root App"
            item.insertTextFormat shouldBe InsertTextFormat.Snippet
            item.textEdit.left.newText shouldBe "app {\n  \$0\n}"
            item.textEdit.left.range shouldBe Range(Position(0, 2), Position(0, 5))
        }

        test("the top level drills into a nested package one segment at a time") {
            val (_, items) = completeItems("com.|\n")

            val segment = items.single()
            segment.label shouldBe "example"
            segment.kind shouldBe CompletionItemKind.Module
            segment.detail shouldBe "package com.example"
            segment.insertTextFormat shouldBe InsertTextFormat.PlainText
            segment.textEdit.left.newText shouldBe "example."
            segment.command.command shouldBe ClientCommands.TRIGGER_SUGGEST
            items.shouldReplaceLastSegmentOf("com.|\n")

            complete("com.example.|\n").second shouldBe listOf("lib")
        }

        test("a bare top-level partial is offered no package name") {
            for (text in listOf("|\n", "co|\n", "ex|\n")) withClue(text) {
                val (ctx, items) = completeItems(text)

                ctx.shouldBeInstanceOf<CompletionContext.TopLevel>().qualifiedPartial shouldBe null
                // The list leaves out the shared block names `app` and `dup`.
                items.map { it.label } shouldBe listOf("host", "lib", "t", "three")
                items.none { it.detail.orEmpty().startsWith("package") } shouldBe true
            }
        }
    }

    context("rule heads") {
        test("an ambient rule head offers the package's declared names, never a block name") {
            for ((partial, expected) in listOf(
                // `Rules` is a quotation-only trait, and `app` and `extra` are block names.
                "a." to listOf("App", "Coord", "Extra", "Named"),
                "a.Co" to listOf("App", "Coord", "Extra", "Named"),
                "x." to listOf("Dep", "Host", "Other", "T"),
                "com." to listOf("example"),
                "com.example." to listOf("Deep", "DeepTrait", "Lib"),
            )) withClue(partial) {
                val text = "host {\n  defaults [\n    $partial|\n  ]\n}\n"
                val (ctx, items) = completeItems(text)

                ctx.shouldBeInstanceOf<CompletionContext.ValuePosition>().qualifiedPartial.shouldNotBeNull()
                items.map { it.label } shouldBe expected
                items.shouldReplaceLastSegmentOf(text)
            }
        }

        test("a qualified rule-head item scaffolds a rule named by the declaration") {
            val items = completeItems("host {\n  defaults [\n    a.|\n  ]\n}\n").second.associateBy { it.label }

            items.getValue("App").detail shouldBe "root App"
            items.getValue("Extra").detail shouldBe "extension Extra"
            items.getValue("Coord").detail shouldBe "record Coord"
            items.getValue("Named").detail shouldBe "trait Named"
            items.getValue("Coord").textEdit.left.newText shouldBe "Coord {\n  \$0\n}"
        }

        test("a compound continuation offers the package's traits, never a record") {
            for ((partial, expected) in listOf(
                // `Rules` is a quotation-only trait. The row already names `Named`.
                "a." to listOf("Rules"),
                "com." to listOf("example"),
                "com.example." to listOf("DeepTrait"),
                // `x` declares records and roots but no trait.
                "x." to emptyList(),
            )) withClue(partial) {
                val text = "host {\n  defaults [\n    a.Named & $partial|\n  ]\n}\n"
                val (ctx, labels) = complete(text)

                val value = ctx.shouldBeInstanceOf<CompletionContext.ValuePosition>()
                // A compound continuation and a qualified partial at once.
                value.ruleHeadCompound shouldBe true
                value.qualifiedPartial.shouldNotBeNull()
                labels shouldBe expected
            }
        }

        test("a compound continuation never offers a trait the row already names, however it was spelled") {
            // `Named` and `a.Named` spell one trait, which a component may not repeat
            // (`docs/specs/defaults-as-typed-data.md` §3.1).
            for (written in listOf("a.Named", "Named")) withClue(written) {
                val text = "host {\n  defaults [\n    $written & a.|\n  ]\n}\n"
                val (ctx, labels) = complete(text)

                ctx.shouldBeInstanceOf<CompletionContext.ValuePosition>().ruleHeadWritten shouldBe listOf(written)
                labels shouldBe listOf("Rules")
            }
        }

        test("a named rule head offers the package's concrete declarations and never a preset name") {
            val presets = run {
                val config = "host {\n  presets [\n    myCoord: Coord { version \"1\" }\n  ]\n}\n"
                val file = (xdl.data.Parser.parse("file:///p.xdl", config) as xdl.data.ParseResult.Valid).file
                DefaultsComposer.resolve(
                    fx.registry,
                    DefaultsComposer.extract("file:///p.xdl", file, fx.registry),
                    layer = "settings",
                    presetInputs = DefaultsComposer.extractPresets("file:///p.xdl", file, fx.registry),
                ).presets
            }
            // The control, a bare head of a named rule, which is offered the presets of the table.
            complete("host {\n  presets [\n    k: |\n  ]\n}\n", presets).second.contains("myCoord") shouldBe true

            // `k:a.` stands for a key with no space before its head. Its `:` separates the entry, and does not open a
            // symbol.
            for (row in listOf("k: a.", "k:a.")) withClue(row) {
                val text = "host {\n  presets [\n    $row|\n  ]\n}\n"
                val (ctx, items) = completeItems(text, presets)

                val value = ctx.shouldBeInstanceOf<CompletionContext.ValuePosition>()
                value.ruleKeyName shouldBe "k"
                value.qualifiedPartial.shouldNotBeNull()
                // No trait, which is not invocable, and no preset name (`docs/specs/defaults-as-typed-data.md` §3.1).
                items.map { it.label } shouldBe listOf("App", "Coord", "Extra")
                items.shouldReplaceLastSegmentOf(text)
            }
            complete("host {\n  presets [\n    k: com.example.|\n  ]\n}\n", presets).second shouldBe listOf("Deep", "Lib")
        }
    }

    context("value position") {
        test("a union value offers each record branch its package spells, as a typed head") {
            for ((position, expected) in listOf(
                "w a.|" to listOf("Coord"),
                "w x.|" to listOf("Other"),
                "w com.|" to listOf("example"),
                "w com.example.|" to listOf("Deep"),
                "w b.|" to emptyList(),
                // A list element and a map value are head positions of their own.
                "ws [ a.| ]" to listOf("Coord"),
                "wm [ k: com.example.| ]" to listOf("Deep"),
            )) withClue(position) {
                val text = "host {\n  $position\n}\n"
                val (ctx, items) = completeItems(text)

                ctx.shouldBeInstanceOf<CompletionContext.ValuePosition>().qualifiedPartial.shouldNotBeNull()
                items.map { it.label } shouldBe expected
                if (expected.isNotEmpty()) items.shouldReplaceLastSegmentOf(text)
            }
            completeItems("host {\n  w a.|\n}\n").second.single().textEdit.left.newText shouldBe "Coord {}"
            complete("t {\n  u x.De|\n}\n").second shouldBe listOf("Dep", "Other")
        }

        test("the same dotted partial without its colon is a head partial where a head could be written") {
            // `UD` is a union with a record branch, so a typed head may stand here. With no `:`, `x.` is a qualified
            // name.
            val (ctx, labels) = complete("t {\n  ud x.|\n}\n")

            ctx.shouldBeInstanceOf<CompletionContext.ValuePosition>().qualifiedPartial.shouldNotBeNull()
            labels shouldBe listOf("Dep")
            complete("t {\n  ud a.|\n}\n").second shouldBe emptyList()
        }
    }

    context("where no qualified name is legal") {
        test("a dotted partial is offered nothing where no qualified name is legal") {
            for ((dotted, bare) in listOf(
                // A property name, and the activation of an extension (`extra` applies to `a.app`).
                "host {\n  a.|\n}\n" to "host {\n  |\n}\n",
                "a.app {\n  a.ex|\n}\n" to "a.app {\n  |\n}\n",
                // An anonymous element's property name.
                "host {\n  ws [{ a.| }]\n}\n" to "host {\n  ws [{ | }]\n}\n",
                // A plain value, a `Symbol` set, a map key.
                "host {\n  name a.|\n}\n" to "host {\n  name |\n}\n",
                "t {\n  d a.|\n}\n" to "t {\n  d |\n}\n",
                "host {\n  m [ a.| ]\n}\n" to "host {\n  m [ | ]\n}\n",
                // A record-typed value, where a head only invokes a preset (`docs/specs/presets-spec.md` §6.2), and
                // a preset name is never qualified.
                "host {\n  coord a.|\n}\n" to "host {\n  coord |\n}\n",
            )) withClue(dotted) {
                complete(dotted).second shouldBe emptyList()
                complete(bare).second.shouldNotBeEmpty()
            }
        }

        test("a dotted property name is its own context, not the fall-through the effective tree overrides") {
            probe("host {\n  a.|\n}\n") shouldBe CompletionContext.NoQualifiedName
            probe("a.app {\n  x.ex|\n}\n") shouldBe CompletionContext.NoQualifiedName
        }

        test("a bare partial is offered no package name at any head position") {
            for (text in listOf(
                "host {\n  defaults [\n    co|\n  ]\n}\n",
                "host {\n  defaults [\n    a.Named & co|\n  ]\n}\n",
                "host {\n  presets [\n    k: co|\n  ]\n}\n",
                "host {\n  w co|\n}\n",
                "host {\n  co|\n}\n",
            )) withClue(text) {
                val (_, items) = completeItems(text)

                items.shouldNotBeEmpty()
                items.none { it.label in packageNames } shouldBe true
                items.none { it.detail.orEmpty().startsWith("package") } shouldBe true
                items.none { it.textEdit != null } shouldBe true
            }
        }
    }

    context("symbol literals") {
        test("a symbol member completes at every value position, dotted or not, the set alone or in a union") {
            // `:a.b` is one symbol token, whose dots are its own (`docs/specs/defaults-as-typed-data.md` §3.1). A
            // union of the set and a record branch offers what it offers at any other value partial.
            for ((position, expected) in symbolPositions) {
                for (partial in symbolPartials) {
                    val text = "t {\n  ${position.replace("%", partial)}\n}\n"
                    withClue(text) {
                        val (ctx, labels) = complete(text)

                        ctx.shouldBeInstanceOf<CompletionContext.ValuePosition>().qualifiedPartial shouldBe null
                        labels shouldBe expected
                    }
                }
            }
        }

        test("every item at a symbol partial replaces the literal from its colon to the cursor") {
            // The range of every item, the record scaffold of the union included, covers the literal; see
            // `replacingSymbol` in `Completions.kt` in `:xdl-lsp-core`.
            for ((position, expected) in symbolPositions) {
                for (partial in symbolPartials) {
                    val text = "t {\n  ${position.replace("%", partial)}\n}\n"
                    withClue(text) {
                        val (ctx, items) = completeItems(text)
                        val cursor = text.indexOf('|')
                        val lineStart = text.lastIndexOf('\n', cursor) + 1

                        ctx.shouldBeInstanceOf<CompletionContext.ValuePosition>().symbolPartial shouldBe
                            CompletionContext.SymbolPartial(cursor - partial.length, cursor)
                        items.map { it.label } shouldBe expected
                        for (item in items) {
                            val edit = item.textEdit.shouldNotBeNull().left
                            edit.range shouldBe Range(
                                Position(1, cursor - partial.length - lineStart),
                                Position(1, cursor - lineStart),
                            )
                            edit.newText shouldBe item.insertText
                        }
                    }
                }
            }
        }

        test("an item outside a symbol literal or a dotted name carries no edit") {
            for (text in listOf(
                "t {\n  d |\n}\n", // nothing typed yet
                "t {\n  d |:a.b\n}\n", // the cursor before the `:`
                "t {\n  u De|\n}\n", // a bare name
                "t {\n  scopes [ :a.b, | ]\n}\n", // after a finished literal
                "t {\n  u x.Dep {\n    scope |\n  }\n}\n",
            )) {
                withClue(text) {
                    val (ctx, items) = completeItems(text)

                    ctx.shouldBeInstanceOf<CompletionContext.ValuePosition>().symbolPartial shouldBe null
                    items.shouldNotBeEmpty()
                    items.forEach { it.textEdit shouldBe null }
                }
            }
        }
    }
})
