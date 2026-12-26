@file:OptIn(ExperimentalFoundationApi::class, ExperimentalCoroutinesApi::class)

package com.uesteibar.zirkular.ui.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TABLE = "| a | b |\n| :-- | --: |\n| 1 | 2 |\n| 3 | 4 |"
private const val EMPTY = "|  |  |\n| --- | --- |\n|  |  |"
private const val MOST_COLUMNS = 50
private const val MOST_CELLS = 5000

private val EditorState.cells: List<EditorBlock> get() = doc.blocks.flatMap { it.table?.cells.orEmpty() }

/** An editor on [md] with the caret at the end of the first cell or block that says [word], or in the first cell. */
private fun TestScope.editing(md: String, word: String? = null): EditorState {
    val editor = EditorState(md, this)
    val at = if (word == null) editor.cells.first() else (editor.cells + editor.doc.blocks).first { it.text == word }
    editor.moveTo(at)
    return editor
}

private fun EditorState.moveTo(block: EditorBlock) {
    field(block)
    focusedId?.let { focusChanged(it, false) }
    focusChanged(block.id, true)
}

/** What the screen does with a focus request: the field asked for takes the caret. */
private fun EditorState.settle(): EditorState {
    val request = focusRequest ?: return this
    val block = doc.typed(request.blockId)!!
    moveTo(block)
    field(block).edit { selection = TextRange(LEAD.length + request.caret) }
    clearFocusRequest(request)
    return this
}

/** Puts [text] where the caret is, as a keyboard or a paste does. */
private fun EditorState.put(text: String) {
    val block = doc.typed(focusedId!!)!!
    field(block).edit {
        val at = selection
        replace(at.min, at.max, text)
        selection = TextRange(at.min + text.length)
        with(BlockInput(block.id, block.kind, this@put)) { transformInput() }
    }
    fieldChanged(block.id)
}

private fun EditorState.type(text: String) = text.forEach { put(it.toString()) }

/** The row and column of the caret, and what is before it in its cell. */
private fun EditorState.caret(): Triple<Int, Int, String>? {
    val id = settle().focusedId ?: return null
    val at = doc.cellAt(id) ?: return null
    val field = field(doc.typed(id)!!)
    return Triple(at.row, at.column, field.text.substring(LEAD.length, field.selection.end))
}

private fun TestScope.enter(editor: EditorState) {
    editor.requestEnter(editor.focusedId!!, 0)
    runCurrent()
}

private fun TestScope.backspace(editor: EditorState) {
    editor.requestBackspace(editor.focusedId!!)
    runCurrent()
}

/** Writing in a table: the caret, the four actions, and what a cell takes. The web's `tableEditing.test.ts`. */
class EditorTableEditingTest {
    @Test
    fun `the next cell and the cell below take the caret at the end of their words, and nothing changes`() = runTest {
        val across = editing(TABLE, "a")
        across.nextCell()
        assertEquals(Triple(0, 1, "b"), across.caret())
        across.nextCell()
        assertEquals(Triple(1, 0, "1"), across.caret())
        val down = editing(TABLE, "b")
        enter(down)
        assertEquals(Triple(1, 1, "2"), down.caret())
        assertEquals(listOf(TABLE, TABLE), listOf(across.markdown, down.markdown))
    }

    @Test
    fun `the next cell after the last one and the cell below the last row are in a new row`() = runTest {
        val across = editing(TABLE, "4")
        across.nextCell()
        assertEquals(Triple(3, 0, ""), across.caret())
        val down = editing(TABLE, "4")
        enter(down)
        assertEquals(Triple(3, 1, ""), down.caret())
        assertEquals(List(2) { "$TABLE\n|  |  |" }, listOf(across.markdown, down.markdown))
    }

    @Test
    fun `the cell before takes the caret, and the first cell keeps it`() = runTest {
        val editor = editing(TABLE, "1")
        editor.previousCell()
        assertEquals(Triple(0, 1, "b"), editor.caret())
        editor.previousCell()
        editor.settle().previousCell()
        assertEquals(Triple(0, 0, "a"), editor.caret())
    }

    @Test
    fun `leaving a table goes to the text after it`() = runTest {
        val editor = editing("$TABLE\n\nafter", "1")
        editor.leaveTable()
        editor.settle().put(">")
        assertEquals("$TABLE\n\n>after", editor.markdown)
    }

