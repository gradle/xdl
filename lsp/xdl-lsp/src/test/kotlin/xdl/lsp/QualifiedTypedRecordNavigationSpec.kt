package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.defaults.DefaultsComposer
import xdl.eval.DefaultsEnvironment
import xdl.lsp.support.cacheFirstXdl
import xdl.lsp.support.crossFileFixture
import xdl.lsp.support.loc
import xdl.lsp.support.offsetOf
import xdl.lsp.support.prepareRenameAt
import xdl.lsp.support.rangeOf
import xdl.lsp.support.referencesAt
import xdl.lsp.support.renameAt

/**
 * Hover, find-references and rename at a typed record whose head is qualified, `u a.R { … }`, which selects its union
 * branch by its qualified name (`docs/specs/defaults-as-typed-data.md` §3.1). The last segment of the head is the
 * reference to the record, as for a qualified `TypeRef` of a schema (`collectSchemaTypeRefs` in [FindReferences]).
 * `a.R` is written in the schema at three `TypeRef` positions: a union branch, a `for` target and a property type.
 */
class QualifiedTypedRecordNavigationSpec : FunSpec({

    val aUri = "file:///a.xdls"
    val bUri = "file:///b.xdls"
    val mainUri = "file:///main.xdls"
    val configUri = "file:///app.xdl"

    val aSchema = "package a\n\nrecord R { av: Int? }\n"
    val bSchema = "package b\n\nrecord S { bv: Int? }\n"
    val mainSchema = """
        package main

        import a
        import b

        type U = a.R | b.S

        root T {
          t {
            u: U?
          }
        }

        extension Metrics for a.R {
          metrics { enabled: Bool? }
        }

        record Holder { x: a.R }
    """.trimIndent() + "\n"

    val config = "t {\n  u a.R { av 1 }\n}\n"

    val fx = crossFileFixture(aUri to aSchema, bUri to bSchema, mainUri to mainSchema, configUri to config)

    val parsedConfig = DataParser.parse(configUri, config) as DataParseResult.Valid

    val declCursor = aSchema.offsetOf("record R", "R")

    test("find-references on the record reports every qualified occurrence by its last segment") {
        fx.referencesAt(aUri, declCursor) shouldContainExactlyInAnyOrder listOf(
            loc(aUri, 2, 7, 2, 8),                                    // the declaration
            Location(mainUri, mainSchema.rangeOf("a.R | b.S", "R")),  // union branch
            Location(mainUri, mainSchema.rangeOf("for a.R", "R")),    // extension target
            Location(mainUri, mainSchema.rangeOf("x: a.R", "R")),     // property type
            loc(configUri, 1, 6, 1, 7),                               // config head
        )
    }

    test("renaming the record keeps the head's package qualifier") {
        fx.renameAt(aUri, declCursor, "R2").changes[configUri] shouldBe
            listOf(TextEdit(Range(Position(1, 6), Position(1, 7)), "R2"))
    }

    test("prepareRename offers the last segment on the cached and the live path alike") {
        val cursor = config.offsetOf("a.R", "R")

        for (cached in listOf(true, false)) {
            val info = fx.prepareRenameAt(configUri, cursor, cached) ?: error("no rename offered (cached=$cached)")
            info.cursorRange shouldBe config.rangeOf("a.R", "R")
            info.currentName shouldBe "R"
        }
    }

    test("inside a [default] rule body the head's last segment is the reference too") {
        // The typed record in the body of a rule, whose tree `:xdl-defaults` builds, and not `evaluateRecord` in
        // `:xdl-eval`. The rule body is a second place that sets the range of the head.
        val hostSchema = """
            package main

            import a
            import b

            type U = a.R | b.S

            root T {
              t {
                u: U?
                defaults: [default]?
              }
            }
        """.trimIndent() + "\n"
        val ruleConfig = "t {\n  defaults [\n    t { u a.R { av 1 } }\n  ]\n}\n"
        val rule = crossFileFixture(aUri to aSchema, bUri to bSchema, mainUri to hostSchema, configUri to ruleConfig)

        rule.referencesAt(aUri, declCursor, includeDeclaration = false) shouldContainExactlyInAnyOrder listOf(
            loc(mainUri, 5, 11, 5, 12),
            loc(configUri, 2, 12, 2, 13),
        )
        rule.renameAt(aUri, declCursor, "R2").changes[configUri] shouldBe
            listOf(TextEdit(Range(Position(2, 12), Position(2, 13)), "R2"))
    }

    test("hover reads the record from anywhere in the head") {
        val start = config.offsetOf("a.R")
        for (offset in start until start + "a.R".length) {
            val hover = cacheFirstXdl(
                fx.registry, fx.index, parsedConfig, offset,
                fromCache = { found, sm, idx -> EffectiveValueHover.compute(found, sm, idx, DefaultsEnvironment.EMPTY, fx.registry) },
                fromLive = { element, idx -> HoverProvider.compute(element, fx.registry, idx) },
            ) ?: error("no hover at offset $offset")
            hover.contents.right.value shouldContain "a.R"
        }
    }

    test("the cached tree finds the record from anywhere in the head") {
        // A cursor on `a`, on `.` and on `R`, each on the written head, whose node has the range of its last segment.
        val definition = fx.effectiveDefinitions.getValue(configUri)
        val start = config.offsetOf("a.R")
        val found = (start until start + "a.R".length).map { EffectiveValueFinder.find(definition, it) }

        found.forEach { it.shouldBeInstanceOf<FoundNode.RecordName>() }
        found.distinct().size shouldBe 1
        found.first()!!.loc shouldBe config.offsetOf("a.R", "R")  // the range of the last segment
    }

    test("the cached hover shows the defaults in effect from anywhere in the head") {
        // A rule headed by `a.R`, which reaches every instance of `a.R`
        // (`docs/specs/composable-defaults-spec.md` §7.2).
        val hostSchema = "package host\n\nroot H {\n  h {\n    defaults: [default]?\n  }\n}\n"
        val hosted = crossFileFixture(
            aUri to aSchema, bUri to bSchema, mainUri to mainSchema, "file:///host.xdls" to hostSchema, configUri to config,
        )
        val host = DataParser.parse("host.xdl", "h {\n  defaults [\n    a.R { av 7 }\n  ]\n}\n") as DataParseResult.Valid
        val defaults = DefaultsComposer.resolve(
            hosted.registry, DefaultsComposer.extract("host.xdl", host.file, hosted.registry), "settings",
        ).environment
        val start = config.offsetOf("a.R")
        val hovers = (start until start + "a.R".length).map { offset ->
            cacheFirstXdl(
                hosted.registry, hosted.index, parsedConfig, offset,
                fromCache = { found, sm, idx -> EffectiveValueHover.compute(found, sm, idx, defaults, hosted.registry) },
                fromLive = { element, idx -> HoverProvider.compute(element, hosted.registry, idx) },
            ) ?: error("no hover at offset $offset")
        }

        hovers.forEach { it.contents.right.value shouldContain "Defaults in effect" }
        hovers.distinct().size shouldBe 1
    }
})
