package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.text.DocKindPrefix

/**
 * The [SchemaCompletionContext.DocReferencePosition] that [SchemaCompletionContext.probe] reads at a doc reference
 * typed up to the cursor in a `///` run, and the texts where it reads none (`docs/specs/xdls-doc-references.md` §2).
 */
class SchemaDocReferenceProbeSpec : FunSpec({

    fun probeAt(text: String): SchemaCompletionContext {
        val cursor = text.indexOf('|')
        check(cursor >= 0) { "test text must mark the cursor with '|'" }
        return SchemaCompletionContext.probe(text.replace("|", ""), cursor)
    }

    fun docRef(kindPrefix: DocKindPrefix?, qualifier: String?, partial: String) =
        SchemaCompletionContext.DocReferencePosition(kindPrefix, qualifier, partial)

    test("a bare partial name after `[`") {
        probeAt("/// See [Fo|\nrecord R { a: Int }\n") shouldBe docRef(null, null, "Fo")
    }

    test("the empty partial name immediately after `[`") {
        probeAt("/// See [|\nrecord R { a: Int }\n") shouldBe docRef(null, null, "")
    }

    test("a dotted member reference") {
        probeAt("/// See [Decl.pr|\nrecord R { a: Int }\n") shouldBe docRef(null, "Decl", "pr")
    }

    test("a package-qualified reference keeps every committed segment as the qualifier") {
        probeAt("/// See [a.b.C|\nrecord R { a: Int }\n") shouldBe docRef(null, "a.b", "C")
    }

    test("kind prefixes") {
        probeAt("/// See [root:ja|\nrecord R { a: Int }\n") shouldBe docRef(DocKindPrefix.Root, null, "ja")
        probeAt("/// See [extension:|\nrecord R { a: Int }\n") shouldBe docRef(DocKindPrefix.Extension, null, "")
    }

    test("the target half of a two-part form") {
        probeAt("/// See [the shop][Bak|\nrecord R { a: Int }\n") shouldBe docRef(null, null, "Bak")
    }

    test("a continuation line of a /// run") {
        probeAt("/// A record.\n///\n/// See [Fo|\nrecord R { a: Int }\n") shouldBe docRef(null, null, "Fo")
    }

    test("an indented continuation line") {
        probeAt("record R {\n  /// See [Fo|\n  a: Int\n}\n") shouldBe docRef(null, null, "Fo")
    }

    test("a half-typed shape tail after a `.`") {
        // A `[` after the `.` starts a shape, the name of a list or map branch of a union
        // (`docs/specs/xdls-doc-references.md` §2), and not a second form.
        probeAt("/// See [U.[|\nrecord R { a: Int }\n") shouldBe docRef(null, "U", "[")
        probeAt("/// See [U.[:|\nrecord R { a: Int }\n") shouldBe docRef(null, "U", "[:")
        probeAt("/// See [a.b.U.[|\nrecord R { a: Int }\n") shouldBe docRef(null, "a.b.U", "[")
    }

    context("everything the form is NOT") {
        test("whitespace inside the brackets disqualifies the form") {
            probeAt("/// See [not a re|\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
        }

        test("an escaped bracket opens no reference") {
            probeAt("/// See \\[Fo|\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
        }

        test("a doubly-escaped bracket does open one") {
            probeAt("/// See \\\\[Fo|\nrecord R { a: Int }\n") shouldBe docRef(null, null, "Fo")
        }

        test("an image is not a reference, in either half") {
            probeAt("/// See ![al|\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
            probeAt("/// See ![alt][Fo|\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
        }

        test("an unadmitted kind prefix is not a reference") {
            probeAt("/// See [record:Fo|\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
        }

        test("a segment that does not start with an identifier character is not a reference") {
            probeAt("/// See [1Bad|\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
        }

        test("a plain // comment is not a doc comment") {
            probeAt("// See [Fo|\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
        }

        test("no bracket before the cursor") {
            probeAt("/// See Fo|\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
        }

        test("a cursor on the /// marker itself") {
            probeAt("//|/ See [Foo]\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
        }

        test("a `///` inside a raw string is not a doc comment") {
            probeAt("type P = String where it matches r\"\n/// See [Fo|\n\"\n") shouldBe
                SchemaCompletionContext.NotInBody
        }

        test("a bracket that is not a shape prefix is not a reference") {
            probeAt("/// See [U.[Fo|\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
            probeAt("/// See [U.[:x|\nrecord R { a: Int }\n") shouldBe SchemaCompletionContext.NotInBody
        }

        test("a doc reference position never yields declaration snippets") {
            val source = "/// See [\nrecord R { a: Int }\n"
            val parsed = xdl.schema.Parser.parse("s.xdls", source) as xdl.schema.ParseResult.Valid
            val registry = (SchemaRegistry.build(listOf(NamedSchema("s.xdls", source))) as RegistryBuildResult.Built).registry
            val items = Completions.computeForSchema(
                probeAt("/// See [|\nrecord R { a: Int }\n"),
                SchemaIndex.build(listOf(ParsedSchema("file:///s.xdls", parsed.file, parsed.sourceMap))),
                SchemaEditContext.from(source),
                DocReferences.scopeAt(parsed.file, source.indexOf('[') + 1),
                registry,
            )
            // The member of the enclosing declaration, then the declaration, and no snippet; see
            // `docReferenceItems` in `Completions.kt`.
            items.map { it.label } shouldBe listOf("a", "R")
        }
    }
})
