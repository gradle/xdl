package xdl.lsp.client

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The quoting of an argument of a Windows command line by [windowsQuoted]. Its tests run on every platform, so that
 * a mistake in the quoting fails them on each, and not only on Windows.
 */
class WindowsQuotedSpec : FunSpec({

    test("an argument with no space, tab or quote stays as it is") {
        windowsQuoted("abc") shouldBe "abc"
        windowsQuoted("""C:\dir\""") shouldBe """C:\dir\"""
    }

    test("an empty argument and one with a space are quoted") {
        windowsQuoted("") shouldBe "\"\""
        windowsQuoted("a b") shouldBe "\"a b\""
    }

    test("a quote is escaped, with the backslashes before it doubled") {
        windowsQuoted("""{"op": "set"}""") shouldBe """"{\"op\": \"set\"}""""
        windowsQuoted(""""\"x\""""") shouldBe """"\"\\\"x\\\"\"""""
    }

    test("the backslashes before the closing quote are doubled") {
        windowsQuoted("""C:\a b\""") shouldBe """"C:\a b\\""""
    }
})
