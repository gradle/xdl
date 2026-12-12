package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** How the edits of a plan apply to the text, and the hash of the text ([PlannedEdits]). */
class PlannedEditsTest {

    @Test
    fun `edits apply against the original offsets, whatever their order`() {
        val text = "app {\n  version 21\n}\n"
        val edits = listOf(
            PlannedEdits.Edit(16, 18, "17"),
            PlannedEdits.Edit(18, 18, "\n  debug false"),
        )
        assertEquals("app {\n  version 17\n  debug false\n}\n", PlannedEdits.applyTo(text, edits))
    }

    @Test
    fun `overlapping edits are refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            PlannedEdits.applyTo("abcdef", listOf(PlannedEdits.Edit(1, 4, "x"), PlannedEdits.Edit(3, 5, "y")))
        }
    }

    @Test
    fun `the text hash is lowercase hex SHA-256`() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", PlannedEdits.sha256("abc"))
    }
}
