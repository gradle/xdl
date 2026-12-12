package org.xdl.ide.visual

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the docs of a row render as Markdown, which links open, and when a summary expands ([DocsMarkdown]). */
class DocsMarkdownTest {

    @Test
    fun `docs render as markdown unless a find query matches them`() {
        assertTrue(DocsMarkdown.rendered(null))
        assertFalse(DocsMarkdown.rendered("port"))
    }

    @Test
    fun `only web links open`() {
        assertTrue(DocsMarkdown.opens("https://gradle.org/docs"))
        assertTrue(DocsMarkdown.opens(" HTTP://example.com "))
        assertFalse(DocsMarkdown.opens("file:///etc/passwd"))
        assertFalse(DocsMarkdown.opens("javascript:alert(1)"))
        assertFalse(DocsMarkdown.opens("Name"))
        assertFalse(DocsMarkdown.opens("not a uri at all%"))
    }

    @Test
    fun `a parse is kept per text`() {
        val text = "The `port` the server **listens** on."
        assertSame(DocsMarkdown.blocks(text), DocsMarkdown.blocks(text))
    }

    @Test
    fun `a one-paragraph summary renders, a list or heading falls back to plain text`() {
        assertNotNull(DocsMarkdown.summaryParagraph("The `port` the server **listens** on …"))
        assertNull(DocsMarkdown.summaryParagraph("- one item"))
        assertNull(DocsMarkdown.summaryParagraph("# Heading"))
    }

    @Test
    fun `a click right after a link's is the link's, a later one folds the docs`() {
        assertFalse(DocsMarkdown.justClicked(0L, 5_000_000_000L))
        assertTrue(DocsMarkdown.justClicked(1_000_000_000L, 1_100_000_000L))
        assertFalse(DocsMarkdown.justClicked(1_000_000_000L, 2_000_000_000L))
    }

    @Test
    fun `one paragraph wrapped over lines has nothing more than its summary`() {
        val summary = "User-written `Reaction` classes. Optional — a plugin with none omits it."
        assertFalse(DocsMarkdown.hasMore("User-written `Reaction` classes.\nOptional — a plugin with none\n  omits it.", summary))
        assertFalse(DocsMarkdown.hasMore(summary, summary))
        assertTrue(DocsMarkdown.hasMore("User-written `Reaction` classes.\n\nA second paragraph.", "User-written `Reaction` classes."))
        assertTrue(DocsMarkdown.hasMore("Some items:\n- one", "Some items:"))
    }

    @Test
    fun `a summary's code spans keep the size the docs in full give them`() {
        // The merge that Jewel's `MarkdownText` makes of `summaryOverrides` into the code span style of its styling.
        val code = SpanStyle(fontSize = 11.sp, color = Color.Gray)
        val merged = code.merge(DocsMarkdown.summaryOverrides.toSpanStyle())
        assertEquals(code.fontSize, merged.fontSize)
        assertEquals(code.color, merged.color)
    }

    @Test
    fun `a summary cut off at its last line expands even with nothing more past it`() {
        assertTrue(DocsMarkdown.expandable(more = false, overflowed = true))
        assertTrue(DocsMarkdown.expandable(more = true, overflowed = false))
        assertFalse(DocsMarkdown.expandable(more = false, overflowed = false))
    }
}
