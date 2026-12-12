package xdl.stablecontract

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

/**
 * The dump of the annotated declarations of the fixture provider, in the format of `docs/specs/stable-contract.md`
 * §3.1, and how a change to a declaration changes it.
 */
class StableContractDumpSpec : FunSpec({
    val dump = StableContractDump.render(listOf("main" to Fixtures.classes("contractProvider")))
    val lines = dump.lines()

    fun block(header: String): List<String> {
        val start = lines.indexOf(header)
        start shouldNotBe -1
        return lines.drop(start + 1).takeWhile { it.startsWith(" ") }
    }

    // The dump of the changed copy of `Changing.kt`, the only file of its source set.
    val changed = StableContractDump.render(listOf("main" to Fixtures.classes("contractProviderChanged")))

    test("a section starts with its name") {
        lines.first() shouldBe "main"
    }

    test("a property with a getter and a setter is a var") {
        block("class fixture.provider.Registry") shouldContain "  @StableContract public final var counter: kotlin.Int"
    }

    test("a property read through its field is a val") {
        block("class fixture.provider.Registry") shouldContain "  @StableContract public final val tag: kotlin.String"
    }

    test("a const property carries its value") {
        block("class fixture.provider.Registry") shouldContain
            "    @StableContract public final const val VERSION: kotlin.String = \"1.0\""
    }

    test("an annotated constructor carries its parameters") {
        block("class fixture.provider.Registry") shouldContain "  @StableContract public constructor(name: kotlin.String)"
    }

    test("a function carries the presence of its default values and its nullable return type") {
        block("class fixture.provider.Registry") shouldContain
            "  @StableContract public final fun lookup(key: kotlin.String, limit: kotlin.Int = ...): " +
            "kotlin.collections.List<kotlin.String>?"
    }

    test("an unannotated member of an unannotated type is not in the dump") {
        dump shouldNotContain "unannotated"
        block("class fixture.provider.Registry").none { it.contains(" val name") } shouldBe true
    }

    test("a companion member is in the block of the companion, inside its outer type") {
        val registry = block("class fixture.provider.Registry")
        registry shouldContain "  companion object Companion"
        registry shouldContain "    @StableContract public final fun create(): fixture.provider.Registry"
    }

    test("a top-level function is in the block of its file") {
        block("package fixture.provider (TopLevel.kt)") shouldContain
            "  @StableContract public fun topLevel(x: kotlin.Int, scale: kotlin.Int = ..., vararg rest: kotlin.String): kotlin.Int"
    }

    test("a top-level const and a type alias are in the block of their file") {
        val file = block("package fixture.provider (TopLevel.kt)")
        file shouldContain "  @StableContract public const val LIMIT: kotlin.Int = 3"
        file shouldContain "  @StableContract public typealias Names = kotlin.collections.List<kotlin.String>"
    }

    test("an annotated type lists every public member, and not those of a nested class") {
        val outer = block("@StableContract public final class fixture.provider.Outer")
        outer shouldContain "  public constructor()"
        outer shouldContain "  public final fun outerFun(): kotlin.Int"
        outer.none { it.contains("innerFun") } shouldBe true
        dump shouldNotContain "Inner"
    }

    test("an annotated data class lists its synthesized members") {
        val circle = block("@StableContract public final data class fixture.provider.Circle")
        circle shouldContain "  public final val radius: kotlin.Double"
        circle shouldContain "  public final operator fun component1(): kotlin.Double"
    }

    test("a sealed type lists its subclasses, and gaining one changes the dump") {
        block("@StableContract public sealed interface fixture.provider.Kind") shouldContain
            "  sealed subclasses: fixture.provider.KindA"
        changed.lines().dropWhile { it != "@StableContract public sealed interface fixture.provider.Kind" }
            .drop(1).first() shouldBe "  sealed subclasses: fixture.provider.KindA, fixture.provider.KindB"
    }

    test("a change of nullability changes the dump") {
        val file = block("package fixture.provider (Changing.kt)")
        file shouldContain "  @StableContract public fun nullability(): kotlin.String"
        changed shouldContain "  @StableContract public fun nullability(): kotlin.String?\n"
        changed.lines() shouldNotContain "  @StableContract public fun nullability(): kotlin.String"
    }

    test("a change of a type argument changes the dump") {
        dump shouldContain "  @StableContract public fun typeArgument(): kotlin.collections.List<kotlin.String>\n"
        changed shouldContain "  @StableContract public fun typeArgument(): kotlin.collections.List<kotlin.Int>\n"
    }

    test("the dump does not depend on the order of the class files") {
        val reversed = StableContractDump.render(listOf("main" to Fixtures.classes("contractProvider").reversed()))
        reversed shouldBe dump
        StableContractDump.render(listOf("main" to Fixtures.classes("contractProvider"))) shouldBe dump
    }

    test("a set of classes with no annotated declaration has an empty dump") {
        StableContractDump.render(listOf("main" to Fixtures.classes("contractUnpublished"))) shouldBe ""
    }

    fun classFile(name: String, metadata: String?): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        if (metadata != null) {
            val annotation = writer.visitAnnotation("Lkotlin/Metadata;", true)
            annotation.visit("k", 1)
            annotation.visit("mv", intArrayOf(2, 1, 0))
            annotation.visitArray("d1").apply { visit(null, metadata); visitEnd() }
            annotation.visitArray("d2").visitEnd()
            annotation.visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    test("a class whose Kotlin metadata cannot be read fails the read, with its name and the cause") {
        val failure = shouldThrow<IllegalStateException> { ClassFiles.parse(classFile("fixture/Broken", "not a metadata")) }
        failure.message shouldContain "fixture.Broken"
        failure.cause.shouldNotBeNull()
    }

    test("a class with no Kotlin metadata is read with none") {
        ClassFiles.parse(classFile("fixture/Plain", null)).metadata shouldBe null
    }

    test("each section with an annotated declaration has its own header") {
        val two = StableContractDump.render(
            listOf(
                "main" to Fixtures.classes("contractUnpublished"),
                "testFixtures" to Fixtures.classes("contractProvider"),
            )
        )
        two.lines().first() shouldBe "testFixtures"
        two shouldContain "class fixture.provider.Registry"
    }
})
