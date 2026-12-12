package org.xdl.ide.visual

import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The end of a menu button's hover and press when its menu closes ([MenuButtonInteractions]). */
class MenuButtonInteractionsTest {

    @Test
    fun `closing the menu ends the hover and the press its popup left open`() = runBlocking {
        val button = MenuButtonInteractions()
        val seen = mutableListOf<Interaction>()
        val tracking = launch(Dispatchers.Unconfined) { button.track() }
        val watching = launch(Dispatchers.Unconfined) { button.source.interactions.collect { seen += it } }

        val hover = HoverInteraction.Enter()
        val press = PressInteraction.Press(Offset.Zero)
        button.source.emit(hover)
        button.source.emit(press)
        // No exit and no release reach the button while the popup of its menu is open. Then the menu closes.
        button.reset()

        assertTrue(seen.any { it is HoverInteraction.Exit && it.enter === hover })
        assertTrue(seen.any { it is PressInteraction.Cancel && it.press === press })
        tracking.cancel()
        watching.cancel()
    }

    @Test
    fun `what already ended is not ended again`() = runBlocking {
        val button = MenuButtonInteractions()
        val seen = mutableListOf<Interaction>()
        val tracking = launch(Dispatchers.Unconfined) { button.track() }
        val watching = launch(Dispatchers.Unconfined) { button.source.interactions.collect { seen += it } }

        val hover = HoverInteraction.Enter()
        button.source.emit(hover)
        button.source.emit(HoverInteraction.Exit(hover))
        button.reset()

        assertEquals(1, seen.count { it is HoverInteraction.Exit })
        tracking.cancel()
        watching.cancel()
    }
}
