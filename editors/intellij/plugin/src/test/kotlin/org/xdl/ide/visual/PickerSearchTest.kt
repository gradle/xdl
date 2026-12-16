package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xdl.ide.visual.PickerSearch.Divider
import org.xdl.ide.visual.PickerSearch.Item
import org.xdl.ide.visual.PickerSearch.Typed

/** The items that stay for a typed text, the item to select, and the typed text after a key ([PickerSearch]). */
class PickerSearchTest {

    private val branches = listOf(
        Item("javaLib", "Java library", codeName = "javaLib"),
        Item("app", "Application", codeName = "app", current = true),
        Item("kotlin", "Kotlin JVM", codeName = "ktx"),
    )

    /** The shown items' values, in order. */
    private fun <T> shown(entries: List<PickerSearch.Entry<T>>, query: String) = PickerSearch.filter(entries, query).items.map { it.item.value }

    /** The shown lines, a divider as `—`. */
    private fun <T> lines(entries: List<PickerSearch.Entry<T>>, query: String) =
        PickerSearch.filter(entries, query).lines.map { if (it is PickerSearch.Match<*>) it.item.value.toString() else "—" }

    /** The value of the item that [PickerSearch.filter] selects, or null when it selects none. */
    private fun <T> selected(entries: List<PickerSearch.Entry<T>>, query: String): T? {
        val filtered = PickerSearch.filter(entries, query)
        return filtered.selected?.let { filtered.items[it].item.value }
    }

    @Test
    fun `no query shows everything and selects the current item`() {
        assertEquals(listOf("javaLib", "app", "kotlin"), shown(branches, ""))
        assertEquals("app", selected(branches, ""))
    }

    @Test
    fun `no query and no current item selects the first`() {
        assertEquals("a", selected(listOf(Item("a", "A"), Item("b", "B")), ""))
    }

    @Test
    fun `a prefix matches`() {
        assertEquals(listOf("javaLib"), shown(branches, "jav"))
    }

    @Test
    fun `word starts match`() {
        assertEquals(listOf("javaLib"), shown(branches, "lib"))
        assertEquals(listOf("kotlin"), shown(branches, "jvm"))
    }

    @Test
    fun `camel humps over words match`() {
        assertEquals(listOf("javaLib"), shown(branches, "jl"))
        assertEquals(listOf("kotlin"), shown(branches, "kj"))
    }

    @Test
    fun `case does not matter`() {
        assertEquals(listOf("javaLib"), shown(branches, "JL"))
        assertEquals(listOf("app"), shown(branches, "APPL"))
    }

    @Test
    fun `the matched characters are given as ranges in the shown text`() {
        val match = PickerSearch.filter(branches, "jl").items.single()
        assertEquals(listOf(0..0, 5..5), match.ranges)
    }

    @Test
    fun `a code name matches when the display name does not, without a highlight`() {
        val match = PickerSearch.filter(branches, "ktx").items.single()
        assertEquals("kotlin", match.item.value)
        assertEquals(emptyList<IntRange>(), match.ranges)
    }

    @Test
    fun `an item matched by its display name is selected before one matched by its code name alone`() {
        val entries = listOf(
            Item("x", "Extra", codeName = "appExtra"),
            Item("app", "Application", codeName = "app"),
        )
        assertEquals(listOf("x", "app"), shown(entries, "app"))
        assertEquals("app", selected(entries, "app"))
    }

    @Test
    fun `a code-name-only match is selected when nothing matches by display name`() {
        assertEquals("kotlin", selected(branches, "ktx"))
    }

    @Test
    fun `a prefix match is selected before a later word match`() {
        val entries = listOf(Item("b", "Big library"), Item("l", "Library"))
        assertEquals(listOf("b", "l"), shown(entries, "lib"))
        assertEquals("l", selected(entries, "lib"))
    }

    @Test
    fun `the order is kept and the first display match is selected among equals`() {
        val entries = listOf(Item("1", "Alpha one"), Item("2", "Alpha two"))
        assertEquals(listOf("1", "2"), shown(entries, "al"))
        assertEquals("1", selected(entries, "al"))
    }

    @Test
    fun `an item with no display name is shown and matched by its code name, highlighted`() {
        val entries = listOf(Item("Int", "Int"), Item("String", "String"))
        val match = PickerSearch.filter(entries, "str").items.single()
        assertEquals("String", match.item.value)
        assertEquals(listOf(0..2), match.ranges)
    }

    @Test
    fun `symbol members match by their text`() {
        val members = listOf(":debug", ":release", ":reject-all").map { Item(it, NodeEdits.choiceText(it)) }
        assertEquals(listOf(":release", ":reject-all"), shown(members, "re"))
        assertEquals(listOf(":reject-all"), shown(members, "ra"))
    }

