package xdl.playground.app

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The texts that the panes open with, with and without a page preset ([openingPanes]). */
class PagePresetSpec : FunSpec({

    test("no preset opens the built-in sample pair") {
        openingPanes(null) shouldBe OpeningPanes(SCHEMA_SAMPLE, CONFIG_SAMPLE)
    }

    test("a preset replaces both panes") {
        openingPanes(PagePreset("root A { a {} }", "a {}")) shouldBe OpeningPanes("root A { a {} }", "a {}")
    }

    test("a field the preset leaves out opens empty, never as half of the sample pair") {
        openingPanes(PagePreset("root A { a {} }", null)) shouldBe OpeningPanes("root A { a {} }", "")
        openingPanes(PagePreset(null, "a {}")) shouldBe OpeningPanes("", "a {}")
    }
})

/** The layout that the page opens with ([pageLayout]). */
class PageLayoutSpec : FunSpec({

    test("the page opens side by side, as the IDE's Text / Visual split") {
        pageLayout(null, "") shouldBe PageLayout.SIDE_BY_SIDE
        pageLayout(PagePreset("s", "c"), "") shouldBe PageLayout.SIDE_BY_SIDE
    }

    test("a preset asks for the stacked page by name") {
        pageLayout(PagePreset("s", "c", "stacked"), "") shouldBe PageLayout.STACKED
        pageLayout(PagePreset("s", "c", "sideways"), "") shouldBe PageLayout.SIDE_BY_SIDE
    }

    test("the URL's layout parameter wins over the preset, an unknown one counts as absent") {
        pageLayout(null, "?layout=stacked") shouldBe PageLayout.STACKED
        pageLayout(PagePreset("s", "c", "stacked"), "?x=1&layout=side-by-side") shouldBe PageLayout.SIDE_BY_SIDE
        pageLayout(PagePreset("s", "c", "stacked"), "?layout=nope") shouldBe PageLayout.STACKED
        pageLayout(null, "?layout") shouldBe PageLayout.SIDE_BY_SIDE
    }
})
