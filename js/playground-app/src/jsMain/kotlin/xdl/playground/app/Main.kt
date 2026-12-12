package xdl.playground.app

// The part of the editor experience of a page that uses the DOM, apart from the Visual pane (`VisualPane.kt`). It calls
// the logic of `commonMain`, which uses no DOM and which the tests of this module run on the JVM.

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLTextAreaElement
import org.w3c.dom.Node
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import xdl.lsp.ClientCommands
import xdl.lsp.LineComments
import xdl.lsp.protocol.*
import xdl.playground.Diagnostic
import xdl.editor.model.EditPlan
import xdl.eval.RenderedEffectiveView
import xdl.playground.CONFIG_DOC
import xdl.playground.SCHEMA_DOC
import xdl.playground.SEVERITY_WARNING
import xdl.playground.completeConfigItems
import xdl.playground.completeSchemaItems
import xdl.playground.formatConfigText
import xdl.playground.formatSchemaText
import xdl.playground.registryCacheStats
import xdl.playground.semanticConfigTokens
import xdl.playground.semanticSchemaTokens
import xdl.playground.validate

internal fun Node.clearChildren() {
    while (firstChild != null) removeChild(firstChild!!)
}

/** One editor pane's elements: the transparent textarea, the highlight `<code>`, the diagnostics list. */
class EditorDom(val ta: HTMLTextAreaElement, val hl: HTMLElement, val diags: HTMLElement)

/**
 * The elements of the page that [App] runs on, which the entry point of the page finds or builds ([initApp],
 * [initSite]). [App] builds the completion popup and the caret mirror itself, since they are the same on every page.
 */
class PageDom(
    val schema: EditorDom,
    val config: EditorDom,
    val effective: HTMLElement,
    val meta: HTMLElement,
    val fmtSchema: HTMLElement,
    val fmtConfig: HTMLElement,
    /** The container of the Visual pane, or null on the playground page of the XDL website, which has none. */
    val visual: HTMLElement? = null,
)

/** An editor pane of [App]: its textarea with transparent text over its highlight, and its diagnostics list. */
internal class Editor(d: EditorDom, val isSchema: Boolean) {
    val ta: HTMLTextAreaElement = d.ta
    val hl: HTMLElement = d.hl
    val diagsEl: HTMLElement = d.diags
    var diags: List<Diagnostic> = emptyList()
    var session: SnippetSession? = null
    var prevLen: Int = 0

    val cursor: Int get() = ta.selectionStart ?: 0

    /** The font and box metrics of the textarea [ta]. */
    class Metrics(val font: String, val padding: String, val lineHeight: Double, val padTop: Double, val padBottom: Double)
    /**
     * The metrics of the textarea, read once, at the first use. They do not change while the page is open, since the
     * theme toggle of the site changes only colors and the icon of the toggle.
     *
     * Deliberate: it does not read the computed style at each use. A read of `getComputedStyle` forces the browser to
     * compute the style, and the callers run at each keystroke.
     */
    val metrics: Metrics by lazy {
        val cs = window.getComputedStyle(ta)
        Metrics(
            cs.font, cs.padding,
            cs.lineHeight.removeSuffix("px").toDoubleOrNull() ?: 0.0,
            cs.paddingTop.removeSuffix("px").toDoubleOrNull() ?: 0.0,
            cs.paddingBottom.removeSuffix("px").toDoubleOrNull() ?: 0.0,
        )
    }

    fun setValue(text: String, caret: Int) {
        ta.value = text
        // A change of the value by code fires no input event. Without this line, the next input event would count
        // this change in its delta, and move the stops of the snippet session by it.
        prevLen = text.length
        ta.setSelectionRange(caret, caret)
    }

    private var renderedText: String? = null
    private var renderedDiags: List<Diagnostic> = emptyList()
    private var renderedMark: TextMark? = null

    /** The range marked behind the text while the focus is elsewhere; see [TextMark]. */
    var mark: TextMark? = null

    fun renderHighlight() {
        val text = ta.value
        // Each validation renders both panes. This check keeps typing in one pane from tokenizing the other again.
        if (text == renderedText && diags == renderedDiags && mark == renderedMark) return
        renderedText = text
        renderedDiags = diags
        renderedMark = mark
        val tokens = if (isSchema) semanticSchemaTokens(text) else semanticConfigTokens(text)
        val frag = document.createDocumentFragment()
        for (seg in highlightSegments(text, tokens, diags, mark)) {
            if (seg.classes.isEmpty()) {
                frag.appendChild(document.createTextNode(seg.text))
            } else {
                val span = document.createElement("span") as HTMLElement
                span.className = seg.classes.joinToString(" ")
                span.textContent = seg.text
                frag.appendChild(span)
            }
        }
        frag.appendChild(document.createTextNode(ZERO_WIDTH_SPACE)) // so that an empty last line keeps its height
        hl.clearChildren()
        hl.appendChild(frag)
        syncScroll()
    }

    fun syncScroll() {
        val pre = hl.parentElement as HTMLElement
        pre.scrollTop = ta.scrollTop
        pre.scrollLeft = ta.scrollLeft
    }

