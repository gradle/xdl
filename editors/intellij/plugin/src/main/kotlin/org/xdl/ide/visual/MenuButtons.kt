package org.xdl.ide.visual

import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember

/**
 * The hover and press of a button that opens a menu, ended as the menu closes. The menu is a popup over the button,
 * which takes the pointer's exit and release from it. Without this class, the button looks hovered or pressed after
 * the menu closes, until the pointer passes over it again.
 */
internal class MenuButtonInteractions {
    val source = MutableInteractionSource()
    private val open = mutableListOf<Interaction>()

    /** Keeps the interactions of the button that have started and not ended, until its coroutine is cancelled. */
    suspend fun track() {
        source.interactions.collect { interaction ->
            when (interaction) {
                is HoverInteraction.Enter, is PressInteraction.Press -> open += interaction
                is HoverInteraction.Exit -> open -= interaction.enter
                is PressInteraction.Release -> open -= interaction.press
                is PressInteraction.Cancel -> open -= interaction.press
            }
        }
    }

    /** Ends the interactions that the menu's popup left open, since the pointer is no longer on the button. */
    fun reset() {
        val left = open.toList()
        open.clear()
        left.forEach { interaction ->
            when (interaction) {
                is HoverInteraction.Enter -> source.tryEmit(HoverInteraction.Exit(interaction))
                is PressInteraction.Press -> source.tryEmit(PressInteraction.Cancel(interaction))
            }
        }
    }
}

/** The interaction source for a button opening a menu that is shown while [menuOpen]; see [MenuButtonInteractions]. */
@Composable
internal fun rememberMenuButtonSource(menuOpen: Boolean): MutableInteractionSource {
    val interactions = remember { MenuButtonInteractions() }
    LaunchedEffect(interactions) { interactions.track() }
    LaunchedEffect(menuOpen) { if (!menuOpen) interactions.reset() }
    return interactions.source
}
