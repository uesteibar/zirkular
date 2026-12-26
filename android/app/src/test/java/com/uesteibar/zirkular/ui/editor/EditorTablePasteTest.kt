@file:OptIn(ExperimentalFoundationApi::class, ExperimentalCoroutinesApi::class)

package com.uesteibar.zirkular.ui.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.text.TextRange
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.ui.drafts.CommentBox
import com.uesteibar.zirkular.ui.drafts.DraftStore
import com.uesteibar.zirkular.ui.drafts.MapDisk
import com.uesteibar.zirkular.ui.drafts.SentDrafts
import com.uesteibar.zirkular.ui.markdown.MAX_CELLS
import com.uesteibar.zirkular.ui.markdown.MAX_COLUMNS
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TABLE = "| a | b |\n|---|--:|\n| 1 | 2 |"
private const val OPEN = '{'
private const val CLOSE = '}'
private const val CARET = '^'

/** An editor on [marked]: `^` is the caret, or `{` and `}` are around the selected words. Both are in one block. */
private fun TestScope.editing(marked: String): EditorState {
    val editor = EditorState(marked.filterNot { it in "$OPEN$CLOSE$CARET" }, this)
    val shown = EditorDoc.parse(marked).blocks
    val i = shown.indexOfFirst { b -> b.text.any { it == OPEN || it == CARET } }.coerceAtLeast(0)
    val text = shown.getOrNull(i)?.text.orEmpty()
    val from = text.indexOfFirst { it == OPEN || it == CARET }.coerceAtLeast(0)
    val to = if (OPEN in text) text.indexOf(CLOSE) - 1 else from
    val block = editor.doc.blocks[i]
    editor.field(block).edit { selection = TextRange(LEAD.length + from, LEAD.length + to) }
    editor.focusChanged(block.id, true)
    return editor
}

/** What the screen does after an edit: the block or cell asked for takes the caret. */
private fun EditorState.settle() {
    val request = focusRequest ?: return
    val block = doc.typed(request.blockId)!!
    field(block).edit { selection = TextRange(LEAD.length + request.caret) }
    focusedId?.let { focusChanged(it, false) }
    focusChanged(block.id, true)
    clearFocusRequest(request)
}

private fun TestScope.paste(editor: EditorState, text: String): EditorState {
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
    return editor
}

/** The words before the caret in its block or cell, and those after it. */
private fun EditorState.caret(): Pair<String, String> {
    val field = field(doc.typed(focusedId!!)!!)
    return field.text.substring(LEAD.length, field.selection.end) to field.text.substring(field.selection.end)
}

private fun EditorState.tables(): Int = doc.blocks.count { it.kind == BlockKind.Table }

/** A pasted Markdown table is a table at once. The web does the same with each of these. */
class EditorTablePasteTest {
    @Test
    fun `a pasted table is a table where the caret was, and the words around it stay`() = runTest {
        val inLastCell = "2" to ""
        listOf(
            Triple("", TABLE, inLastCell),
            Triple("one ^two", "one \n\n$TABLE\n\ntwo", "" to "two"),
            Triple("one^", "one\n\n$TABLE", inLastCell),
            Triple("^one", "$TABLE\n\none", "" to "one"),
            Triple("one {two} three", "one \n\n$TABLE\n\n three", "" to " three"),
            Triple("{one two}", TABLE, inLastCell),
            Triple("one\n^two", "one\n\n$TABLE\n\ntwo", "" to "two"),
            Triple("before\n\none ^two\n\nafter", "before\n\none \n\n$TABLE\n\ntwo\n\nafter", "" to "two"),
        ).forEach { (text, saved, caret) ->
            val editor = paste(editing(text), TABLE)
            assertEquals(text, saved to caret, editor.markdown to editor.caret())
        }
    }

    @Test
    fun `a heading, a list or a quote goes on after the table`() = runTest {
        mapOf(
            "## one ^two" to "## one \n\n$TABLE\n\n## two",
            "- one ^two\n- three" to "- one \n\n$TABLE\n\n- two\n- three",
            "* one^\n* two" to "* one\n\n$TABLE\n\n* two",
            "- [x] one ^two" to "- [x] one \n\n$TABLE\n\n- [ ] two",
            "> one ^two" to "> one \n\n$TABLE\n\n> two",
            "1. one ^two\n2. three" to "1. one \n\n$TABLE\n\n2. two\n2. three",
        ).forEach { (text, saved) -> assertEquals(saved, paste(editing(text), TABLE).markdown) }
    }