    /**
     * Scrolls the view down to the caret when the caret is below it. The browser does so for an Enter it handles, and
     * not for the text that [App.onKeydown] writes for an Enter.
     */
    fun scrollCaretIntoView() {
        val m = metrics
        if (m.lineHeight <= 0.0) return
        val text = ta.value
        var line = 0
        for (i in 0 until cursor) if (text[i] == '\n') line++
        val caretBottom = m.padTop + (line + 1) * m.lineHeight
        val viewBottom = ta.scrollTop + ta.clientHeight - m.padBottom
        if (caretBottom > viewBottom) ta.scrollTop = caretBottom - ta.clientHeight + m.padBottom
        if (ta.scrollLeft > 0.0) ta.scrollLeft = 0.0
    }

    /**
     * Scrolls the line of [offset] to the middle of the view when the line is outside it, above or below. It is for a
     * navigation, such as a provenance chip, whose line can be above the view, where [scrollCaretIntoView] scrolls
     * only down.
     */
    fun reveal(offset: Int) {
        val m = metrics
        if (m.lineHeight <= 0.0) return
        val text = ta.value
        var line = 0
        for (i in 0 until minOf(offset, text.length)) if (text[i] == '\n') line++
        val top = m.padTop + line * m.lineHeight
        if (top < ta.scrollTop || top + m.lineHeight > ta.scrollTop + ta.clientHeight - m.padBottom) {
            ta.scrollTop = maxOf(0.0, top - ta.clientHeight / 2 + m.lineHeight)
        }
    }

    fun renderDiags() {
        diagsEl.clearChildren()
        if (diags.isEmpty()) {
            val li = document.createElement("li") as HTMLElement
            li.className = "pg-clean"
            li.textContent = "✓ no diagnostics"
            diagsEl.appendChild(li)
            return
        }
        for (d in diags) {
            val li = document.createElement("li") as HTMLElement
            li.className = if (d.severity == SEVERITY_WARNING) "pg-warning" else "pg-error"
            val where = d.line?.let { "${d.line}:${d.column} " } ?: ""
            li.textContent = "$where${d.message}"
            li.title = "click to select the range"
            li.addEventListener("click", {
                ta.focus()
                ta.setSelectionRange(d.startOffset, maxOf(d.endOffset, d.startOffset + 1))
            })
            diagsEl.appendChild(li)
        }
    }
}

/**
 * The editor experience of one page. An entry point builds it over the [PageDom] of its page, and calls [start]. One
 * implementation serves the two pages, this module's `index.html` and the playground page of the XDL website,
 * which hosts this bundle. A page builds one [App].
 *
 * It renders with the `pg-*` and `tok-*` classes of the stylesheet of the site, which `index.html` defines too. The
 * Visual pane and its text marks have classes of their own, which only `index.html` defines, since the site's page has
 * no Visual pane.
 */
internal class App(private val dom: PageDom) {
    val schema = Editor(dom.schema, isSchema = true)
    val config = Editor(dom.config, isSchema = false)

    val popup = (document.createElement("div") as HTMLElement).apply { className = "pg-popup" }
    val popupList = (document.createElement("ul") as HTMLElement).apply {
        setAttribute("role", "listbox")
        // Both textareas name the list in `aria-controls`, and its active option in `aria-activedescendant`
        // (`optionId`). The id is a constant, since the two editors share the popup and a page builds one `App`.
        id = LIST_ID
    }
    val popupDocs = (document.createElement("div") as HTMLElement).apply { className = "pg-docs" }
    val mirror = (document.createElement("div") as HTMLElement).apply {
        className = "pg-mirror"
        setAttribute("aria-hidden", "true")
    }

    var popupEditor: Editor? = null
    var popupFiltered: List<CompletionItem> = emptyList()
    var popupActive = 0
    var lastCompletionMs: Double? = null
    var validateTimer: Int? = null
    /**
     * Whether the Visual pane is writing into the configuration pane, by a planned edit or by an undo
     * or a redo. While it is, the input handler opens no completion popup and keeps the mark.
     */
    private var applyingPlan = false

    val visual: VisualPane? = dom.visual?.let { host ->
        VisualPane(host, { schema.ta.value }, { config.ta.value }, ::applyPlan, ::markNode, ::history, ::markDeclaration)
    }

    /**
     * Marks [at], the declaration that Go to Declaration reaches from a row of the Visual pane, in place of the
     * navigation of the language server (`docs/specs/visual-editor-ux.md` §9). This function marks it in the pane of
     * its document, and selects it and scrolls to it there while that pane has no focus. That is the schema pane for a
     * schema declaration, and the configuration pane for a rule or a preset in it. The focus stays in the tree, since
     * the page has no Back to return with.
     */
    fun markDeclaration(at: xdl.editor.model.Location) {
        val ed = when (at.document) {
            SCHEMA_DOC -> schema
            CONFIG_DOC -> config
            else -> return
        }
        val end = at.range.end.coerceIn(0, ed.ta.value.length)
        val start = at.range.start.coerceIn(0, end)
        if (start >= end) return
        ed.mark = TextMark(start, end, TextMark.Kind.WRITTEN)
        ed.renderHighlight()
        if (document.activeElement !== ed.ta) {
            ed.ta.setSelectionRange(start, end)
            ed.reveal(start)
        }
    }

