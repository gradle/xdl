package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which edits [EditPreview] previews before they apply, and the lists that the preview shows. */
class EditPreviewTest {

    @Test
    fun `the preview lists what goes and what must be filled in, side by side`() {
        assertEquals(
            listOf(EditPreview.Section("This will be removed:", listOf("Street")), EditPreview.Section("These 2 will need values:", listOf("lat", "lon"))),
            EditPreview.sections(listOf("Street"), listOf("lat", "lon")),
        )
    }

    @Test
    fun `a list shows only when it has something`() {
        assertEquals(listOf(EditPreview.Section("This will be removed:", listOf("port"))), EditPreview.sections(listOf("port"), emptyList()))
        assertEquals(listOf(EditPreview.Section("This will need a value:", listOf("radius"))), EditPreview.sections(emptyList(), listOf("radius")))
        assertEquals(emptyList<EditPreview.Section>(), EditPreview.sections(emptyList(), emptyList()))
    }

    @Test
    fun `an edit is previewed when it removes, and not when it only adds`() {
        val plan = EditPlanClient.Plan("ab", "Switch", emptyList(), null)
        assertFalse(EditPreview.needed(plan))
        assertTrue(EditPreview.needed(plan.copy(dropped = listOf("street"))))
        // A plan that leaves a required property to fill in and removes nothing.
        assertFalse(EditPreview.needed(plan.copy(added = listOf("lat"))))
    }

    @Test
    fun `a long list is cut with a count of the rest`() {
        assertEquals(listOf("• a", "• b"), EditPreview.lines(listOf("a", "b"), max = 3))
        assertEquals(listOf("• a", "• b", "and 2 more"), EditPreview.lines(listOf("a", "b", "c", "d"), max = 3))
    }

    @Test
    fun `a removed property whose type changes says so`() {
        assertEquals(listOf("Port (incompatible type)", "Main class"),
            EditPreview.removed(listOf("port", "main"), listOf("Port", "Main class"), retyped = listOf("port")))
    }
}
