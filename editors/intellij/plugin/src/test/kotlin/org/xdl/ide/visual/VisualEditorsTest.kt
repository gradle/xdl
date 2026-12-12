package org.xdl.ide.visual

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The open Visual editors that an `xdl/editorModelChanged` notification reaches ([VisualEditors.sameDocument]). */
class VisualEditorsTest {

    @Test
    fun theSameUriNamesTheSameDocument() {
        assertTrue(VisualEditors.sameDocument("file:///ws/app.gradle.xdl", "file:///ws/app.gradle.xdl"))
        assertTrue(VisualEditors.sameDocument("untitled:Untitled-1", "untitled:Untitled-1"))
    }

    @Test
    fun twoSpellingsOfOneFileNameTheSameDocument() {
        assertTrue(VisualEditors.sameDocument("file:/ws/app.gradle.xdl", "file:///ws/app.gradle.xdl"))
        assertTrue(VisualEditors.sameDocument("file:///ws/my%20app.xdl", "file:/ws/my%20app.xdl"))
        assertTrue(VisualEditors.sameDocument("file:///ws/./app.xdl", "file:///ws/app.xdl"))
    }

    @Test
    fun otherDocumentsAreNotReached() {
        assertFalse(VisualEditors.sameDocument("file:///ws/app.gradle.xdl", "file:///ws/other.gradle.xdl"))
        assertFalse(VisualEditors.sameDocument("file:///ws/app.xdl", "untitled:app.xdl"))
        assertFalse(VisualEditors.sameDocument("untitled:a", "untitled:b"))
        assertFalse(VisualEditors.sameDocument("not a uri", "file:///ws/app.xdl"))
    }
}