    /**
     * Marks [node], selected in the Visual pane, in the configuration pane, or clears the mark for null. The range is
     * that of [TextMarks.forNode]. This function draws it behind the text, since a textarea without the focus shows no
     * caret or selection. While the textarea has no focus, it also scrolls the range into view and makes it the
     * selection of the textarea, where the caret is when the focus comes back. The mark stays until the user types or
     * moves the caret in the pane ([clearMark]).
     */
    fun markNode(node: xdl.editor.model.Node?) {
        val m = node?.let { TextMarks.forNode(it, CONFIG_DOC, config.ta.value.length) }
        config.mark = m
        config.renderHighlight()
        if (m != null && document.activeElement !== config.ta) {
            config.ta.setSelectionRange(m.start, m.end)
            config.reveal(m.start)
        }
    }

    /**
     * Removes the mark of the configuration pane, for a user back in its text, where the caret shows. The Visual pane
     * clears its marked row too ([VisualPane.unmark]).
     */
    fun clearMark() {
        visual?.unmark()
        if (config.mark == null) return
        config.mark = null
        config.renderHighlight()
    }

    // region Validation

    fun runValidation() {
        val t0 = window.performance.now()
        val result = validate(schema.ta.value, config.ta.value)
        val ms = window.performance.now() - t0
        schema.diags = result.schemaDiagnostics
        config.diags = result.configDiagnostics
        schema.renderDiags()
        config.renderDiags()
        schema.renderHighlight()
        config.renderHighlight()
        renderEffective(result.effectiveView)
        val tv = window.performance.now()
        visual?.refresh()
        val visualMs = visual?.let { " · visual: ${(window.performance.now() - tv).asDynamic().toFixed(1)} ms" } ?: ""
        val cache = registryCacheStats()
        val completion = lastCompletionMs?.let { " · completion: ${it.asDynamic().toFixed(1)} ms" } ?: ""
        dom.meta.textContent =
            "validate: ${ms.asDynamic().toFixed(1)} ms$visualMs · registry: ${if (cache.lastWasHit) "cached" else "rebuilt"}$completion"
    }

    fun scheduleValidation() {
        validateTimer?.let { window.clearTimeout(it) }
        validateTimer = window.setTimeout({ runValidation() }, VALIDATION_DEBOUNCE_MS)
    }

    // endregion

    // region Visual editor

    /**
     * Writes a planned visual edit into the configuration pane as one change. It folds the edits of the plan into the
     * span that covers them ([coveringReplacement]). It types the span over the text with the command `insertText` of
     * `execCommand`, or `delete` for an empty text, which the browser records as one step of its undo history. Ctrl+Z
     * in the pane then takes the edit back. Where the browser does not support the command, this function sets the
     * text, with no undo.
     *
     * It then runs the validation, and with it the refresh of the Visual pane, at once and not after the debounce, so
     * that the tree shows the edit with no delay.
     */
    fun applyPlan(plan: EditPlan.Planned) {
        val ta = config.ta
        val before = ta.value
        val span = coveringReplacement(before, plan.edits)
        if (span != null) {
            val after = before.substring(0, span.start) + span.text + before.substring(span.end)
            if (after != before) {
                applyingPlan = true
                try {
                    ta.asDynamic().focus(js("({preventScroll: true})"))
                    ta.setSelectionRange(span.start, span.end)
                    val command = if (span.text.isEmpty()) "delete" else "insertText"
                    val done = try {
                        document.asDynamic().execCommand(command, false, span.text) == true
                    } catch (_: Throwable) {
                        false
                    }
                    if (!done || ta.value != after) config.setValue(after, span.start + span.text.length)
                } finally {
                    applyingPlan = false
                }
                config.prevLen = ta.value.length
                config.session = null
                closePopup()
                // The caret goes to the text that the edit wrote (`writtenAfter`), and the pane scrolls to it. While
                // the pane has no focus, this function marks the written text, until the mark of a selected row
                // replaces it.
                writtenAfter(plan.edits)?.let { written ->
                    ta.setSelectionRange(written.first, written.first)
                    if (!written.isEmpty() && document.activeElement !== ta) {
                        config.mark = TextMark(written.first, written.last + 1, TextMark.Kind.WRITTEN)
                        config.renderHighlight()
                    }
                    config.reveal(written.first)
                }
            }
        }
        validateTimer?.let { window.clearTimeout(it) }
        runValidation()
    }