    @Test
    fun `what is pasted around a table comes with it`() = runTest {
        val all = "intro\n\n$TABLE\n\n- x\n- y"
        val editor = paste(editing("one ^two"), "\n$all\n")
        assertEquals("one \n\n$all\n\ntwo", editor.markdown)
        assertEquals("" to "two", editor.caret())
        assertEquals("one\n\n$TABLE\n\n---", paste(editing("one^"), "$TABLE\n\n---").markdown)
    }

    @Test
    fun `a table that is pasted with its indent is a table under a list too`() = runTest {
        for (pasted in listOf(TABLE.prependIndent("  "), "  $TABLE")) assertEquals("- one\n\n$TABLE", paste(editing("- one^"), pasted).markdown)
    }

    @Test
    fun `a table pasted into a comment is sent as one`() = runTest {
        val box = CommentBox(this, SentDrafts({ "" }, {}), DraftStore(MapDisk()).slot(ReplicaKey("https://zk.test", "ada", "acme"), "ACME-1"))
        box.editor.run { focusChanged(doc.blocks[0].id, true) }
        paste(box.editor, TABLE)
        assertEquals(1, box.editor.tables())
        assertEquals(TABLE, box.sending().text)
    }

    @Test
    fun `code that is pasted without its end does not take the words after it`() = runTest {
        assertEquals("one \n\n$TABLE\n\n```\ncode\n```\n\ntwo", paste(editing("one ^two"), "$TABLE\n\n```\ncode").markdown)
    }

    @Test
    fun `a pasted table that the readers show as text stays text, whole`() = runTest {
        fun table(columns: Int, rows: Int) = (listOf("a", "-") + List(rows - 1) { "$it" }).joinToString("\n") { cell -> List(columns) { cell }.joinToString("|", "|", "|") }
        val wide = table(MAX_COLUMNS + 1, 2)
        assertEquals("one $wide two", paste(editing("one ^ two"), wide).markdown)
        val large = table(MAX_COLUMNS, MAX_CELLS / MAX_COLUMNS)
        assertEquals(1, paste(editing("one ^"), large).tables())
        // The tables of a text share the cells, those in a list too, which are no tables of the editor's.
        for (text in listOf("$TABLE\n\none ^", "- item\n\n  | a |\n  |---|\n\none ^")) {
            val editor = editing(text)
            val before = editor.tables()
            assertEquals(text.dropLast(1) + large, paste(editor, large).markdown)
            assertEquals(before, editor.tables())
        }
    }

    @Test
    fun `a table pasted into code or into a cell is text there`() = runTest {
        assertEquals("```\nx$TABLE\n```", paste(editing("```\nx^\n```"), TABLE).markdown)
        val editor = editing("")
        paste(editor, TABLE)
        paste(editor, "| x |\n|---|")
        assertEquals("| a | b |\n|---|--:|\n| 1 | 2\\| x \\| \\|---\\| |", editor.markdown)
    }

    @Test
    fun `letters the screen has not reported yet are kept by the paste`() = runTest {
        val editor = editing("one^")
        editor.field(editor.doc.blocks[0]).edit { append("!") ; selection = TextRange(length) }
        assertEquals("one!\n\n$TABLE", paste(editor, TABLE).markdown)
    }

    @Test
    fun `undo takes a pasted table out, and redo puts it back`() = runTest {
        val saved = mutableListOf<String>()
        val editor = editing("one {two} three").apply { onChange = saved::add }
        paste(editor, TABLE)
        val pasted = editor.markdown
        assertTrue(editor.undoPaste())
        editor.settle()
        assertEquals("one two three", editor.markdown)
        assertEquals("one two" to " three", editor.caret())
        assertFalse(editor.undoPaste())
        assertTrue(editor.redoPaste())
        editor.settle()
        assertEquals("" to " three", editor.caret())
        assertFalse(editor.redoPaste())
        assertEquals(listOf(pasted, "one two three", pasted), saved)
    }

    @Test
    fun `undo leaves a pasted table once something was written after it`() = runTest {
        val editor = paste(editing("one ^two"), TABLE)
        editor.field(editor.doc.typed(editor.focusedId!!)!!).edit { append("!") }
        assertFalse(editor.undoPaste())
        assertEquals("one \n\n$TABLE\n\ntwo!", editor.markdown)
        // The letter was taken back, as the field's own undo does: the paste is next.
        editor.field(editor.doc.typed(editor.focusedId!!)!!).edit { replace(length - 1, length, "") }
        assertTrue(editor.undoPaste())
        assertEquals("one two", editor.markdown)
    }
}
