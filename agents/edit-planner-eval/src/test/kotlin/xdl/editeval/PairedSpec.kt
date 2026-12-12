package xdl.editeval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.editeval.Paired.Selection
import xdl.editeval.SkillVariants.DIRECT_EDIT
import xdl.editeval.SkillVariants.STRUCTURED_EDIT

/** The paired comparison of `xdl-eval report`: which runs each selection keeps, and the ratios it reads from them. */
class PairedSpec : FunSpec({

    fun run(task: String, variant: String, pass: Boolean, cost: Double) = Paired.Run(task, variant, "haiku", pass, cost, cost * 1000)

    // In `t1`, both variants pass every run, and structured edits cost half. In `t2`, the only cheap direct edit is
    // wrong, and structured edits pass. In `t3`, structured edits never pass.
    val runs = listOf(
        run("t1", DIRECT_EDIT, true, 2.0), run("t1", DIRECT_EDIT, true, 2.0),
        run("t1", STRUCTURED_EDIT, true, 1.0), run("t1", STRUCTURED_EDIT, true, 1.0),
        run("t2", DIRECT_EDIT, false, 1.0), run("t2", DIRECT_EDIT, true, 3.0),
        run("t2", STRUCTURED_EDIT, true, 3.0), run("t2", STRUCTURED_EDIT, true, 3.0),
        run("t3", DIRECT_EDIT, true, 1.0), run("t3", STRUCTURED_EDIT, false, 4.0),
    )

    test("every run keeps every task with both variants") {
        Paired.pairs(runs, Selection.ALL) { it.cost } shouldHaveSize 3
    }

    test("passing runs drop a task that one variant never passes, and the failing runs of the others") {
        val pairs = Paired.pairs(runs, Selection.PASSING) { it.cost }
        pairs shouldHaveSize 2
        pairs[1] shouldBe (listOf(3.0) to listOf(3.0, 3.0))
    }

    test("tasks every run passes keep only the task with no failure in either variant") {
        Paired.pairs(runs, Selection.ALWAYS_PASSING) { it.cost } shouldBe listOf(listOf(2.0, 2.0) to listOf(1.0, 1.0))
    }

    test("the median per task and the ratio of totals read the kept runs") {
        val c = Paired.compare(Paired.pairs(runs, Selection.PASSING) { it.cost })!!
        c.median shouldBe (0.75 plusOrMinus 1e-9)
        c.cheaper shouldBe 1
        c.totals shouldBe (4.0 / 5.0 plusOrMinus 1e-9)
    }

    test("a cheap wrong direct edit no longer makes structured edits look dearer") {
        val all = Paired.compare(Paired.pairs(runs, Selection.ALL) { it.cost })!!
        val passing = Paired.compare(Paired.pairs(runs, Selection.PASSING) { it.cost })!!
        (passing.totals < all.totals) shouldBe true
    }

    test("models are listed by size, by family in an alias or a full id") {
        listOf("claude-fable-5-2", "sonnet", "opus", "haiku").sortedWith(Paired.MODEL_ORDER) shouldBe
            listOf("haiku", "sonnet", "claude-fable-5-2", "opus")
    }

    test("the table names each selection and measure") {
        val table = Paired.table(runs)
        table shouldContain "| haiku | passing runs, tasks both variants pass at least once | cost | 2 |"
        table shouldContain "| haiku | tasks every run of both variants passes | tokens | 1 |"
    }
})