    /**
     * Undoes, or redoes for [redo], one step of the native history of the configuration pane (`execCommand`), for the
     * toolbar of the Visual pane. Each planned edit is one step of that history, so the toolbar and Ctrl+Z in the pane
     * share one history. It then runs the validation at once, and the Visual pane renders again and gives the focus
     * back to its button.
     */
    fun history(redo: Boolean) {
        val ta = config.ta
        val before = ta.value
        applyingPlan = true
        try {
            ta.asDynamic().focus(js("({preventScroll: true})"))
            try {
                document.asDynamic().execCommand(if (redo) "redo" else "undo", false, null)
            } catch (_: Throwable) {
                // A browser that does not support the command leaves the text as it is.
            }
        } finally {
            applyingPlan = false
        }
        if (ta.value != before) {
            config.prevLen = ta.value.length
            config.session = null
            closePopup()
        }
        validateTimer?.let { window.clearTimeout(it) }
        runValidation()
    }

    // endregion

    // region Completion popup

    fun caretPixels(ed: Editor): Pair<Double, Double> {
        val ta = ed.ta
        mirror.style.width = "${ta.clientWidth}px"
        mirror.style.font = ed.metrics.font
        mirror.style.padding = ed.metrics.padding
        mirror.textContent = ta.value.substring(0, ed.cursor)
        val marker = document.createElement("span") as HTMLElement
        marker.textContent = ZERO_WIDTH_SPACE
        mirror.appendChild(marker)
        val taRect = ta.getBoundingClientRect()
        val mRect = mirror.getBoundingClientRect()
        val mkRect = marker.getBoundingClientRect()
        return Pair(
            taRect.left + window.scrollX + (mkRect.left - mRect.left) - ta.scrollLeft,
            taRect.top + window.scrollY + (mkRect.top - mRect.top) - ta.scrollTop + mkRect.height,
        )
    }

    fun queryItems(ed: Editor): List<CompletionItem> {
        val t0 = window.performance.now()
        val items =
            if (ed.isSchema) completeSchemaItems(schema.ta.value, ed.cursor)
            else completeConfigItems(schema.ta.value, config.ta.value, ed.cursor)
        lastCompletionMs = window.performance.now() - t0
        return items
    }

    fun openPopup(ed: Editor) {
        popupEditor = ed
        popupFiltered = emptyList()
        popupActive = 0
        refreshPopup()
    }

    fun refreshPopup() {
        val ed = popupEditor ?: return
        // Deliberate: each refresh queries the engine again, and does not filter the last list of items. The engine
        // narrows some sets of items by the partial name typed, so the list must widen again after a Backspace. The
        // query reuses the registry of an unchanged schema text (`schemaArtifacts` in `:playground`).
        val items = queryItems(ed)
        val filtered = filterAndSort(items, ed.ta.value, ed.cursor)
        if (filtered.isEmpty()) {
            closePopup(); return
        }
        popupFiltered = filtered
        popupActive = minOf(popupActive, filtered.size - 1)
        popupList.clearChildren()
        for ((idx, item) in filtered.withIndex()) {
            popupList.appendChild(popupItem(item, idx))
        }
        renderDocs(popupDocs, popupFiltered[popupActive].documentation?.right?.value)
        val (x, y) = caretPixels(ed)
        popup.style.left = "${x}px"
        popup.style.top = "${y + 4}px"
        popup.style.display = "block"
        ed.ta.setAttribute("aria-expanded", "true")
        setActiveDescendant(ed)
        popupList.children.item(popupActive)?.asDynamic()?.scrollIntoView(js("({block: 'nearest'})"))
    }

    private fun popupItem(item: CompletionItem, idx: Int): HTMLElement {
        val li = document.createElement("li") as HTMLElement
        li.setAttribute("role", "option")
        // An id from the index names the right item, since each refresh builds the whole list again.
        li.id = optionId(idx)
        // `aria-selected` is the only mark of the active item, with no class. The stylesheets of both pages select
        // `li[aria-selected="true"]`.
        li.setAttribute("aria-selected", if (idx == popupActive) "true" else "false")
        val badge = document.createElement("span") as HTMLElement
        val k = item.kind?.name ?: "other"
        // Each kind gets its class, and a kind with no rule of its own in the stylesheet has the style of `.pg-kind`.
        badge.className = "pg-kind pg-kind-$k"
        badge.textContent = k.take(1)
        li.appendChild(badge)
        val label = document.createElement("span") as HTMLElement
        label.textContent = item.label
        li.appendChild(label)
        item.labelDetails?.detail?.let {
            val ld = document.createElement("span") as HTMLElement
            ld.className = "pg-ldetail"
            ld.textContent = it
            li.appendChild(ld)
        }
        val desc = item.labelDetails?.description ?: (if (item.labelDetails?.detail != null) null else item.detail)
        desc?.let {
            val dd = document.createElement("span") as HTMLElement
            dd.className = "pg-ldesc"
            dd.textContent = it
            li.appendChild(dd)
        }
        li.addEventListener("mousedown", { e ->
            e.preventDefault()
            popupActive = idx
            accept()
        })
        return li
    }

    fun closePopup() {
        popup.style.display = "none"
        popupEditor?.ta?.let {
            it.setAttribute("aria-expanded", "false")
            it.removeAttribute("aria-activedescendant")
        }
        popupEditor = null
    }

