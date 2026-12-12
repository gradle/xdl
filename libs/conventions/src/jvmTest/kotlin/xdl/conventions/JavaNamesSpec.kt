package xdl.conventions

// The law tests of `JavaNames`, one test class for the escape and one for the `ClassRef` grammar, each followed by
// its generators.

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.next
import io.kotest.property.checkAll
import kotlin.random.Random

/**
 * The two laws of [JavaNames.javaName], as property checks over names that [xdlsIdentifier] draws from the
 * identifier space of the schema language.
 *
 * - Injectivity: `a != b` implies `javaName(a) != javaName(b)`. Why it holds is at [JavaNames.javaName].
 * - Legality: the result is a legal Java identifier that is not in [JavaNames.RESERVED], so one round of
 *   escaping is enough.
 */
class JavaNamesSpec : FunSpec({

    test("java keywords, literals, `_` and restricted type identifiers escape") {
        for (name in listOf(
            "for", "package", "import", "class", "default", "new", "int", "goto", "const",
            "strictfp", "enum", "assert", "true", "false", "null", "_",
            "var", "yield", "record", "sealed", "permits",
        )) {
            JavaNames.javaName(name) shouldBe "${name}_"
        }
    }

    test("Object's zero-arg method names escape (accessor clashes, `clone` with them under the one-set rule)") {
        for (name in listOf("hashCode", "toString", "getClass", "wait", "notify", "notifyAll", "clone", "finalize")) {
            JavaNames.javaName(name) shouldBe "${name}_"
        }
    }

    test("the union wrapper records the generator nests escape") {
        // Shadowing by a nested type; see `JavaNames.GENERATED_NESTED_NAMES`.
        for (name in listOf(
            "BoolValue", "IntValue", "FloatValue", "StringValue", "SymbolValue",
            "ListValue", "MapValue",
        )) {
            JavaNames.javaName(name) shouldBe "${name}_"
        }
    }

    test("`Impl` is an ordinary name — the implementation class carries a `\$` no schema can spell") {
        JavaNames.javaName("Impl") shouldBe "Impl"
        ("Impl" in JavaNames.GENERATED_NESTED_NAMES) shouldBe false
    }

    test("a nested name is still a legal package segment — the shadowing is Java's, not javac's") {
        for (segment in listOf("IntValue", "ListValue")) {
            JavaNames.isLegalPackageSegment(segment) shouldBe true
        }
    }

    test("ordinary names pass through untouched") {
        for (name in listOf("foo", "version", "javaVersion", "Foo", "_leading", "a_b", "forEach", "classy", "equals")) {
            JavaNames.javaName(name) shouldBe name
        }
    }

    test("Kotlin keywords are deliberately NOT escaped — Kotlin callers use backticks") {
        for (name in listOf("is", "in", "fun", "val", "object", "when", "as", "typealias")) {
            JavaNames.javaName(name) shouldBe name
        }
    }

    test("a name already ending in `_` escapes too, so the escape is injective") {
        JavaNames.javaName("for_") shouldBe "for__"
        JavaNames.javaName("foo_") shouldBe "foo__"
        JavaNames.javaName("_") shouldBe "__"
        JavaNames.javaName("for") shouldBe "for_"
    }

    test("package segments reject keywords/literals/`_` but accept restricted type identifiers") {
        for (segment in listOf("for", "package", "class", "true", "false", "null", "_", "goto", "const")) {
            JavaNames.isLegalPackageSegment(segment) shouldBe false
        }
        for (segment in listOf("var", "yield", "record", "sealed", "permits", "toString", "example", "x")) {
            JavaNames.isLegalPackageSegment(segment) shouldBe true
        }
    }

    test("package segments must be Java identifiers, not merely non-reserved") {
        // `JavaNames.RESERVED`, without the identifier check, would admit `my-plugin`, an ordinary XDL `Symbol`
        // segment that is not a Java identifier.
        for (segment in listOf("my-plugin", "9x", "a b", "a.b", "", "x\$y", "é")) {
            JavaNames.isLegalPackageSegment(segment) shouldBe false
        }
    }

    test("law: an escaped name is always a legal package segment") {
        // The escaped name is the name generated code spells, so it must pass the check a written package
        // segment passes.
        checkAll(1000, xdlsIdentifier) { name ->
            JavaNames.isLegalPackageSegment(JavaNames.javaName(name)) shouldBe true
        }
    }

    test("javaName is injective over the xdls identifier space") {
        checkAll(1000, xdlsIdentifier, xdlsIdentifier) { a, b ->
            if (a != b) JavaNames.javaName(a) shouldNotBe JavaNames.javaName(b)
        }
    }

    test("javaName always yields a legal, non-reserved Java identifier") {
        checkAll(1000, xdlsIdentifier) { name ->
            val out = JavaNames.javaName(name)
            out shouldBe out.filterIndexed { i, c ->
                if (i == 0) c.isJavaIdentifierStart() else c.isJavaIdentifierPart()
            }
            (out in JavaNames.RESERVED) shouldBe false
        }
    }

    test("law: no escaped name can collide with a name the generator nests") {
        // The seven names, and why they are reserved, are at `JavaNames.GENERATED_NESTED_NAMES`.
        checkAll(1000, xdlsIdentifier) { name ->
            (JavaNames.javaName(name) in JavaNames.GENERATED_NESTED_NAMES) shouldBe false
        }
    }
})

