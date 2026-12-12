package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xdl.editor.model.Control
import xdl.editor.model.EditorModel
import xdl.editor.model.ModelState
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.PresetChoice
import xdl.editor.model.PresetHeadKind
import xdl.editor.model.RootChoice
import xdl.editor.model.TypeInfo

/** The roots and root presets that the start page offers for an empty file ([StartPage.choices]). */
class StartPageTest {

    private val roots = listOf(RootChoice("app", "app", "Application", "A runnable `app`."), RootChoice("lib", "lib"))
    private val presets = listOf(PresetChoice("quick", displayName = "Quick app", head = "app", headKind = PresetHeadKind.ROOT))

    @Test
    fun `an empty file offers its roots, then its root presets, each with the op that starts it`() {
        val choices = StartPage.choices(EditorModel(ModelState.NO_DEFINITION, null, roots = roots, rootPresets = presets))
        assertEquals(listOf("app", "lib", "quick"), choices.map { it.codeName })
        assertEquals(listOf(false, false, true), choices.map { it.preset })
        assertEquals(EditPlanClient.Op("switchRoot", "", root = "app"), choices[0].op)
        assertEquals("A runnable `app`.", choices[0].summary)
        assertEquals(EditPlanClient.Op("applyPreset", "", preset = "quick"), choices[2].op)
    }

    @Test
    fun `a file with no definition that is not empty, or with one, offers no start`() {
        // A model with no definition and no roots, which the server gives for a file with several bodies or an
        // unknown block name.
        assertTrue(StartPage.choices(EditorModel(ModelState.NO_DEFINITION, null)).isEmpty())
        val root = Node(id = "", kind = NodeKind.ROOT, name = "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record))
        assertTrue(StartPage.choices(EditorModel(ModelState.CURRENT, root, roots = roots)).isEmpty())
        assertTrue(StartPage.choices(null).isEmpty())
    }
}
