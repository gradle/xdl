package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import xdl.editor.presentation.FieldPhase

/** The drafts of [FieldStore] as their nodes move, are written or leave the model. */
class FieldStoreTest {

    @Test
    fun `an element added before a typed one moves its draft, and the old id starts afresh`() {
        val store = FieldStore()
        val typed = store.record("jvmArgs[3]", "")
        typed.text.edit { replace(0, length, "test1") }
        typed.phase = FieldPhase.TYPING
        // An element added after row 2 is the new `jvmArgs[3]`.
        store.follow(EditPlanClient.Op("addElement", "jvmArgs", index = 2), "jvmArgs[3]")
        assertSame(typed, store.find("jvmArgs[4]"))
        assertNull(store.find("jvmArgs[3]"))
        val fresh = store.record("jvmArgs[3]", "")
        assertNotSame(typed, fresh)
        assertEquals("", fresh.text.text.toString())
        assertEquals("test1", store.record("jvmArgs[4]", "").text.text.toString())
    }

    @Test
    fun `a new item's value draft becomes the written node's and is accepted`() {
        val store = FieldStore()
        val draft = store.record("env#new#value", "")
        draft.phase = FieldPhase.SENT
        store.follow(EditPlanClient.Op("addEntry", "env", key = "\"A\""), "env[\"A\"]")
        store.accepted("env[\"A\"]")
        assertSame(draft, store.find("env[\"A\"]"))
        assertEquals(FieldPhase.IDLE, draft.phase)
        assertNull(store.find("env#new#value"))
    }

    @Test
    fun `pruning drops idle drafts of nodes gone from the model and keeps the user's`() {
        val store = FieldStore()
        store.record("gone", "x")
        store.record("kept", "y").phase = FieldPhase.REFUSED
        store.record("live", "z")
        store.prune { it == "live" }
        assertNull(store.find("gone"))
        assertEquals(FieldPhase.REFUSED, store.find("kept")!!.phase)
        assertEquals("z", store.find("live")!!.text.text.toString())
    }
}