private val RESERVED_LIST = JavaNames.RESERVED.toList()
private val START_CHARS = ('a'..'d').toList() + ('A'..'B').toList() + '_'
private val PART_CHARS = START_CHARS + ('0'..'1').toList()

/**
 * A short identifier of the schema language over a small alphabet, so that two draws share their first character
 * with a probability of 1/7.
 */
private fun Random.identifier(): String = buildString {
    append(START_CHARS[nextInt(START_CHARS.size)])
    repeat(nextInt(4)) { append(PART_CHARS[nextInt(PART_CHARS.size)]) }
}

/**
 * Names from the identifier space of the schema language (`README.md`, "Names And Keywords"). It draws
 * [JavaNames.RESERVED] and names with trailing underscores more often, where a rule escaping only the reserved
 * names would collide.
 */
private val xdlsIdentifier: Arb<String> = arbitrary { rs ->
    val r = rs.random
    when (r.nextInt(6)) {
        0, 1 -> RESERVED_LIST[r.nextInt(RESERVED_LIST.size)]
        2 -> RESERVED_LIST[r.nextInt(RESERVED_LIST.size)] + "_".repeat(1 + r.nextInt(2))
        3 -> r.identifier() + "_".repeat(1 + r.nextInt(3))
        else -> r.identifier()
    }
}

/**
 * The laws of the `ClassRef` grammar of [JavaNames.classRefProblem] and [JavaNames.classNameProblem], as
 * property checks over names that [legalClassName], [illegalClassName] and [mixedClassName] draw. The
 * grammar, and why it is javac's rule, are at [JavaNames.classRefProblem].
 *
 * - Law 1 (composition): any `.`-join of legal package segments whose last segment can name a type is
 *   legal. Restricted type identifiers and `Object` method names are legal where javac admits them.
 * - Law 2 (sensitivity): a name is illegal when any of its segments holds a `-`, starts with a digit or is
 *   empty (`a..b`, `.a`, `a.`). So is a name with a keyword, literal or `_` segment at any position, or a
 *   restricted type identifier as the last segment.
 * - Law 3 (agreement): `classRefProblem(x) == null` if and only if `classNameProblem(x) == null`, and the
 *   sentence contains the fragment.
 */
class JavaClassNamesSpec : FunSpec({

    test("an ordinary fully-qualified name is legal") {
        for (fqn in listOf(
            "com.example.FooPlugin", "Foo", "_leading.Foo", "a.b.c.D_1", "com.example.record_.Foo",
        )) {
            JavaNames.classRefProblem(fqn) shouldBe null
            JavaNames.classNameProblem(fqn) shouldBe null
        }
    }

    test("a hyphen anywhere is not a Java identifier — the xdl Symbol payload's own extra character") {
        JavaNames.classNameProblem("my-plugin.Foo") shouldBe "segment 'my-plugin' is not a Java identifier"
        JavaNames.classNameProblem("com.example.Foo-Bar") shouldBe "segment 'Foo-Bar' is not a Java identifier"
    }

    test("a keyword, literal or `_` segment is rejected wherever it appears — package or simple name") {
        JavaNames.classNameProblem("for.Foo") shouldBe "segment 'for' is a reserved Java name"
        JavaNames.classNameProblem("com.example.class") shouldBe "segment 'class' is a reserved Java name"
        JavaNames.classNameProblem("com.true.Foo") shouldBe "segment 'true' is a reserved Java name"
        JavaNames.classNameProblem("_.Foo") shouldBe "segment '_' is a reserved Java name"
        JavaNames.classRefProblem("for.Foo") shouldNotBe null
    }

    test("a restricted type identifier is rejected only where it would name the type") {
        JavaNames.classNameProblem("com.example.record") shouldBe "segment 'record' cannot name a Java type"
        JavaNames.classNameProblem("var") shouldBe "segment 'var' cannot name a Java type"
        JavaNames.classRefProblem("var.record.Foo") shouldBe null
        // Reserved for accessors only; see `JavaNames.classRefProblem`.
        JavaNames.classRefProblem("com.example.hashCode") shouldBe null
        JavaNames.classRefProblem("toString.Foo") shouldBe null
    }

    test("empty names and empty segments are rejected") {
        JavaNames.classNameProblem("") shouldBe "it is empty"
        JavaNames.classNameProblem("a..b") shouldBe "it has an empty segment"
        JavaNames.classNameProblem(".a") shouldBe "it has an empty segment"
        JavaNames.classNameProblem("a.") shouldBe "it has an empty segment"
    }

    test("a leading digit is not a Java identifier start") {
        JavaNames.classNameProblem("com.example.9Foo") shouldBe "segment '9Foo' is not a Java identifier"
        JavaNames.classNameProblem("9com.Foo") shouldBe "segment '9com' is not a Java identifier"
    }

    test("a nested class's binary `$` spelling is NOT a canonical name") {
        JavaNames.classRefProblem("com.example.Outer\$Inner") shouldNotBe null
        JavaNames.classRefProblem("com.example.Outer.Inner") shouldBe null
    }

    test("law 1: any dot-join of legal package segments ending in a type name is a legal class name") {
        checkAll(1000, legalClassName) { fqn ->
            JavaNames.classRefProblem(fqn) shouldBe null
        }
    }

    test("law 2: a `-`, a leading digit, an empty or keyword segment, or a restricted last segment makes it illegal") {
        checkAll(1000, illegalClassName) { fqn ->
            JavaNames.classRefProblem(fqn) shouldNotBe null
        }
    }

    test("law 3: classRefProblem answers exactly what classNameProblem does, and embeds it") {
        checkAll(1000, mixedClassName) { fqn ->
            val sentence = JavaNames.classRefProblem(fqn)
            val fragment = JavaNames.classNameProblem(fqn)
            (sentence == null) shouldBe (fragment == null)
            if (fragment != null) sentence!!.contains(fragment) shouldBe true
        }
    }

    test("classRefProblem returns the whole located message, quoting the xdl `:` spelling") {
        JavaNames.classRefProblem("my-plugin.Foo") shouldBe
            "class reference ':my-plugin.Foo' is not a valid Java class name: " +
            "segment 'my-plugin' is not a Java identifier; a ClassRef is a class's " +
            "fully-qualified name as written in Java source"
        JavaNames.classRefProblem("for.Foo") shouldBe
            "class reference ':for.Foo' is not a valid Java class name: " +
            "segment 'for' is a reserved Java name; a ClassRef is a class's " +
            "fully-qualified name as written in Java source"
    }
})

