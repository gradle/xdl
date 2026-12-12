package org.xdl.ide.visual

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the field of a class reference shows its list of class suggestions, by [ClassSuggestions.wanted] and
 * [ClassSuggestions.shown].
 */
class ClassSuggestionsTest {

    @Test
    fun `typing suggests, the file's own text does not`() {
        assertTrue(ClassSuggestions.wanted("Gree", committed = "a.Old", invoked = null))
        assertFalse(ClassSuggestions.wanted("a.Old", committed = "a.Old", invoked = null))
    }

    @Test
    fun `the completion shortcut suggests for the file's own text, and an empty field`() {
        assertTrue(ClassSuggestions.wanted("a.Old", committed = "a.Old", invoked = "a.Old"))
        assertTrue(ClassSuggestions.wanted("", committed = "", invoked = ""))
        // The shortcut pressed at `a.Ol`, and the field typed back to its committed text since then.
        assertFalse(ClassSuggestions.wanted("a.Old", committed = "a.Old", invoked = "a.Ol"))
    }

    @Test
    fun `escape closes the list at its text, and the shortcut there opens it again`() {
        assertFalse(ClassSuggestions.shown("Gree", committed = "a.Old", invoked = null, dismissed = "Gree"))
        assertTrue(ClassSuggestions.shown("Greet", committed = "a.Old", invoked = null, dismissed = "Gree"))
        // The shortcut pressed at `Gree` after an Escape there. `complete` in `NodeEditor.kt` then clears the
        // dismissal.
        assertTrue(ClassSuggestions.shown("Gree", committed = "a.Old", invoked = "Gree", dismissed = null))
    }
}
