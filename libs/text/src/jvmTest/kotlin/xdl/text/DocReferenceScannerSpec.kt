package xdl.text

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The reference grammar of `docs/specs/xdls-doc-references.md` §2 as [DocReferenceScanner.scan] reads it. The
 * cases cover the forms that are references, with their ranges, and the larger set that is not. A non-reference
 * must stay prose, with no diagnostic.
 */
class DocReferenceScannerSpec : FunSpec({

    fun sites(text: String): List<String> =
        DocReferenceScanner.scan(text).map { s ->
            "${s.name}@${s.start}..${s.end} target='${text.substring(s.targetStart, s.targetEnd)}'" +
                " display='${text.substring(s.displayStart, s.displayEnd)}'"
        }

    /** The names of the sites, for a case where the ranges are not the point. */
    fun names(text: String): List<String> = DocReferenceScanner.scan(text).map { it.name }

    /** The texts of the path's segments, for a case where their ranges are not the point. */
    fun DocReferenceSite.segmentTexts(): List<String> = segments.map { it.text }

    context("the shortcut form") {
        test("a bare name is both the target and the display") {
            sites("Part of a [FooRoot].") shouldBe
                listOf("FooRoot@10..19 target='FooRoot' display='FooRoot'")
        }

        test("a dotted path resolves as one name") {
            names("See [a.b.Decl] and [Decl.prop] and [Decl.prop.sub].") shouldBe
                listOf("a.b.Decl", "Decl.prop", "Decl.prop.sub")
            DocReferenceScanner.scan("[a.b.Decl]").single().segmentTexts() shouldBe listOf("a", "b", "Decl")
        }

        test("primitive type names are ordinary segments — a union branch may be primitive") {
            names("[Baz.String] and [Int]") shouldBe listOf("Baz.String", "Int")
        }

        test("an underscore-led segment is an identifier too") {
            names("[_x9]") shouldBe listOf("_x9")
        }

        test("several references on one line are all found") {
            names("[A], [B] and [C]") shouldBe listOf("A", "B", "C")
        }
    }

    context("the two-part form") {
        test("display text is arbitrary; the target is the second pair") {
            sites("See [the java library][JavaLibrary] now.") shouldBe
                listOf("JavaLibrary@4..35 target='JavaLibrary' display='the java library'")
        }

        test("a code span in the display text does not close the label") {
            names("[a `]` b][Foo]") shouldBe listOf("Foo")
        }

        test("the display label's brackets nest") {
            sites("[an [inner] label][Foo]") shouldBe
                listOf("Foo@0..23 target='Foo' display='an [inner] label'")
        }

        test("a target half that is not a Name makes the whole pair prose") {
            // See `formAt` in `DocReferenceScanner.kt`.
            names("[text][not a ref]") shouldBe emptyList()
            names("[text][record:Foo]") shouldBe emptyList()
        }

        test("a two-part form is consumed whole, so its halves are not rescanned") {
            names("[Alpha][Beta]") shouldBe listOf("Beta")
        }
    }

    context("structural branch shapes") {
        test("a path may end in the list or the map shape") {
            DocReferenceScanner.scan("Either [U.[]] or [U.[:]].").map { it.segmentTexts() } shouldBe
                listOf(listOf("U", "[]"), listOf("U", "[:]"))
            sites("Either [U.[]] or [U.[:]].") shouldBe listOf(
                "U.[]@7..13 target='U.[]' display='U.[]'",
                "U.[:]@17..24 target='U.[:]' display='U.[:]'",
            )
        }

        test("a shape tail is a segment like any other, and carries its own range") {
            DocReferenceScanner.scan("[U.[]]").single().segments.last() shouldBe DocSegment(1, "[]", 3, 5)
            DocReferenceScanner.scan("[U.[:]]").single().segments.last() shouldBe DocSegment(1, "[:]", 3, 6)
        }

        test("every segment's range quotes its own text back") {
            val text = "See [a.b.Decl] here"
            DocReferenceScanner.scan(text).single().segments.forEach {
                text.substring(it.start, it.end) shouldBe it.text
            }
        }

        test("the two-part form's target half matches its nested bracket, not the first one") {
            sites("See [the list form][U.[]] now.") shouldBe
                listOf("U.[]@4..25 target='U.[]' display='the list form'")
        }

        test("a package-qualified owner carries the shape too") {
            names("[a.b.U.[:]]") shouldBe listOf("a.b.U.[:]")
        }

        test("a bare shape is a reference — inside a union's own docs it names its branch") {
            DocReferenceScanner.scan("Or just [[]].").single().let {
                it.segmentTexts() shouldBe listOf("[]")
                it.name shouldBe "[]"
            }
            DocReferenceScanner.scan("[[:]]").single().segmentTexts() shouldBe listOf("[:]")
        }

        test("a kind prefix and a shape compose in the GRAMMAR — resolution is what rejects it") {
            // See `DocReferenceSite`.
            DocReferenceScanner.scan("[root:U.[]]").single().let {
                it.kindPrefix shouldBe DocKindPrefix.Root
                it.segmentTexts() shouldBe listOf("U", "[]")
            }
        }

        test("nothing may follow a shape, and no other bracket text is one") {
            names("[U.[].x] [U.[]x] [U.[ ]] [U.[]] extra") shouldBe listOf("U.[]")
            names("[] [U.] [.[]] [U..[]]") shouldBe emptyList()
        }

        test("a bracket pair that is not a shape leaves its INNER form to be read on its own") {
            // See `DocReferenceScanner.Match`.
            names("[U.[Int]] and [[Foo]]") shouldBe listOf("Int", "Foo")
        }

        test("a shape inside a code span is code, like every other form") {
            names("`[U.[]]` but [U.[:]] is prose") shouldBe listOf("U.[:]")
        }

        test("an escaped bracket still opens nothing") {
            names("\\[U.[]]") shouldBe emptyList()
        }
    }

    context("kind prefixes") {
        test("root: and extension: are the two admitted prefixes") {
            DocReferenceScanner.scan("[root:javaLib]").single().let {
                it.kindPrefix shouldBe DocKindPrefix.Root
                it.segmentTexts() shouldBe listOf("javaLib")
                it.name shouldBe "root:javaLib"
            }
            DocReferenceScanner.scan("[extension:hotReload]").single().kindPrefix shouldBe DocKindPrefix.Extension
        }

        test("a prefix carries into the two-part form and the display text stays the author's") {
            sites("[the hot one][extension:hotReload]") shouldBe
                listOf(
                    "extension:hotReload@0..34 target='extension:hotReload' display='the hot one'",
                )
        }

        test("any other prefix fails on the `:`, which no segment admits") {
            names("[record:Foo] [trait:Bar] [type:Baz] [Root:Foo]") shouldBe emptyList()
        }

        test("a prefix with no path, or a path with no prefix name, is not a reference") {
            names("[root:] [:Foo] [extension:.x]") shouldBe emptyList()
        }

        test("a decl actually named `root` is an ordinary unprefixed name") {
            DocReferenceScanner.scan("[root]").single().let {
                it.kindPrefix shouldBe null
                it.segmentTexts() shouldBe listOf("root")
            }
        }
    }

    context("what is not a reference") {
        test("whitespace anywhere inside the brackets disqualifies the form") {
            names("[not a ref] [ Foo] [Foo ] [a. b]") shouldBe emptyList()
            names("[a\nb]") shouldBe emptyList()
        }

        test("an inline link is CommonMark on both sides, so it is not a reference") {
            names("[the docs](https://example.com/x)") shouldBe emptyList()
            names("[a](<u v>)") shouldBe emptyList()
        }

        test("an image is not a reference, in either form") {
            names("![alt](src)") shouldBe emptyList()
            names("![alt][Foo]") shouldBe emptyList()
        }

        test("a `[` the author escaped opens nothing") {
            names("An explicit \\[Foo] escape") shouldBe emptyList()
            // See `DocMarkdownSpans.isEscaped`.
            names("A literal \\\\[Foo] backslash") shouldBe listOf("Foo")
        }

        test("a form inside an inline code span is code, not a reference") {
            names("prose [A] but `[B]` is code") shouldBe listOf("A")
            names("``a ` [B]`` and [C]") shouldBe listOf("C")
        }

        test("a form inside a fenced block is code, not a reference") {
            names("[A]\n```\n[B]\n```\n[C]") shouldBe listOf("A", "C")
            names("~~~\n[B]\n~~~") shouldBe emptyList()
        }

        test("illegal characters in the path are illegal") {
            names("[my-plugin] [a b] [a..b] [a.] [.a] [] [a#b] [a\$b]") shouldBe emptyList()
        }

        test("an unclosed bracket is prose") {
            names("[Foo and more") shouldBe emptyList()
        }
    }

    context("ranges") {
        test("the target half of a two-part form is the name, a segment of which a rename edits") {
            val text = "Docs for [the lib][pkg.JavaLibrary]."
            val site = DocReferenceScanner.scan(text).single()
            text.substring(site.start, site.end) shouldBe "[the lib][pkg.JavaLibrary]"
            text.substring(site.targetStart, site.targetEnd) shouldBe "pkg.JavaLibrary"
            text.substring(site.displayStart, site.displayEnd) shouldBe "the lib"
            site.isTwoPart shouldBe true
        }

        test("a shortcut form's halves are the same range") {
            val site = DocReferenceScanner.scan("x [Foo] y").single()
            site.isTwoPart shouldBe false
            site.targetStart shouldBe site.displayStart
            site.targetEnd shouldBe site.displayEnd
        }

        test("a reference on a later line of a paragraph carries that line's offsets") {
            val text = "first line\nsecond has [Foo] on it"
            val site = DocReferenceScanner.scan(text).single()
            text.substring(site.start, site.end) shouldBe "[Foo]"
        }
    }
})
