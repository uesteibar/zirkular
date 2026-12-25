package com.uesteibar.zirkular.ui.editor

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorStateTest {

    @Test
    fun `text that arrives while the field has the caret is shown with the caret still in it`() = runTest {
        val editor = EditorState("One\n\nTwo\n\nThree", this)
        val second = editor.doc.blocks[1].id
        editor.focusChanged(second, true)
        editor.load("Theirs")
        assertEquals("Theirs", editor.markdown)
        assertEquals(editor.doc.blocks.single().id, editor.focusedId)
        assertNotNull(editor.focusRequest)
        assertEquals(editor.focusedId, editor.focusRequest!!.blockId)
    }

    @Test
    fun `the caret leaving that field is still heard`() = runTest {
        val editor = EditorState("One", this)
        var left = false
        editor.onBlur = { left = true }
        editor.focusChanged(editor.doc.blocks.first().id, true)
        editor.load("Theirs, longer\n\n---")
        editor.focusChanged(editor.focusedId!!, false)
        assertEquals(true, left)
        assertEquals(false, editor.isFocused)
    }
}
