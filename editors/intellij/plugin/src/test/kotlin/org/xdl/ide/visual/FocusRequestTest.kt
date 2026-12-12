package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When a focus request of [VisualState] is done, and when a move of the user's focus drops it. */
class FocusRequestTest {

    @Test
    fun `a focus request is gone once its field took the focus`() {
        val asked = VisualState(focusValueOf = "jvmArgs[3]")
        val taken = asked.focusTaken("jvmArgs[3]")
        assertNull(taken.focusValueOf)
        // The state of a later model, which carries the requests of this state over as the editor's refresh does.
        assertNull(taken.copy(model = null, loading = false).focusValueOf)
    }

    @Test
    fun `another field taking the focus leaves the request alone`() {
        val asked = VisualState(focusValueOf = "jvmArgs[3]")
        assertEquals("jvmArgs[3]", asked.focusTaken("mainClassName").focusValueOf)
    }

    @Test
    fun `a key field's request is done the same way`() {
        assertNull(VisualState(focusKeyOf = "env[\"A\"]").focusTaken("env[\"A\"]").focusKeyOf)
    }

    @Test
    fun `the user focusing another row drops a request still waiting`() {
        // See `VisualState.focusMovedTo`.
        val asked = VisualState(focusValueOf = "jvmArgs[3]")
        assertNull(asked.focusMovedTo("mainClassName").focusValueOf)
        assertNull(VisualState(focusKeyOf = "env[\"A\"]").focusMovedTo("mainClassName").focusKeyOf)
    }

    @Test
    fun `focusing the requested row itself keeps the request for its field`() {
        assertEquals("jvmArgs[3]", VisualState(focusValueOf = "jvmArgs[3]").focusMovedTo("jvmArgs[3]").focusValueOf)
    }
}
