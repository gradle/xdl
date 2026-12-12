package org.xdl.ide

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which typed `:` starts a symbol literal, by [SymbolAutoPopup.startsSymbol]. Each input is the text before it. */
class SymbolAutoPopupTest {

    private fun at(textBeforeColon: String): Boolean = SymbolAutoPopup.startsSymbol(textBeforeColon, textBeforeColon.length)

    @Test
    fun `a colon after a blank, a bracket or a comma starts a symbol`() {
        assertTrue(at("  implementationClass "))
        assertTrue(at("  reactions ["))
        assertTrue(at("  reactions [:a.R,"))
        assertTrue(at("  reactions [:a.R, "))
        assertTrue(at(""))
        assertTrue(at("x\n"))
    }

    @Test
    fun `a colon after a name or a string ends a map key`() {
        assertFalse(at("  deps [groovy"))
        assertFalse(at("  deps [\"groovy\""))
        assertFalse(at("  versions [1"))
    }
}