    private fun setActiveDescendant(ed: Editor) {
        ed.ta.setAttribute("aria-activedescendant", optionId(popupActive))
    }

    private fun optionId(idx: Int): String = "$LIST_ID-opt-$idx"

    /**
     * Moves the active item of the popup by [dir], and shows its docs.
     *
     * Deliberate: it does not call [refreshPopup], which queries the engine, builds the list again and measures the
     * caret. The text has not changed, so the items are the same.
     */
    fun moveSelection(dir: Int) {
        if (popupFiltered.isEmpty()) return
        val next = (popupActive + dir).coerceIn(0, popupFiltered.size - 1)
        if (next == popupActive) return
        (popupList.children.item(popupActive) as? HTMLElement)?.setAttribute("aria-selected", "false")
        popupActive = next
        val li = popupList.children.item(popupActive) as? HTMLElement
        li?.setAttribute("aria-selected", "true")
        popupEditor?.let { setActiveDescendant(it) }
        renderDocs(popupDocs, popupFiltered[popupActive].documentation?.right?.value)
        li?.asDynamic()?.scrollIntoView(js("({block: 'nearest'})"))
    }

    fun accept() {
        val ed = popupEditor ?: return
        val item = popupFiltered.getOrNull(popupActive) ?: return
        val cursor = ed.cursor
        val start = replaceStart(ed.ta.value, cursor, item)
        val end = replaceEnd(ed.ta.value, cursor, item)
        ed.session = null

        var insert = item.textEdit?.let { it.left.newText } ?: item.insertText ?: item.label
        var stops = emptyList<TabStop>()
        if (item.insertTextFormat == InsertTextFormat.Snippet) {
            val expanded = expandSnippet(insert, indentAt(ed.ta.value, start))
            insert = expanded.text
            stops = expanded.stops
        }

        ed.setValue(ed.ta.value.substring(0, start) + insert + ed.ta.value.substring(end), start + insert.length)
        if (stops.isNotEmpty()) {
            val session = SnippetSession(stops, start)
            ed.session = session
            selectStop(ed, session)
        }
        closePopup()
        ed.ta.focus()
        ed.renderHighlight()
        scheduleValidation()
        // The command `ClientCommands.TRIGGER_SUGGEST` of an item opens the popup again at the new caret. The engine
        // gives it, for example, to the item of a property whose type is a union, and to the package segment of a
        // qualified head.
        if (item.command?.commandId == ClientCommands.TRIGGER_SUGGEST) {
            openPopup(ed)
        }
    }

    // endregion

    // region Snippet sessions

    fun selectStop(ed: Editor, session: SnippetSession) {
        val stop = session.current
        ed.ta.setSelectionRange(stop.start, stop.end)
    }

    fun advanceStop(ed: Editor, dir: Int) {
        val session = ed.session ?: return
        if (session.advance(dir)) {
            selectStop(ed, session)
        } else {
            // Past either end, the session ends, and the caret goes to the end of the selected stop, as `endSession`
            // does for Esc.
            ed.session = null
            val end = ed.ta.selectionEnd ?: 0
            ed.ta.setSelectionRange(end, end)
        }
    }

    /** Toggles the line comments of the selected lines, for Cmd+/ or Ctrl+/, and keeps the selection on them. */
    fun toggleLineComments(ed: Editor) {
        val text = ed.ta.value
        val start = ed.ta.selectionStart ?: 0
        val end = ed.ta.selectionEnd ?: start
        val edits = LineComments.toggle(text, start, end)
        if (edits.isEmpty()) return
        ed.session = null
        closePopup()
        val newEnd = LineComments.mapOffset(end, edits, stickBefore = false)
        ed.setValue(LineComments.apply(text, edits), newEnd)
        ed.ta.setSelectionRange(LineComments.mapOffset(start, edits, stickBefore = start != end), newEnd)
        ed.renderHighlight()
        scheduleValidation()
    }

    /**
     * Ends the snippet session of [ed], for Esc, and puts the caret at the end of the selected placeholder. A
     * placeholder left selected would be replaced by the next character typed.
     */
    fun endSession(ed: Editor) {
        ed.session = null
        val end = ed.ta.selectionEnd ?: 0
        ed.ta.setSelectionRange(end, end)
    }

    // endregion

    // region Formatting

    /**
     * Replaces the text of [ed] with its canonical form, and keeps the caret by the rule of [spliceCaret]. It keeps the
     * scroll too, and ends the snippet session, whose stops the new text does not keep.
     */
    fun formatPane(ed: Editor) {
        val before = ed.ta.value
        val after = if (ed.isSchema) formatSchemaText(before) else formatConfigText(before)
        if (after == before) return
        val splice = spliceCaret(before, after, ed.cursor)
        val scrollTop = ed.ta.scrollTop
        val scrollLeft = ed.ta.scrollLeft
        ed.session = null
        closePopup()
        ed.setValue(after, splice.newCaret)
        ed.ta.scrollTop = scrollTop
        ed.ta.scrollLeft = scrollLeft
        ed.renderHighlight()
        scheduleValidation()
    }

