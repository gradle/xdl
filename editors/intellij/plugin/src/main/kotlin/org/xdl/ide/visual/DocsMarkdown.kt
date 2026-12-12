// The Jewel Markdown declarations that this file calls, such as `MarkdownProcessor` and `Markdown`, are
// `@ExperimentalJewelApi`.
@file:OptIn(ExperimentalJewelApi::class)

package org.xdl.ide.visual

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.intellij.ide.BrowserUtil
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.markdown.bridge.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.create
import org.jetbrains.jewel.markdown.Markdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.MarkdownText
import org.jetbrains.jewel.markdown.processing.MarkdownProcessor
import org.jetbrains.jewel.markdown.rendering.MarkdownBlockRenderer
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
import java.net.URI

/**
 * XDL doc comments (`///`, CommonMark) as the Visual tab shows them, rendered with Jewel's Markdown. [blocks] keeps
 * the blocks of the texts it parsed last, so that a row that scrolls back into view is not parsed again.
 */
internal object DocsMarkdown {
    /** A processor of plain CommonMark, with no extensions, so that a doc comment shows no images, tables or HTML. */
    private val processor = MarkdownProcessor()

    /**
     * The blocks of the texts shown last, with the least recently used dropped first. It is used only on the EDT,
     * as the tree is.
     */
    private val cache = object : LinkedHashMap<String, List<MarkdownBlock>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MarkdownBlock>>?) = size > CACHE_SIZE
    }
    private const val CACHE_SIZE = 512

    fun blocks(text: String): List<MarkdownBlock> = cache.getOrPut(text) { processor.processMarkdownDocument(text) }

    /**
     * Whether [docs] say more than their [summary], which is their first paragraph on one line. Docs that are only
     * that paragraph, wrapped over several lines, render the same and do not say more.
     */
    fun hasMore(docs: String, summary: String): Boolean = docs.lines().joinToString(" ") { it.trim() }.trim() != summary

    /**
     * Whether a click on the summary of a row opens its docs in full. A summary that [overflowed] its lines opens
     * them too, so that the user can read the rest that was cut off.
     */
    fun expandable(more: Boolean, overflowed: Boolean): Boolean = more || overflowed

    /**
     * The paragraph of [summary], or null when [summary] is not one paragraph, such as a list or a heading. It then
     * shows as plain text.
     */
    fun summaryParagraph(summary: String): MarkdownBlock.Paragraph? = blocks(summary).singleOrNull() as? MarkdownBlock.Paragraph

    /**
     * Whether the docs show as Markdown. They do not while a Find query matches them, since the matches are offsets
     * into the raw text, which rendering would move. The plain text shows the matches.
     */
    fun rendered(findQueryInDocs: String?): Boolean = findQueryInDocs == null

    /**
     * Whether a link clicked in docs opens. Only a web link opens, since the docs of a configuration are not
     * sanitized. A doc reference (`[Name]`) is not a link.
     */
    fun opens(url: String): Boolean {
        val scheme = runCatching { URI(url.trim()).scheme }.getOrNull()?.lowercase() ?: return false
        return scheme == "http" || scheme == "https"
    }

    /**
     * Whether a click at [now] is the click that a link took at [linkClickedAt]. Both are `System.nanoTime()`
     * values, and a [linkClickedAt] of 0 means no click.
     */
    fun justClicked(linkClickedAt: Long, now: Long): Boolean = linkClickedAt != 0L && now - linkClickedAt < LINK_CLICK_NANOS
    private const val LINK_CLICK_NANOS = 400_000_000L

    /**
     * The style that a summary gives [MarkdownText] beside its styling, which is empty.
     *
     * Deliberate: the color and the font size are not given here. [MarkdownText] merges them into each inline
     * style, code spans included, which would set code at the size of the prose. The styling of the renderer has
     * both, as it has for the docs in full. The summary and the docs in full then look the same.
     */
    val summaryOverrides: TextStyle = TextStyle()

    fun open(url: String) {
        if (opens(url)) BrowserUtil.browse(url.trim())
    }
}

/**
 * A styling and a renderer for docs in [color] at [fontSize], made once for each theme. An unspecified value takes
 * the value of the theme.
 */
@Composable
private fun docsRenderer(color: Color, fontSize: TextUnit): MarkdownBlockRenderer {
    val base = JewelTheme.defaultTextStyle
    val dark = JewelTheme.isDark
    return remember(color, fontSize, base, dark) {
        val style = base.copy(color = color.takeOrElse(base.color), fontSize = if (fontSize == TextUnit.Unspecified) base.fontSize else fontSize)
        MarkdownBlockRenderer.create(MarkdownStyling.create(baseTextStyle = style, blockVerticalSpacing = 6.dp))
    }
}

private fun Color.takeOrElse(other: Color) = if (this == Color.Unspecified) other else this

/**
 * [docs] in full as Markdown. A click on a link calls [onUrlClick] before the click handler of the caller, which can
 * then read the time of that click ([DocsMarkdown.justClicked]).
 */
@Composable
internal fun DocsBlock(
    docs: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    onUrlClick: (String) -> Unit = {},
) {
    Markdown(
        markdownBlocks = DocsMarkdown.blocks(docs),
        markdown = docs,
        modifier = modifier,
        selectable = false,
        onUrlClick = onUrlClick,
        blockRenderer = docsRenderer(color, fontSize),
    )
}

/**
 * [summary], one paragraph, as Markdown in at most [maxLines] lines. A summary that does not parse to one
 * paragraph, such as a list or a heading, shows as [fallback].
 */
@Composable
internal fun DocsSummary(
    summary: String,
    modifier: Modifier,
    color: Color,
    fontSize: TextUnit,
    maxLines: Int,
    onUrlClick: (String) -> Unit,
    onTextLayout: (TextLayoutResult) -> Unit = {},
    fallback: @Composable () -> Unit,
) {
    val paragraph = DocsMarkdown.summaryParagraph(summary)
    if (paragraph == null) {
        fallback()
        return
    }
    val renderer = docsRenderer(color, fontSize)
    MarkdownText(
        paragraph = paragraph,
        modifier = modifier,
        color = DocsMarkdown.summaryOverrides.color,
        fontSize = DocsMarkdown.summaryOverrides.fontSize,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = onTextLayout,
        onUrlClick = onUrlClick,
        styling = renderer.rootStyling.paragraph,
        blockRenderer = renderer,
    )
}
