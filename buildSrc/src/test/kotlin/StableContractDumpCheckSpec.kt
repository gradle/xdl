import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The lines that the failure of `checkStableContract` names when a rendered dump differs from the checked-in dump, by
 * the rule of [StableContractDumpCheck.difference].
 */
class StableContractDumpCheckSpec : FunSpec({
    test("a changed line of a dump is listed as removed and added, after the header of its block") {
        val difference = StableContractDumpCheck.difference(
            "main\n\nclass a.A\n  fun x(): kotlin.Int\n",
            "main\n\nclass a.A\n  fun x(): kotlin.Long\n",
        )
        difference shouldBe "  - class a.A  ::  fun x(): kotlin.Int\n  + class a.A  ::  fun x(): kotlin.Long"
    }

    test("a dump that differs only in the order of its lines names the first line that differs") {
        val difference = StableContractDumpCheck.difference(
            "main\n\nclass a.A\n  fun x()\n  fun y()\n",
            "main\n\nclass a.A\n  fun y()\n  fun x()\n",
        )
        difference shouldContain "line 4"
        difference shouldContain "  - " + "  fun x()"
        difference shouldContain "  + " + "  fun y()"
    }

    test("a dump that differs only by a repeated line names the first line that differs") {
        val difference = StableContractDumpCheck.difference(
            "main\n\nclass a.A\n  fun x()\n",
            "main\n\nclass a.A\n  fun x()\n  fun x()\n",
        )
        difference shouldContain "line 5"
        difference shouldContain "  + " + "  fun x()"
    }

    test("a dump that differs only in its line separators says so") {
        StableContractDumpCheck.difference("main\n\nclass a.A\n", "main\r\n\r\nclass a.A\r\n") shouldContain "line separators"
    }
})
