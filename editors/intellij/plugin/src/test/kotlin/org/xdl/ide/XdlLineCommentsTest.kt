package org.xdl.ide

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** The id of the plugin's Comment with Line Comment action in `plugin.xml`. */
private const val ACTION_ID = "org.xdl.ide.CommentByLineComment"

/**
 * Comment with Line Comment in the editor of an `.xdl` or `.xdls` file, in a headless IDE. The tests check that the
 * IDE registers and runs the plugin's action, which [LineCommentsTest] does not run.
 */
class XdlLineCommentsTest : BasePlatformTestCase() {

    private fun shown(): String {
        val text = myFixture.editor.document.text
        val caret = myFixture.editor.caretModel.offset
        return text.substring(0, caret) + "<caret>" + text.substring(caret)
    }

    fun testTheActionCommentsTheLineAndMovesTheCaretDown() {
        myFixture.configureByText("build.gradle.xdl", "app {\n  na<caret>me \"x\"\n  version 1\n}")
        myFixture.performEditorAction(ACTION_ID)
        assertEquals("app {\n  // name \"x\"\n  versi<caret>on 1\n}", shown())
    }

    fun testTheActionUncommentsSelectedLinesAndKeepsThemSelected() {
        myFixture.configureByText("app.xdls", "<selection>// record R {\n//   a: Int\n// }</selection>")
        myFixture.performEditorAction(ACTION_ID)
        assertEquals("record R {\n  a: Int\n}", myFixture.editor.document.text)
        assertEquals("record R {\n  a: Int\n}", myFixture.editor.selectionModel.selectedText)
    }

    fun testTheActionCommentsADocCommentOut() {
        myFixture.configureByText("app.xdls", "/// Do<caret>c\nrecord R {}")
        myFixture.performEditorAction(ACTION_ID)
        assertEquals("// /// Doc\nrecord R {}", myFixture.editor.document.text)
    }

    fun testTheActionTakesThePlatformsShortcut() {
        val keymap = KeymapManager.getInstance().activeKeymap
        val own = keymap.getShortcuts(ACTION_ID).toList()
        assertTrue(own.isNotEmpty())
        assertEquals(keymap.getShortcuts(IdeActions.ACTION_COMMENT_LINE).toList(), own)
    }

    fun testTheActionIsOffInOtherFiles() {
        myFixture.configureByText("notes.txt", "na<caret>me")
        val action = ActionManager.getInstance().getAction(ACTION_ID)
        val presentation = myFixture.testAction(action)
        assertFalse(presentation.isEnabled)
        assertEquals("name", myFixture.editor.document.text)
    }
}