    // endregion

    // region Wiring

    fun onKeydown(ed: Editor, e: KeyboardEvent) {
        if (popupEditor === ed) {
            when (e.key) {
                "ArrowDown" -> { e.preventDefault(); moveSelection(1); return }
                "ArrowUp" -> { e.preventDefault(); moveSelection(-1); return }
                "Enter", "Tab" -> { e.preventDefault(); accept(); return }
                "Escape" -> { e.preventDefault(); closePopup(); ed.ta.focus(); return }
            }
        }
        // In a snippet session, Up and Down cycle the choices of a choice stop (`${N|a,b|}`). At any other stop, they
        // move the caret.
        if ((e.key == "ArrowDown" || e.key == "ArrowUp") && ed.session != null) {
            val session = ed.session!!
            val replacement = session.cycle(if (e.key == "ArrowDown") 1 else -1)
            if (replacement != null) {
                e.preventDefault()
                val stop = session.current
                val oldEnd = stop.end
                ed.setValue(
                    ed.ta.value.substring(0, stop.start) + replacement + ed.ta.value.substring(oldEnd),
                    stop.start + replacement.length,
                )
                session.adjust(oldEnd, stop.start + replacement.length - oldEnd)
                selectStop(ed, session)
                ed.renderHighlight()
                scheduleValidation()
                return
            }
        }
        if (e.key == " " && e.ctrlKey) { e.preventDefault(); openPopup(ed); return }
        if (e.key == "/" && (e.metaKey || e.ctrlKey) && !e.altKey) { e.preventDefault(); toggleLineComments(ed); return }
        if (e.code == "KeyF" && e.altKey && e.shiftKey) { e.preventDefault(); formatPane(ed); return }
        if (e.key == "Tab" && ed.session != null) { e.preventDefault(); advanceStop(ed, if (e.shiftKey) -1 else 1); return }
        // Enter on a choice stop keeps the choice and moves to the next stop, as Tab does, since the newline below
        // would replace the selected choice. At any other stop, Enter starts a line, since a placeholder may span
        // several lines.
        if (e.key == "Enter" && ed.session?.current?.choices?.isNotEmpty() == true) {
            e.preventDefault(); advanceStop(ed, 1); return
        }
        if (e.key == "Escape" && ed.session != null) { e.preventDefault(); endSession(ed); ed.ta.focus(); return }
        if (e.key == "Tab") {
            e.preventDefault()
            val at = ed.ta.selectionStart ?: 0
            val end = ed.ta.selectionEnd ?: at
            val replaced = end - at
            ed.setValue(ed.ta.value.substring(0, at) + "  " + ed.ta.value.substring(end), at + 2)
            ed.session?.adjust(at, 2 - replaced)
            ed.renderHighlight()
            scheduleValidation()
            return
        }
        if (e.key == "Enter") {
            e.preventDefault()
            val at = ed.ta.selectionStart ?: 0
            val end = ed.ta.selectionEnd ?: at
            // The new line takes the indent of the line up to the caret (`indentAt`). In a `//` or `///` comment, it
            // also continues the comment (`LineComments.continuation`), and the text moved down loses its leading
            // blanks.
            val value = ed.ta.value
            val comment = LineComments.continuation(value, at)
            var rest = end
            if (comment != null) while (rest < value.length && (value[rest] == ' ' || value[rest] == '\t')) rest++
            val insert = "\n" + indentAt(value, at) + (comment ?: "")
            ed.setValue(value.substring(0, at) + insert + value.substring(rest), at + insert.length)
            ed.session?.adjust(at, insert.length - (rest - at))
            ed.scrollCaretIntoView()
            ed.renderHighlight()
            scheduleValidation()
        }
    }

    fun onInput(ed: Editor, e: Event) {
        // The stops of a snippet session move with the edit.
        val delta = ed.ta.value.length - ed.prevLen
        ed.session?.adjust(ed.cursor - maxOf(delta, 0), delta)
        ed.prevLen = ed.ta.value.length

        // Typing in the configuration removes the mark. A planned edit keeps it, since the Visual pane
        // marks the row again.
        if (!ed.isSchema && !applyingPlan) { ed.mark = null; visual?.unmark() }
        // Typing in the schema removes the mark of a declaration there.
        if (ed.isSchema) ed.mark = null
        ed.renderHighlight()
        scheduleValidation()
        if (applyingPlan) return
        val ch = e.asDynamic().data as? String
        val inputType = e.asDynamic().inputType as? String
        if (popupEditor === ed) {
            if (inputType == "deleteContentBackward" || (ch != null && ch.length == 1 && POPUP_CHARS.matches(ch))) refreshPopup()
            else closePopup()
        } else if (ch != null && ch.length == 1 && TRIGGER_CHARS.matches(ch) && ed.session == null) {
            // In a snippet session, typing opens no popup, since an open popup takes Tab from the stops. Ctrl+Space
            // still opens it.
            openPopup(ed)
        }
    }

