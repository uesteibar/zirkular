@file:OptIn(ExperimentalFoundationApi::class, ExperimentalCoroutinesApi::class)

package com.uesteibar.zirkular.ui.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The field of the block or cell that says [text]. */
private fun EditorState.fieldOf(text: String): TextFieldState =
    field((doc.blocks.flatMap { it.table?.cells ?: listOf(it) }).first { it.text == text })

/** Puts the caret at the end of the block or cell that says [text]. */
private fun EditorState.caretIn(text: String): EditorState {
    val block = (doc.blocks.flatMap { it.table?.cells ?: listOf(it) }).first { it.text == text }
    field(block).edit { selection = TextRange(length) }
    focusedId?.let { focusChanged(it, false) }
    focusChanged(block.id, true)
    return this
}

/** Types [text] at the caret, as a keyboard does, and lets the editor answer it. */
private fun TestScope.type(editor: EditorState, text: String) {
    val block = editor.doc.typed(editor.focusedId!!)!!
    editor.field(block).edit {
        val at = selection
        replace(at.min, at.max, text)
        selection = TextRange(at.min + text.length)
        with(BlockInput(block.id, block.kind, editor)) { transformInput() }
    }
    editor.fieldChanged(block.id)
    runCurrent()
    editor.settle()
}

/** What the screen does with a focus request: the field asked for takes the caret. */
private fun EditorState.settle() {
    val request = focusRequest ?: return
    val next = doc.typed(request.blockId)!!
    field(next)
    focusedId?.takeIf { it != next.id }?.let { focusChanged(it, false) }
    focusChanged(next.id, true)
    field(next).edit { selection = TextRange(LEAD.length + request.caret) }
    clearFocusRequest(request)
}

private fun EditorState.ctrlZ() {
    undo()
    settle()
}

private fun EditorState.ctrlShiftZ() {
    redo()
    settle()
}

/** Ctrl+Z and Ctrl+Shift+Z in the editor: what was done in the field with the caret, and nothing else. */
class EditorUndoTest {

    @Test
    fun `what was typed in the field with the caret is undone and put back, and the text follows`() = runTest {
        val editor = EditorState("One\n\nTwo", this).caretIn("One")
        type(editor, "!")
        editor.caretIn("Two")
        type(editor, "?")

        editor.ctrlZ()
        assertEquals("One!\n\nTwo", editor.markdown)
        editor.ctrlZ()
        assertEquals("One!\n\nTwo", editor.markdown)
        editor.ctrlShiftZ()
        assertEquals("One!\n\nTwo?", editor.markdown)
    }

    @Test
    fun `after a split neither half can bring the words of before back`() = runTest {
        val editor = EditorState("Bring this along.", this).caretIn("Bring this along.")
        editor.field(editor.doc.blocks.first()).edit { selection = TextRange(LEAD.length + "Bring this ".length) }
        type(editor, "\n")
        type(editor, "x")

        editor.ctrlZ()
        editor.ctrlZ()
        assertEquals("Bring this \n\nalong.", editor.markdown)
        editor.caretIn("Bring this ").ctrlZ()
        assertEquals("Bring this \n\nalong.", editor.markdown)
        assertEquals("${LEAD}Bring this ", editor.fieldOf("Bring this ").text.toString())
    }

    @Test
    fun `a text that came from the server is not undone to the one it replaced`() = runTest {
        val editor = EditorState("Mine", this).caretIn("Mine")
        type(editor, "!")
        editor.load("Theirs")
        editor.settle()

        editor.ctrlZ()
        assertEquals("Theirs", editor.markdown)
    }

    @Test
    fun `bold put around words is undone in their field, and the text follows`() = runTest {
        val editor = EditorState("Tent", this).caretIn("Tent")
        editor.field(editor.doc.blocks.first()).edit { selection = TextRange(LEAD.length, length) }
        editor.mark("**")
        assertEquals("**Tent**", editor.markdown)

        editor.ctrlZ()
        assertEquals("Tent", editor.markdown)
        editor.ctrlShiftZ()
        assertEquals("**Tent**", editor.markdown)
    }

    @Test
    fun `typing over more than one line of code is undone line by line`() = runTest {
        val editor = EditorState("```\na\n```", this).caretIn("a")
        type(editor, "\n")
        type(editor, "b")

        editor.ctrlZ()
        assertEquals("```\na\n\n```", editor.markdown)
        editor.ctrlZ()
        assertEquals("```\na\n```", editor.markdown)
    }

    @Test
    fun `a line of code broken again by redo is typed on from the break`() = runTest {
        val editor = EditorState("```\nab\n```", this).caretIn("ab")
        editor.field(editor.doc.blocks.first()).edit { selection = TextRange(LEAD.length + 1) }
        type(editor, "\n")

        editor.ctrlZ()
        assertEquals("```\nab\n```", editor.markdown)
        editor.ctrlShiftZ()
        type(editor, "x")
        assertEquals("```\na\nxb\n```", editor.markdown)
    }

    @Test
    fun `a pasted table goes out and comes back, and typing undone after it comes back before the table`() = runTest {
        val editor = EditorState("Milk", this).caretIn("Milk")
        type(editor, "\n")
        type(editor, "| a |\n| --- |\n| 1 |")
        val pasted = editor.markdown

        editor.ctrlZ()
        assertEquals("Milk", editor.markdown)
        editor.ctrlShiftZ()
        assertEquals(pasted, editor.markdown)

        editor.ctrlZ()
        type(editor, "!")
        editor.ctrlZ()
        assertEquals("Milk", editor.markdown)
        editor.ctrlShiftZ()
        assertEquals("Milk\n\n!", editor.markdown)
    }
}
