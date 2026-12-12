package xdl.text

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The literal form of [renderDouble] on the JVM. [renderDouble] expands the exponent that `Double.toString`
 * writes at a large or a small magnitude.
 */
class NumberRenderingSpec : FunSpec({

    test("plain values keep their digits") {
        renderDouble(2.0) shouldBe "2.0"
        renderDouble(1.5) shouldBe "1.5"
        renderDouble(0.001) shouldBe "0.001"
        renderDouble(3.14) shouldBe "3.14"
        renderDouble(100.0) shouldBe "100.0"
        renderDouble(10.5) shouldBe "10.5"
    }

    test("JVM E-notation below 1e-3 expands to plain decimal") {
        // The JVM spells 0.0001 as "1.0E-4".
        renderDouble(0.0001) shouldBe "0.0001"
        renderDouble(0.00009999) shouldBe "0.00009999"
    }

    test("JVM E-notation at and above 1e7 expands to plain decimal") {
        // The JVM spells 10000000.5 as "1.00000005E7".
        renderDouble(10000000.5) shouldBe "10000000.5"
        renderDouble(1.0E7) shouldBe "10000000.0"
        renderDouble(1.0E21) shouldBe "1000000000000000000000.0"
    }

    test("zero and totality corners") {
        renderDouble(0.0) shouldBe "0.0"
        renderDouble(-0.0) shouldBe "-0.0"
        renderDouble(-1.5) shouldBe "-1.5"
        renderDouble(Double.NaN) shouldBe "NaN"
        renderDouble(Double.POSITIVE_INFINITY) shouldBe "Infinity"
    }

    test("output is always a re-parseable literal that round-trips") {
        val values = listOf(
            2.0, 1.5, 0.001, 0.0001, 0.00009999, 3.14, 100.0, 10.5,
            10000000.5, 1.0E7, 1.0E21, 1.2345678901234568E29, 123456.789,
            0.1, 0.2, 0.3, 9999999.5, 4.9E-10,
        )
        for (v in values) {
            val rendered = renderDouble(v)
            Regex("""\d+\.\d+""").matches(rendered) shouldBe true
            rendered.toDouble() shouldBe v
        }
    }
})