    fun wire(ed: Editor) {
        ed.prevLen = ed.ta.value.length
        // The textarea is an ARIA 1.2 combobox of the listbox of the popup, which is at body level. The focus stays in
        // the textarea, and `aria-activedescendant` names the active option. `refreshPopup`, `moveSelection` and
        // `closePopup` set `aria-expanded` and `aria-activedescendant`.
        ed.ta.setAttribute("role", "combobox")
        ed.ta.setAttribute("aria-autocomplete", "list")
        ed.ta.setAttribute("aria-haspopup", "listbox")
        ed.ta.setAttribute("aria-expanded", "false")
        ed.ta.setAttribute("aria-controls", LIST_ID)
        ed.ta.addEventListener("keydown", { e -> onKeydown(ed, e as KeyboardEvent) })
        ed.ta.addEventListener("input", { e -> onInput(ed, e) })
        ed.ta.addEventListener("scroll", { ed.syncScroll() })
        ed.ta.addEventListener("blur", {
            window.setTimeout({ if (popupEditor === ed) closePopup() }, BLUR_CLOSE_DELAY_MS)
        })
        ed.ta.addEventListener("click", {
            closePopup()
            // A click in a stop of the session makes it the current stop, and a click elsewhere ends the session.
            val session = ed.session
            if (session != null && !session.retarget(ed.cursor)) ed.session = null
            if (!ed.isSchema) { clearMark(); visual?.followCaret(ed.cursor) }
            else if (ed.mark != null) { ed.mark = null; ed.renderHighlight() }
        })
        // The selection of the Visual pane follows the caret that the user moves in the configuration.
        if (!ed.isSchema) ed.ta.addEventListener("keyup", { e ->
            if ((e as KeyboardEvent).key in CARET_KEYS) { clearMark(); visual?.followCaret(ed.cursor) }
        })
    }

    fun start() {
        wire(schema)
        wire(config)
        popup.appendChild(popupList)
        popup.appendChild(popupDocs)
        document.body!!.appendChild(popup)
        document.body!!.appendChild(mirror)
        // A press anywhere in the popup, on an item, on the docs or on the scroll bar, leaves the focus in the editor.
        popup.addEventListener("mousedown", { e -> e.preventDefault() })
        dom.fmtSchema.addEventListener("click", { formatPane(schema); schema.ta.focus() })
        dom.fmtConfig.addEventListener("click", { formatPane(config); config.ta.focus() })
        runValidation()
    }

    // endregion

    // region Effective view

    /**
     * Fills the effective pane with [view], in a grid of two columns ([effectiveLines]). The first column holds the
     * code, highlighted with the semantic tokens of the editors. The second holds the provenance chips of each line,
     * one per [xdl.eval.ProvenanceSpan]. A chip with an origin is a button that selects the origin. So is a property
     * or extension name that resolves to a schema declaration. A name leads to the schema, and a chip to the
     * contribution, as in the effective view of the language server (`docs/specs/effective-view.md` §5).
     */
    fun renderEffective(view: RenderedEffectiveView?) {
        val el = dom.effective
        el.clearChildren()
        if (view == null) {
            el.className = ""
            el.textContent = "(no effective definition — fix the diagnostics above)"
            return
        }
        el.className = "pg-eff-doc"
        val frag = document.createDocumentFragment()
        for (line in effectiveLines(view, semanticConfigTokens(view.text))) {
            val code = document.createElement("span") as HTMLElement
            code.className = "pg-eff-code"
            for (seg in line.segments) code.appendChild(segmentNode(seg))
            // A zero-width space gives an empty line the height of a line.
            if (line.segments.isEmpty()) code.appendChild(document.createTextNode(ZERO_WIDTH_SPACE))
            frag.appendChild(code)
            val chips = document.createElement("span") as HTMLElement
            chips.className = "pg-eff-chips"
            for (chip in line.chips) chips.appendChild(chipNode(chip))
            frag.appendChild(chips)
        }
        el.appendChild(frag)
    }

    private fun segmentNode(seg: EffSegment): Node {
        val link = seg.link ?: return if (seg.classes.isEmpty()) {
            document.createTextNode(seg.text)
        } else {
            (document.createElement("span") as HTMLElement).also {
                it.className = seg.classes.joinToString(" ")
                it.textContent = seg.text
            }
        }
        return (document.createElement("button") as HTMLElement).also {
            it.setAttribute("type", "button")
            it.className = (listOf("pg-eff-name") + seg.classes).joinToString(" ")
            it.textContent = seg.text
            it.title = "declared in ${locate(link)}"
            it.addEventListener("click", { navigateTo(link) })
        }
    }

    private fun chipNode(chip: Chip): HTMLElement {
        val target = chip.target
            ?: return (document.createElement("span") as HTMLElement).also {
                it.className = "pg-chip"
                it.textContent = chip.label
                it.title = chip.title
            }
        val side = if (target.documentName == SCHEMA_DOC) "pg-chip-schema" else "pg-chip-config"
        return (document.createElement("button") as HTMLElement).also {
            it.setAttribute("type", "button")
            it.className = "pg-chip $side"
            it.textContent = chip.label
            it.title = "${chip.title} → ${locate(target)}"
            it.setAttribute("aria-label", "${chip.title}; go to ${locate(target)}")
            it.addEventListener("click", { navigateTo(target) })
        }
    }

