// The annotation `@JsExport`, on the two entry points of the file, requires the opt-in `ExperimentalJsExport`.
@file:OptIn(ExperimentalJsExport::class)

package xdl.playground.app

// The entry points of the two pages, one of which a page calls after it loads the bundle.
//
// Deliberate: the bundle has no `main`, which would run when the bundle loads and read the `document`. The bundle
// also loads through Node's `require()` (`umdJsBundle` in `buildSrc`), where there is no `document`.

import kotlinx.browser.document
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLTextAreaElement
import org.w3c.dom.get

/**
 * Starts the app on its own page (`index.html`), whose element ids are static. The panes open with the texts of
 * [openingPanes] for the preset of the page ([pagePreset]), and the page opens in the layout of [pageLayout].
 */
@JsExport
fun initApp() {
    val dom = PageDom(
        schema = EditorDom(
            document.getElementById("schema") as HTMLTextAreaElement,
            el("schema-hl"), el("schema-diags"),
        ),
        config = EditorDom(
            document.getElementById("config") as HTMLTextAreaElement,
            el("config-hl"), el("config-diags"),
        ),
        effective = el("effective"), meta = el("meta"),
        fmtSchema = el("fmt-schema"), fmtConfig = el("fmt-config"),
        visual = el("visual"),
    )
    val preset = pagePreset()
    if (pageLayout(preset, kotlinx.browser.window.location.search) == PageLayout.SIDE_BY_SIDE) sideBySide(dom)
    val panes = openingPanes(preset)
    dom.schema.ta.value = panes.schema
    dom.config.ta.value = panes.config
    App(dom).start()
}

/**
 * Applies the side-by-side layout, the `.pg-layout-side` rules of `index.html`. The configuration
 * text and the Visual pane are next to each other. The schema is a panel above them that starts
 * folded, with a button in its heading that shows or hides it.
 */
private fun sideBySide(dom: PageDom) {
    document.body?.classList?.add("pg-layout-side")
    val pane = dom.schema.ta.closest("section") as? HTMLElement ?: return
    pane.classList.add("pg-collapsed")
    val toggle = document.createElement("button") as HTMLElement
    toggle.className = "fmt-btn pg-schema-toggle"
    toggle.setAttribute("type", "button")
    toggle.setAttribute("aria-controls", "schema")
    fun sync() {
        val collapsed = pane.classList.contains("pg-collapsed")
        toggle.textContent = if (collapsed) "show" else "hide"
        toggle.setAttribute("aria-expanded", (!collapsed).toString())
    }
    toggle.addEventListener("click", {
        pane.classList.toggle("pg-collapsed")
        sync()
        if (!pane.classList.contains("pg-collapsed")) dom.schema.ta.focus()
    })
    sync()
    dom.fmtSchema.parentElement?.insertBefore(toggle, dom.fmtSchema)
}

/**
 * The preset that a page defines as `window.xdlPlaygroundPreset = {schema, config, layout}` before
 * it loads the bundle, or null when it defines none. A field that is not a string is read as absent.
 */
private fun pagePreset(): PagePreset? {
    val preset = kotlinx.browser.window.asDynamic().xdlPlaygroundPreset
    if (preset == null || jsTypeOf(preset) != "object") return null
    fun field(value: dynamic): String? = if (jsTypeOf(value) == "string") value as String else null
    return PagePreset(field(preset.schema), field(preset.config), field(preset.layout))
}

/**
 * Starts the app on the playground page of the XDL website, which hosts this bundle. With no JS, that page shows
 * two static sample panes. This function replaces the sample `<pre>` of each pane with an editor ([siteEditor]), adds
 * the format buttons, and shows the elements that work only with JS. On a page without the two panes, it changes
 * nothing.
 *
 * An editor it builds is `div.pg-editor > pre.pg-hl > code`, then the textarea, with the `<pre>` hidden from assistive
 * technology. The overlay rules of the site's stylesheet select that structure.
 */
@JsExport
fun initSite() {
    val schemaPane = document.getElementById("pg-schema-pane") ?: return
    val configPane = document.getElementById("pg-config-pane") ?: return

    val dom = PageDom(
        schema = siteEditor(schemaPane, "Schema source (XDLS)", el("pg-schema-diags")),
        config = siteEditor(configPane, "Configuration source (XDL)", el("pg-config-diags")),
        effective = el("pg-effective"), meta = el("pg-meta"),
        fmtSchema = siteFormatButton(schemaPane), fmtConfig = siteFormatButton(configPane),
    )

    // The page hides the elements that work only with JS, and marks them `data-pg-live`.
    val live = document.querySelectorAll("[data-pg-live]")
    for (i in 0 until live.length) (live[i] as? HTMLElement)?.hidden = false

    App(dom).start()
}

private fun el(id: String): HTMLElement = document.getElementById(id) as HTMLElement

/** The editor built over the static sample of [pane], which starts with its text. Puts it in place of the sample. */
private fun siteEditor(pane: Element, ariaLabel: String, diags: HTMLElement): EditorDom {
    val srcPre = pane.querySelector("pre")!!
    val sample = (srcPre.textContent ?: "").removeSuffix("\n") + "\n"
    val editor = document.createElement("div") as HTMLElement
    editor.className = "pg-editor"
    val hl = document.createElement("pre") as HTMLElement
    hl.className = "pg-hl"
    hl.setAttribute("aria-hidden", "true")
    val code = document.createElement("code") as HTMLElement
    hl.appendChild(code)
    val ta = document.createElement("textarea") as HTMLTextAreaElement
    ta.value = sample
    ta.spellcheck = false
    ta.setAttribute("aria-label", ariaLabel)
    editor.appendChild(hl)
    editor.appendChild(ta)
    srcPre.replaceWith(editor)
    return EditorDom(ta, code, diags)
}

/** The format button of [pane], with the button classes of the site. Inserts it into the pane head, before the role. */
private fun siteFormatButton(pane: Element): HTMLElement {
    val head = pane.querySelector(".pane-head")!!
    val btn = document.createElement("button") as HTMLElement
    btn.setAttribute("type", "button")
    btn.className = "btn btn-ghost btn-sm"
    btn.textContent = "format"
    btn.title = "Alt+Shift+F"
    head.insertBefore(btn, head.querySelector(".pane-role"))
    return btn
}