    @Test
    fun `a divider stays only while both of its sides keep an item`() {
        val entries = listOf(Item("app", "Application"), Divider, Item("fast", "Fast build"), Item("apk", "Apk tools"))
        assertEquals(listOf("app", "—", "fast", "apk"), lines(entries, ""))
        assertEquals(listOf("fast"), lines(entries, "fast"))
        assertEquals(listOf("app", "—", "apk"), lines(entries, "ap"))
    }

    @Test
    fun `an emptied section takes its divider with it`() {
        val entries = listOf(Item("r", "Root"), Divider, Item("e", "Extension"), Divider, Item("p", "Release preset"))
        assertEquals(listOf("r", "—", "p"), lines(entries, "r"))
    }

    @Test
    fun `detach matches by its label like any other item`() {
        val entries = listOf(Item("fast", "Fast"), Divider, Item("detach", "Detach preset"))
        assertEquals(listOf("detach"), lines(entries, "det"))
        assertEquals(listOf("fast", "—", "detach"), lines(entries, ""))
    }

    @Test
    fun `a disabled item shows and filters but is never selected`() {
        val entries = listOf(Item("lib", "Library", enabled = false), Item("libs", "Libraries"), Item("app", "Application", current = true, enabled = false))
        assertEquals(listOf("lib", "libs"), shown(entries, "lib"))
        assertEquals("libs", selected(entries, "lib"))
        // With no query, the current item is disabled, and the first enabled item is selected.
        assertEquals("libs", selected(entries, ""))
        assertNull(PickerSearch.filter(entries, "app").selected)
    }

    @Test
    fun `the selection counts only the enabled items before it`() {
        val entries = listOf(Item("a", "Alpha", enabled = false), Item("b", "Beta"), Item("c", "Gamma", current = true))
        assertEquals(1, PickerSearch.filter(entries, "").stepsTo)
    }

    @Test
    fun `no match leaves nothing to select`() {
        val filtered = PickerSearch.filter(branches, "zzz")
        assertTrue(filtered.lines.isEmpty())
        assertNull(filtered.selected)
        assertTrue(filtered.noMatch)
        assertFalse(PickerSearch.filter(branches, "").noMatch)
    }

    @Test
    fun `typing appends to the query`() {
        assertEquals("j", PickerSearch.type("", Typed.Text('j'), modified = false))
        assertEquals("jL", PickerSearch.type("j", Typed.Text('L'), modified = false))
        assertEquals("ja-", PickerSearch.type("ja", Typed.Text('-'), modified = false))
        assertEquals("a.", PickerSearch.type("a", Typed.Text('.'), modified = false))
    }

    @Test
    fun `backspace edits the query`() {
        assertEquals("j", PickerSearch.type("jl", Typed.Backspace, modified = false))
        assertEquals("", PickerSearch.type("j", Typed.Backspace, modified = false))
        // With an empty query, Backspace is not a key of the search.
        assertNull(PickerSearch.type("", Typed.Backspace, modified = false))
    }

    @Test
    fun `escape clears the query and then closes`() {
        assertEquals("", PickerSearch.type("jl", Typed.Escape, modified = false))
        // With an empty query, Escape is a key of the menu, which closes.
        assertNull(PickerSearch.type("", Typed.Escape, modified = false))
    }

    @Test
    fun `a key with ctrl, alt or meta is not the search's`() {
        assertNull(PickerSearch.type("", Typed.Text('c'), modified = true))
        assertNull(PickerSearch.type("j", Typed.Text('c'), modified = true))
        assertNull(PickerSearch.type("j", Typed.Backspace, modified = true))
    }

    @Test
    fun `a space starts nothing but goes on a query`() {
        // With an empty query, a space is a key of the menu, which picks the selected item.
        assertNull(PickerSearch.type("", Typed.Text(' '), modified = false))
        assertEquals("java ", PickerSearch.type("java", Typed.Text(' '), modified = false))
    }

    @Test
    fun `control characters are not typed`() {
        assertNull(PickerSearch.type("j", Typed.Text('\n'), modified = false))
        assertNull(PickerSearch.type("j", Typed.Text('\t'), modified = false))
    }

    @Test
    fun `a key with no character is not typed`() {
        // An arrow, Shift or a function key reports the undefined character.
        assertNull(PickerSearch.type("j", Typed.Text('\uFFFF'), modified = false))
        assertFalse(PickerSearch.opensWith('\uFFFF', modified = false))
    }

    @Test
    fun `a closed dropdown opens on a letter or digit alone`() {
        assertTrue(PickerSearch.opensWith('a', modified = false))
        assertTrue(PickerSearch.opensWith('7', modified = false))
        assertFalse(PickerSearch.opensWith('a', modified = true))
        assertFalse(PickerSearch.opensWith(' ', modified = false))
        assertFalse(PickerSearch.opensWith('-', modified = false))
        assertFalse(PickerSearch.opensWith(null, modified = false))
    }
}
