package xdl.playground.app

/**
 * What a page asks the app for: the texts that the two panes open with, and the [PageLayout] by its wire name. A page
 * sets it as `window.xdlPlaygroundPreset`, `{schema, config, layout}`, before it loads the app. A field that the page
 * leaves out, or sets to a value that is not a string, is null.
 */
data class PagePreset(val schema: String?, val config: String?, val layout: String? = null)

/** The texts that the schema pane and the configuration pane open with ([openingPanes]). */
data class OpeningPanes(val schema: String, val config: String)

/**
 * The opening texts of the panes: the sample pair when the page sets no preset, else the two texts of the preset.
 *
 * Deliberate: a preset replaces both panes, and a field that it leaves out opens empty, not as half of the sample pair.
 * Half of the sample pair would not match the text of the other pane.
 */
fun openingPanes(preset: PagePreset?): OpeningPanes =
    if (preset == null) OpeningPanes(SCHEMA_SAMPLE, CONFIG_SAMPLE)
    else OpeningPanes(preset.schema ?: "", preset.config ?: "")

/**
 * How the page arranges its panes, with the name by which a preset or the URL asks for it ([wire]). [SIDE_BY_SIDE] is
 * the default ([pageLayout]).
 */
enum class PageLayout(val wire: String) {
    /**
     * The layout of `index.html`: the schema and the configuration side by side, with the Visual pane and the
     * effective view below them.
     */
    STACKED("stacked"),

    /**
     * The configuration text and the Visual pane next to each other at full height, as
     * `docs/specs/visual-editor-ux.md` §9 says. The schema is a folded panel above them, which can still be edited.
     * The effective view is below.
     */
    SIDE_BY_SIDE("side-by-side");

    companion object {
        fun ofWire(wire: String?): PageLayout? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * The layout that a page opens with: the `layout` parameter of the URL [query] (`?layout=…`), else the `layout` of
 * [preset], else [PageLayout.SIDE_BY_SIDE]. An unknown name counts as absent. With the parameter, a page that sets no
 * preset opens in either layout.
 */
fun pageLayout(preset: PagePreset?, query: String): PageLayout {
    val fromQuery = query.removePrefix("?").split('&')
        .map { it.split('=', limit = 2) }
        .firstOrNull { it[0] == "layout" }
        ?.getOrNull(1)
    return PageLayout.ofWire(fromQuery) ?: PageLayout.ofWire(preset?.layout) ?: PageLayout.SIDE_BY_SIDE
}
