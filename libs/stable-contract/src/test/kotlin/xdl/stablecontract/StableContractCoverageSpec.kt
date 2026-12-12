package xdl.stablecontract

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith

/**
 * The references of the fixture consumer to the fixture provider, their coverage, the dead annotations and the failure
 * message, by the rules of `docs/specs/stable-contract.md` §3.2.
 */
class StableContractCoverageSpec : FunSpec({
    val result = Fixtures.analyze()

    fun referenced(display: String): ReferencedDeclaration =
        result.references.singleOrNull { it.declaration.display == display }
            ?: error("$display is not referenced; referenced: ${result.references.map { it.declaration.display }}")

    test("a property read through its getter and written through its setter is one declaration") {
        val counter = referenced("fixture.provider.Registry.counter")
        counter.declaration.kind shouldBe DeclarationKind.PROPERTY
        counter.covered shouldBe true
    }

    test("a property read through its field is referenced") {
        referenced("fixture.provider.Registry.tag").covered shouldBe true
    }

    test("a const property, which leaves nothing in bytecode, is referenced through the sources") {
        val version = referenced("fixture.provider.Registry.Companion.VERSION")
        version.refKinds shouldContain "source:const"
        version.covered shouldBe true
        referenced("fixture.provider.LIMIT  [TopLevel.kt]").covered shouldBe true
    }

    test("a constructor is referenced") {
        referenced("fixture.provider.Registry(String)").declaration.kind shouldBe DeclarationKind.CONSTRUCTOR
    }

    test("a top-level function called through its default-value bridge is referenced") {
        val top = referenced("fixture.provider.topLevel(Int, Int, Array)  [TopLevel.kt]")
        top.declaration.kind shouldBe DeclarationKind.FUNCTION
        top.covered shouldBe true
        referenced("fixture.provider.Registry.lookup(String, Int)").covered shouldBe true
    }

    test("a companion member is covered by its own annotation") {
        referenced("fixture.provider.Registry.Companion.create()").covered shouldBe true
    }

    test("a call through a default-value bridge reaches its own overload, and not the one with no parameter") {
        referenced("fixture.provider.Overloaded.lookup(String, Int)").covered shouldBe true
        referenced("fixture.provider.Overloaded(String, Int)").covered shouldBe true
        val displays = result.references.map { it.declaration.display }
        displays shouldNotContain "fixture.provider.Overloaded.lookup()"
        displays shouldNotContain "fixture.provider.Overloaded()"
        val dead = result.dead.map { it.display }
        dead shouldNotContain "fixture.provider.Overloaded.lookup(String, Int)"
        dead shouldNotContain "fixture.provider.Overloaded(String, Int)"
    }

    test("an annotated companion object covers its members and its outer type") {
        referenced("fixture.provider.Factory.Companion.create()").covered shouldBe true
        referenced("fixture.provider.Factory").covered shouldBe true
        result.dead.map { it.display } shouldNotContain "fixture.provider.Factory.Companion"
    }

    test("a const property named after a string that holds the start of a comment is referenced") {
        val depth = referenced("fixture.provider.Registry.Companion.DEPTH")
        depth.refKinds shouldContain "source:const"
        depth.covered shouldBe false
    }

    test("the source pass reads no comment in a string or a character literal") {
        ReferenceScanner.stripComments("val a = \"**/*.kt\" + b + \"*/\"") shouldBe "val a = \"**/*.kt\" + b + \"*/\""
        ReferenceScanner.stripComments("val a = \"a\\\"/*\" + b // c") shouldBe "val a = \"a\\\"/*\" + b "
        ReferenceScanner.stripComments("val a = '\"' /* b */ + c") shouldBe "val a = '\"'   + c"
        ReferenceScanner.stripComments("val a = \"\"\"http://x \"y\" /*\"\"\" + b") shouldBe "val a = \"\"\"http://x \"y\" /*\"\"\" + b"
        ReferenceScanner.stripComments("val a = \"\${f(\"/*\")}\" + b /* c */") shouldBe "val a = \"\${f(\"/*\")}\" + b  "
        ReferenceScanner.stripComments("a /* b /* c */ d */ e\nf // g\nh") shouldBe "a   e\nf \nh"
    }

    test("the source pass reads a Java source with no string template and no nested comment") {
        ReferenceScanner.stripComments("String a = \"\${\" + b; /* c /* d */ e", java = true) shouldBe "String a = \"\${\" + b;   e"
        ReferenceScanner.stripComments("String a = \"\"\"\n\\\"\"\" /*\n\"\"\" + b;", java = true) shouldBe
            "String a = \"\"\"\n\\\"\"\" /*\n\"\"\" + b;"
    }

    test("a type alias used in a body is referenced through the sources") {
        val names = referenced("fixture.provider.Names = List  [TopLevel.kt]")
        names.declaration.kind shouldBe DeclarationKind.TYPE_ALIAS
        names.covered shouldBe true
    }

    test("a type with an annotated member is covered") {
        referenced("fixture.provider.Registry").covered shouldBe true
    }

    test("an annotated type covers its members") {
        referenced("fixture.provider.Outer.outerFun()").covered shouldBe true
    }

    test("a nested class is not covered by its outer type") {
        referenced("fixture.provider.Outer.Inner").covered shouldBe false
        referenced("fixture.provider.Outer.Inner.innerFun()").covered shouldBe false
    }

    test("an unannotated member of a type with annotated members is not covered") {
        referenced("fixture.provider.Registry.unannotated()").covered shouldBe false
    }

    test("a reference from a test source set only is test-only") {
        referenced("fixture.provider.Circle").mainOrTestOnly shouldBe "test-only"
        referenced("fixture.provider.Circle.radius").mainOrTestOnly shouldBe "test-only"
        referenced("fixture.provider.Registry.counter").mainOrTestOnly shouldBe "main"
    }

    test("a reference to a module that is not published is a failure of its own kind") {
        result.unpublished.map { it.className } shouldContain "fixture.unpublished.Helper"
        result.unpublished.single { it.className == "fixture.unpublished.Helper" }.module shouldBe ":unpublished"
        result.references.map { it.declaration.display } shouldNotContain "fixture.unpublished.Helper"
    }

    test("an annotated declaration that nothing references is dead") {
        val dead = result.dead.map { it.display }
        dead shouldContain "fixture.provider.Registry.neverCalled()"
        dead shouldContainAll listOf("fixture.provider.Kind", "fixture.provider.nullability()  [Changing.kt]")
        dead shouldNotContain "fixture.provider.Registry.Companion.create()"
        dead shouldNotContain "fixture.provider.Outer"
    }

    test("the failure message names what to annotate, where, and from which consumer, and ends with the command") {
        val message = result.failureMessage("Then write the dumps of the published modules again: ./gradlew updateStableContract")
            .shouldNotBeNull()
        message shouldContain "fixture.provider.Registry.unannotated()"
        message shouldContain "fixture/provider/Registry.kt:"
        message shouldContain "fixture.consumer.Use"
        message shouldContain "fixture.provider.Registry.neverCalled()"
        message shouldContain "fixture.unpublished.Helper"
        message.trimEnd() shouldEndWith "./gradlew updateStableContract"
    }

    test("the report has a row for each referenced declaration") {
        val report = result.report().lines().filter { it.isNotEmpty() }
        report.first().split('\t').take(11) shouldBe listOf(
            "provider_project", "provider_type", "decl_kind", "declaration", "type_kind", "visibility",
            "main_or_test_only", "strong", "consumer_projects", "n_consumer_files", "ref_kinds",
        )
        report.size shouldBe result.references.size + 1
    }
})