    /**
     * Selects the range of [target] in the pane of its document, and scrolls the pane and the line into view. As for a
     * click on a diagnostic ([Editor.renderDiags]), the selection holds at least one character.
     */
    private fun navigateTo(target: ChipTarget) {
        val ed = if (target.documentName == SCHEMA_DOC) schema else config
        ed.ta.focus()
        ed.ta.setSelectionRange(target.start, maxOf(target.end, target.start + 1))
        ed.reveal(target.start)
        ed.ta.asDynamic().scrollIntoView(js("({block: 'center', behavior: 'smooth'})"))
    }

    /**
     * The position of [target] as `<doc>:<line>:<col>`, with both numbers from 1. It reads the text of the pane, the
     * document whose offsets the target holds.
     */
    private fun locate(target: ChipTarget): String {
        val text = if (target.documentName == SCHEMA_DOC) schema.ta.value else config.ta.value
        var line = 1
        var col = 1
        for (i in 0 until minOf(target.start, text.length)) {
            if (text[i] == '\n') { line++; col = 1 } else col++
        }
        return "${target.documentName}:$line:$col"
    }

    // endregion

    companion object {
        private const val LIST_ID = "pg-completion-list"
        private const val VALIDATION_DEBOUNCE_MS = 150
        private const val BLUR_CLOSE_DELAY_MS = 100
        /** The characters whose typing refreshes an open popup, which any other character closes ([TRIGGER_CHARS]). */
        private val POPUP_CHARS = Regex("[A-Za-z0-9_\\-:]")
        /**
         * The characters whose typing opens the popup, outside a snippet session.
         *
         * Deliberate: `.` is in neither set. Typing the dot of a qualified head then closes an open popup and opens
         * none, and a letter after it, or Ctrl+Space, opens the popup on the members of the package. The reason for
         * leaving `.` out is not recorded.
         */
        private val TRIGGER_CHARS = Regex("[A-Za-z_:]")
    }
}

/**
 * Renders the Markdown docs [markdown] into [el], as elements built from the nodes of [parseDocMarkdown]. Empty docs
 * add nothing, so that the `.pg-docs:empty` rule of both pages hides the docs of the completion popup. A web link
 * opens in a new tab. Its click stops at the link, so that a click handler around the docs, such as one that folds
 * them, does not get it.
 *
 * Deliberate: it builds each element, and does not set `innerHTML`, so that the docs cannot inject markup.
 */
internal fun renderDocs(el: HTMLElement, markdown: String?) {
    el.clearChildren()
    for (node in parseDocMarkdown(markdown.orEmpty())) el.appendChild(renderDocNode(node))
}

/**
 * Appends [text] to [parent] as inline Markdown when it is one paragraph, and else as the plain text it was written as,
 * such as for a list or a code block. A link shows as its text, since links open only from the docs in full
 * (`docs/specs/visual-editor-ux.md` §4).
 */
internal fun appendInlineDocs(parent: HTMLElement, text: String) {
    val para = parseDocMarkdown(text).singleOrNull() as? DocNode.Para
    if (para == null) parent.appendChild(document.createTextNode(text))
    else appendSpans(parent, para.spans, links = false)
}

private fun renderDocNode(node: DocNode): HTMLElement = when (node) {
    is DocNode.Code -> (document.createElement("pre") as HTMLElement).also { pre ->
        val code = document.createElement("code")
        code.textContent = node.text
        pre.appendChild(code)
    }
    is DocNode.Para -> (document.createElement("p") as HTMLElement).also { appendSpans(it, node.spans) }
    is DocNode.Bullets -> (document.createElement("ul") as HTMLElement).also { ul ->
        for (item in node.items) {
            val li = document.createElement("li") as HTMLElement
            appendSpans(li, item)
            ul.appendChild(li)
        }
    }
}

private fun appendSpans(parent: HTMLElement, spans: List<DocSpan>, links: Boolean = true) {
    for (s in spans) {
        var node: Node = document.createTextNode(s.text)
        if (s.code) node = document.createElement("code").also { it.appendChild(node) }
        if (s.em) node = document.createElement("em").also { it.appendChild(node) }
        if (s.strong) node = document.createElement("strong").also { it.appendChild(node) }
        if (links && s.href != null) node = (document.createElement("a") as HTMLElement).also { a ->
            a.setAttribute("href", s.href)
            a.setAttribute("target", "_blank")
            a.setAttribute("rel", "noopener noreferrer")
            a.addEventListener("click", { e -> e.stopPropagation() })
            a.appendChild(node)
        }
        parent.appendChild(node)
    }
}

private const val ZERO_WIDTH_SPACE = "\u200b"

private val CARET_KEYS = setOf("ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight", "Home", "End", "PageUp", "PageDown")