    @Test
    fun `leaving a table with no text after it makes a place to write, which saves nothing until something is written`() = runTest {
        for (md in listOf(TABLE, "$TABLE\n\n$TABLE", "$TABLE\n\n---")) {
            val editor = editing(md, "1")
            editor.leaveTable()
            assertEquals(md, editor.settle().markdown)
            editor.put("x")
            assertEquals(md.replaceFirst(TABLE, "$TABLE\n\nx"), editor.markdown)
        }
    }

    @Test
    fun `each action changes the table and keeps the caret near`() = runTest {
        listOf(
            Case(TableAction.AddRow, "1", "| a | b |\n| :-- | --: |\n| 1 | 2 |\n|  |  |\n| 3 | 4 |", Triple(2, 0, "")),
            Case(TableAction.AddRow, "b", "| a | b |\n| :-- | --: |\n|  |  |\n| 1 | 2 |\n| 3 | 4 |", Triple(1, 1, "")),
            Case(TableAction.AddColumn, "1", "| a |  | b |\n| :-- | --- | --: |\n| 1 |  | 2 |\n| 3 |  | 4 |", Triple(1, 1, "")),
            Case(TableAction.DeleteRow, "2", "| a | b |\n| :-- | --: |\n| 3 | 4 |", Triple(1, 1, "4")),
            Case(TableAction.DeleteRow, "3", "| a | b |\n| :-- | --: |\n| 1 | 2 |", Triple(1, 0, "1")),
            Case(TableAction.DeleteColumn, "1", "| b |\n| --: |\n| 2 |\n| 4 |", Triple(1, 0, "2")),
            Case(TableAction.DeleteColumn, "4", "| a |\n| :-- |\n| 1 |\n| 3 |", Triple(2, 0, "3")),
        ).forEach { (action, from, saved, caret) ->
            val editor = editing(TABLE, from)
            assertTrue("$action", editor.can(action))
            editor.act(action)
            assertEquals("$action from $from", saved, editor.markdown)
            assertEquals("$action from $from", caret, editor.caret())
        }
    }

    @Test
    fun `a new or a deleted row leaves the spelling and the line ends of the others`() = runTest {
        for (end in listOf("\n", "\r\n")) {
            val md = listOf("a|b", "-|-", "1|2", "3|4").joinToString(end)
            fun saved(action: TableAction, from: String) = editing(md, from).also { it.act(action) }.markdown
            assertEquals(listOf("a|b", "-|-", "1|2", "|  |  |", "3|4").joinToString(end), saved(TableAction.AddRow, "1"))
            assertEquals("$md$end|  |  |", saved(TableAction.AddRow, "3"))
            assertEquals(listOf("a|b", "-|-", "3|4").joinToString(end), saved(TableAction.DeleteRow, "1"))
            assertEquals(listOf("a|b", "-|-", "1|2").joinToString(end), saved(TableAction.DeleteRow, "3"))
        }
    }

    @Test
    fun `an action that would lose the header or go over the limits is not there`() = runTest {
        val cells = "\n| x |".repeat(MOST_CELLS - 1)
        listOf(
            Triple(TableAction.DeleteRow, TABLE, "a"),
            Triple(TableAction.DeleteColumn, "| a |\n| - |\n| 1 |", "a"),
            Triple(TableAction.AddColumn, "|${" h |".repeat(MOST_COLUMNS)}\n|${" - |".repeat(MOST_COLUMNS)}", "h"),
            Triple(TableAction.AddRow, "| h |\n| - |$cells", "h"),
            Triple(TableAction.AddColumn, "| h |\n| - |$cells", "h"),
            Triple(TableAction.AddRow, "| h |\n| - |\n\n| o |\n| - |${cells.removeSuffix("\n| x |")}", "h"),
            Triple(TableAction.AddRow, "text", "text"),
        ).forEach { (action, md, from) ->
            val editor = editing(md, from)
            assertFalse("$action", editor.can(action))
            assertNull("$action", editor.act(action))
            assertEquals("$action", md, editor.markdown)
        }
    }

