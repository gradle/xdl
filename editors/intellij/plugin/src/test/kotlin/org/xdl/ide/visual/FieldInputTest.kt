package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Test
import xdl.editor.model.Control

/** The input kind of a field by its control, and the characters that a field of each kind keeps ([FieldInput]). */
class FieldInputTest {

    @Test
    fun `an integral field keeps digits only`() {
        assertEquals("1234", FieldInput.filtered(FieldInputKind.INTEGRAL, "12a3.4"))
        assertEquals("", FieldInput.filtered(FieldInputKind.INTEGRAL, "-"))
    }

    @Test
    fun `a decimal field keeps digits and the first point`() {
        assertEquals("1.5", FieldInput.filtered(FieldInputKind.DECIMAL, "1.5"))
        assertEquals("1.53", FieldInput.filtered(FieldInputKind.DECIMAL, "1.5.3"))
        assertEquals("15", FieldInput.filtered(FieldInputKind.DECIMAL, "1e5"))
    }

    @Test
    fun `a symbol field keeps the symbol's characters, the colon not among them`() {
        assertEquals("reject-all.v2_x", FieldInput.filtered(FieldInputKind.SYMBOL, ":reject-all.v2_x"))
        assertEquals("ab", FieldInput.filtered(FieldInputKind.SYMBOL, "a b!"))
    }

    @Test
    fun `a string field takes anything`() {
        assertEquals("a b!:", FieldInput.filtered(FieldInputKind.FREE, "a b!:"))
    }

    @Test
    fun `the kind follows the control, or a union's scalar branch`() {
        assertEquals(FieldInputKind.INTEGRAL, FieldInput.kindOf(Control.Number(integral = true)))
        assertEquals(FieldInputKind.DECIMAL, FieldInput.kindOf(Control.Number(integral = false)))
        assertEquals(FieldInputKind.SYMBOL, FieldInput.kindOf(Control.Text(symbol = true)))
        assertEquals(FieldInputKind.FREE, FieldInput.kindOf(Control.Text(symbol = false)))
        assertEquals(FieldInputKind.INTEGRAL, FieldInput.kindOf(Control.Union(emptyList()), "Int"))
        assertEquals(FieldInputKind.FREE, FieldInput.kindOf(Control.Union(emptyList()), "String"))
    }
}