/** The keyword, literal and `_` segments, illegal at any position of a class name (the reserved case of law 2). */
private val PACKAGE_RESERVED_LIST = JavaNames.RESERVED.filterNot(JavaNames::isLegalPackageSegment)
private val RESTRICTED_LIST = JavaNames.RESTRICTED_TYPE_IDENTIFIERS.toList()

/**
 * The `Object` method names and the wrapper record names, which [JavaNames.RESERVED] holds and a class
 * name admits at any position.
 */
private val RESERVED_LEGAL_SEGMENTS =
    JavaNames.RESERVED.filter { JavaNames.isLegalPackageSegment(it) && it !in JavaNames.RESTRICTED_TYPE_IDENTIFIERS }

/**
 * `.`-joins of legal package segments ending in a legal type name, the positive space of law 1. The
 * segments are random identifiers and the reserved but legal families, so that the law checks javac's rule
 * and not a subset of it. Those families are the restricted type identifiers, in a non-last position
 * (`var.record.Foo`). They are also the `Object` method names and the wrapper record names, at any position
 * (`a.hashCode.toString`, `a.IntValue.Foo`).
 */
private val legalClassName: Arb<String> = arbitrary { rs ->
    val r = rs.random
    fun random(): String {
        while (true) {
            val s = r.identifier()
            if (s !in JavaNames.RESERVED) return s
        }
    }
    fun segment(last: Boolean): String = when (r.nextInt(6)) {
        0 -> if (last) random() else RESTRICTED_LIST[r.nextInt(RESTRICTED_LIST.size)]
        1 -> RESERVED_LEGAL_SEGMENTS[r.nextInt(RESERVED_LEGAL_SEGMENTS.size)]
        else -> random()
    }
    val n = r.nextInt(4)
    (0..n).joinToString(".") { i -> segment(last = i == n) }
}

/** A legal name with one segment broken in one of the five ways a `ClassRef` can be wrong (law 2). */
private val illegalClassName: Arb<String> = arbitrary { rs ->
    val r = rs.random
    val segments = legalClassName.next(rs).split('.').toMutableList()
    val at = r.nextInt(segments.size)
    segments[at] = when (r.nextInt(5)) {
        0 -> segments[at] + "-x"
        1 -> "9" + segments[at]
        2 -> ""
        3 -> PACKAGE_RESERVED_LIST[r.nextInt(PACKAGE_RESERVED_LIST.size)]
        else -> { segments[segments.lastIndex] = RESTRICTED_LIST[r.nextInt(RESTRICTED_LIST.size)]; segments[at] }
    }
    segments.joinToString(".")
}

/** A mix of legal and illegal names, so that [JavaClassNamesSpec] checks law 3 on both answers. */
private val mixedClassName: Arb<String> = arbitrary { rs ->
    val r = rs.random
    if (r.nextInt(3) == 0) legalClassName.next(rs) else illegalClassName.next(rs)
}
