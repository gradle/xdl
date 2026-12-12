package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Test
import xdl.editor.presentation.FieldKeys

/** [FieldKeys.translate] over an [EditPlanClient.Op], the overload in `FieldKeys.kt` of this package. */
class FieldKeysTest {

    @Test
    fun `a new preset's name draft carries on in the written rule's key field`() {
        val preset = EditPlanClient.Op("addPreset", "presets", key = "java17")
        assertEquals("presets[\"java17\"]#key", FieldKeys.translate(preset, "presets[\"java17\"]", "presets#new#key"))
    }

    @Test
    fun `an operation of a kind that the shared model does not name changes no key`() {
        val unknown = EditPlanClient.Op("noSuchOp", "deps[0]")
        assertEquals("deps[1]", FieldKeys.translate(unknown, "deps[0]", "deps[1]"))
    }
}