    @Test
    fun `undo puts a deleted row or column back as it was written`() = runTest {
        val md = "a|b\n-|-\n1|2\n3|4"
        for (action in listOf(TableAction.DeleteRow, TableAction.DeleteColumn)) {
            val editor = editing(md, "1")
            val undo = editor.act(action)!!
            editor.settle()
            undo()
            assertEquals(md, editor.markdown)
            assertEquals(Triple(1, 0, "1"), editor.caret())
        }
    }

    @Test
    fun `undo keeps what was written since the row or the column went`() = runTest {
        val row = editing(TABLE, "1")
        val undoRow = row.act(TableAction.DeleteRow)!!
        row.settle().put("!")
        row.act(TableAction.AddColumn)
        row.settle().put("new")
        undoRow()
        assertEquals("| a |  | b |\n| :-- | --- | --: |\n| 1 |  | 2 |\n| 3! | new | 4 |", row.markdown)

        val column = editing(TABLE, "2")
        val undoColumn = column.act(TableAction.DeleteColumn)!!
        column.settle().put("!")
        column.act(TableAction.AddRow)
        column.settle().put("new")
        undoColumn()
        assertEquals("| a | b |\n| :-- | --: |\n| 1! | 2 |\n| new |  |\n| 3 | 4 |", column.markdown)
    }

    @Test
    fun `undo after the writer has left the text gives the row back and takes no focus`() = runTest {
        val editor = editing(TABLE, "1")
        val undo = editor.act(TableAction.DeleteRow)!!
        editor.settle().focusChanged(editor.focusedId!!, false)
        undo()
        assertEquals(TABLE, editor.markdown)
        assertNull(editor.focusRequest)
    }

    @Test
    fun `undo does nothing once the table is gone`() = runTest {
        val editor = editing(TABLE, "1")
        val undo = editor.act(TableAction.DeleteRow)!!
        editor.load("")
        undo()
        assertEquals("", editor.markdown)
    }

    @Test
    fun `an empty row or column goes with nothing to undo`() = runTest {
        assertNull(editing(EMPTY).also { it.nextCell(); it.settle().nextCell() }.settle().act(TableAction.DeleteRow))
        assertNull(editing(EMPTY).act(TableAction.DeleteColumn))
    }

    @Test
    fun `Backspace in an empty table removes it, and in one that says something does nothing`() = runTest {
        val empty = editing("$EMPTY\n\nafter")
        backspace(empty)
        assertEquals(listOf(BlockKind.Paragraph, BlockKind.Paragraph), empty.doc.blocks.map { it.kind })
        empty.settle().put("x")
        assertEquals("x\n\nafter", empty.markdown)
        val full = editing(TABLE, "3")
        backspace(full)
        assertEquals(TABLE, full.markdown)
        assertEquals(Triple(2, 0, "3"), full.caret())
    }

    @Test
    fun `Backspace at the start of the text after a table joins nothing to it`() = runTest {
        val editor = editing("$TABLE\n\nafter", "after")
        backspace(editor)
        assertEquals("$TABLE\n\nafter", editor.markdown)
    }

    @Test
    fun `what starts a block elsewhere is text in a cell`() = runTest {
        for (text in listOf("---", "***", "# x", "- x", "* x", "1. x", "> x", "```x", "``` x", "[ ] x", "**so** ZIR-12 [x](https://example.com/a)")) {
            val editor = editing(TABLE.replace("| 1 |", "|  |"), "")
            editor.type(text)
            editor.toggle(BlockKind.Heading)
            assertEquals(TABLE.replace("| 1 |", "| $text |"), editor.markdown)
        }
    }

    @Test
    fun `a cell finds people and projects, and has no block commands`() = runTest {
        val editor = editing(TABLE.replace("| 1 |", "|  |"), "")
        editor.put("/")
        assertNull(editor.trigger)
        editor.put(" ")
        editor.typeAt()
        editor.settle().fieldChanged(editor.focusedId!!)
        assertEquals(TriggerKind.Mention, editor.trigger?.trigger?.kind)
        editor.mention("@{m_1}")
        assertEquals(TABLE.replace("| 1 |", "| / @{m_1} |"), editor.markdown)
    }

    @Test
    fun `a marker goes around the selected words of a cell`() = runTest {
        val editor = editing(TABLE, "1")
        editor.field(editor.doc.typed(editor.focusedId!!)!!).edit { selection = TextRange(LEAD.length, length) }
        editor.mark("**")
        assertEquals(TABLE.replace("| 1 |", "| **1** |"), editor.markdown)
    }

    @Test
    fun `text pasted into a cell stays on its line`() = runTest {
        listOf(
            "one\r\ntwo | three\n\n  four\n" to "1one two \\| three four",
            "so **bold**\n@{m_1}" to "1so **bold** @{m_1}",
            "| x | y |\n| - | - |" to "1\\| x \\| y \\| \\| - \\| - \\|",
        ).forEach { (pasted, cell) ->
            val editor = editing(TABLE, "1")
            editor.put(pasted)
            assertEquals(TABLE.replace("| 1 |", "| $cell |"), editor.markdown)
            assertEquals(1, editor.caret()?.row())
        }
    }

    @Test
    fun `blank lines pasted over the selected words of a cell leave the words`() = runTest {
        val editor = editing(TABLE, "1")
        editor.field(editor.doc.typed(editor.focusedId!!)!!).edit { selection = TextRange(LEAD.length, length) }
        editor.put(" \n")
        assertEquals(TABLE, editor.markdown)
    }

    @Test
    fun `text that arrives while a cell has the caret leaves the caret in that cell`() = runTest {
        val editor = editing("One\n\n$TABLE", "4")
        editor.load("One\n\n${TABLE.replace("4", "four")}\n| 5 | 6 |")
        assertEquals(Triple(2, 1, "four"), editor.caret())
        editor.load("One\n\n| a |\n| - |\n| 1 |")
        assertEquals(Triple(1, 0, "1"), editor.caret())
        editor.load("One\n\nTwo")
        assertNotNull(editor.focusRequest)
        assertEquals("Two", editor.doc.typed(editor.settle().focusedId!!)?.text)
    }

    @Test
    fun `text that arrives above the table leaves the caret in its cell`() = runTest {
        val editor = editing("| x |\n| - |\n\nOne\n\n$TABLE", "4")
        editor.load("New\n\n| x |\n| - |\n\nOne\n\nTwo\n\n$TABLE")
        assertEquals(Triple(2, 1, "4"), editor.caret())
        assertEquals(4, editor.doc.cellAt(editor.settle().focusedId!!)?.block)
        editor.load("$TABLE\n\nOne\n\n$TABLE")
        assertEquals(2, editor.doc.cellAt(editor.settle().focusedId!!)?.block)
    }

    @Test
    fun `text put before a table that is being written leaves the caret in its cell`() = runTest {
        val editor = editing(TABLE, "3")
        editor.put("!")
        editor.loadBefore("First\n\n${editor.markdown}")
        assertEquals(Triple(2, 0, "3!"), editor.caret())
    }

    @Test
    fun `letters typed right before the caret leaves a cell are kept`() = runTest {
        val leaving = listOf<Pair<String, (EditorState) -> Unit>>(
            "next" to { it.nextCell() },
            "enter" to { enter(it) },
            "leave" to { it.leaveTable() },
            "blur" to { it.focusChanged(it.focusedId!!, false) },
            "act" to { it.act(TableAction.AddColumn) },
        )
        for ((name, leave) in leaving) {
            val editor = editing(TABLE, "1")
            // The screen has not told the state of this change yet.
            editor.field(editor.doc.typed(editor.focusedId!!)!!).edit { append("0") }
            leave(editor)
            assertTrue(name, "| 10 |" in editor.markdown)
        }
    }

    @Test
    fun `a picker gives the caret back to the cell it was in`() = runTest {
        val editor = editing(TABLE, "4")
        val saved = editor.captureCaret()!!
        editor.focusChanged(editor.focusedId!!, false)
        editor.restoreCaret(saved)
        assertEquals(Triple(2, 1, "4"), editor.caret())
    }

    @Test
    fun `there is a place to write after a table that ends the text`() = runTest {
        val editor = editing(TABLE)
        editor.focusEnd()
        editor.settle().put("x")
        assertEquals("$TABLE\n\nx", editor.markdown)
    }

    private data class Case(val action: TableAction, val from: String, val saved: String, val caret: Triple<Int, Int, String>)

    private fun Triple<Int, Int, String>.row() = first
}
