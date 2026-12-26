package com.uesteibar.zirkular.ui.editor

import com.uesteibar.zirkular.ui.markdown.Align
import com.uesteibar.zirkular.ui.markdown.Block
import com.uesteibar.zirkular.ui.markdown.parseInline
import com.uesteibar.zirkular.ui.markdown.parseMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TABLE = "| Plan | Price |\n|:--|--:|\n| Free | 0 |\n| Team | 12 |"
private const val MOST_COLUMNS = 50
private const val MOST_CELLS = 5000

/** Spellings of a table the editor would not choose. */
private val ODD = mapOf(
    "odd spacing" to "|Plan|   Price|\n|---|   ---|\n|  Free|0 |",
    "no edge pipes" to "Plan | Price\n--- | ---\nFree | 0",
    "alignment colons" to "| a | b | c | d |\n|:-|-:|:-:|-|\n| 1 | 2 | 3 | 4 |",
    "a row with more cells than the header" to "| a | b |\n| - | - |\n| 1 | 2 | 3 |\n| 4 | 5 |",
    "a row with fewer cells than the header" to "| a | b |\n| - | - |\n| 1 |\n2 |",
    "an escaped pipe" to "| a | b |\n| - | - |\n| x \\| y | `p \\| q` |",
    "code with a pipe" to "| a | b |\n| - | - |\n| `x | y` | 2 |",
    "empty cells" to "| a | |\n| - | - |\n|| 2 |\n|  |  |",
    "CRLF line ends" to "| a | b |\r\n| - | - |\r\n| 1 | 2 |\r\n\r\nafter",
    "an indent" to "  | a | b |\n  | - | - |\n  | 1 | 2 |",
    "one column" to "| a |\n| - |\n| 1 |",
    "a header alone" to "| a | b |\n| - | - |",
    "a line of a list item right above it" to "- one\n\n    | a | b |\n-|-\n:-- | --:\n1 | 2",
    "a row that starts like a list no reader knows" to "a | b\n- | -\n+ 1 | 2",
    "a table under a line of text" to "Prices:\n| a | b |\n| - | - |\n| 1 | 2 |\nafter",
    "a table at the start and one at the end" to "| a | b |\n| - | - |\n\nmid\n\n\n| c | d |\n| - | - |\n| 1 | 2 |",
    "two tables in a row" to "| a | b |\n| - | - |\n| 1 | 2 |\n\n| c | d |\n| - | - |\n| 3 | 4 |",
    "a table after a list" to "* one\n* two\n| a | b |\n| - | - |\n| 1 | 2 |",
    "formatting, links and mentions in cells" to
        "| **a** | *b* |\n| - | - |\n| @{m_1} ZIR-12 | [x](https://example.com/a) https://example.com/b |",
)

private fun sized(columns: Int, rows: Int) =
    (listOf("|${" h |".repeat(columns)}", "|${" - |".repeat(columns)}") + List(rows) { "|${" x |".repeat(columns)}" }).joinToString("\n")

private fun EditorDoc.tables(): List<EditorTable> = blocks.mapNotNull { it.table }

/** The words of every cell, row by row, of each table. */
private fun tables(md: String): List<List<List<String>>> =
    EditorDoc.parse(md).tables().map { t -> t.rows.map { row -> row.cells.map { it.text } } }

private fun kinds(md: String) = EditorDoc.parse(md).blocks.map { it.kind }

/** [md] once the first text or cell that holds [word] says [text] in its place. */
private fun edited(md: String, word: String, text: String): String {
    val doc = EditorDoc.parse(md)
    val at = doc.blocks.flatMap { it.table?.cells ?: listOf(it) }.first { word in it.text }
    return doc.withText(at.id, at.text.replaceFirst(word, text)).toMarkdown()
}

/** The document with no line of any table as it was read. */
private fun EditorDoc.respelled() = copy(
    blocks = blocks.map { b ->
        b.table?.let { t -> b.copy(source = null, table = t.copy(rows = t.rows.map { it.copy(source = null) }, delimiter = null)) } ?: b
    },
)

/** A stored table in the editor's document: what is one, and what of it an edit rewrites. The web's `tables.test.ts`. */
class EditorTableTest {
    @Test
    fun `a stored table is a table, header first, with the alignment of each column`() {
        assertEquals(listOf(listOf(listOf("Plan", "Price"), listOf("Free", "0"), listOf("Team", "12"))), tables(TABLE))
        assertEquals(listOf(Align.Left, Align.Right), EditorDoc.parse(TABLE).tables().single().align)
    }

    @Test
    fun `an untouched table is saved byte for byte, whatever its spelling`() {
        ODD.forEach { (what, md) ->
            assertTrue(what, tables(md).isNotEmpty())
            assertEquals(what, md, EditorDoc.parse(md).toMarkdown())
            val around = EditorDoc.parse("first\n\n$md\n\nlast")
            val saved = around.withText(around.blocks.first().id, "First").withText(around.blocks.last().id, "last!").toMarkdown()
            assertEquals(what, "First\n\n$md\n\nlast!", saved)
        }
    }

    @Test
    fun `a table has the cells the reader draws, also once every line of it is written again`() {
        ODD.forEach { (what, md) ->
            val drawn = parseMarkdown(md).filterIsInstance<Block.Table>()
            assertEquals(what, drawn.map { listOf(it.head) + it.rows }, tables(md).map { t -> t.map { row -> row.map { parseInline(it) } } })
            assertEquals(what, parseMarkdown(md), parseMarkdown(EditorDoc.parse(md).respelled().toMarkdown()))
        }
    }

    @Test
    fun `an edit in a cell changes only its line`() {
        listOf(
            listOf("|Plan|   Price|\n|---|:-:|\n|  Free|0 |\n|Team |  12|", "Free", "Solo", "|Plan|   Price|\n|---|:-:|\n| Solo | 0 |\n|Team |  12|"),
            listOf("|Plan|   Price|\n|---|:-:|\n|  Free|0 |", "Plan", "Tier", "| Tier | Price |\n|---|:-:|\n|  Free|0 |"),
            listOf("a | b\n- | -\n1 | 2\n3 | 4", "1", "9", "a | b\n- | -\n| 9 | 2 |\n3 | 4"),
            listOf("a | b\n- | -\n+ 1 | 2\n3 | 4", "2", "9", "a | b\n- | -\n| + 1 | 9 |\n3 | 4"),
            listOf("|a|b|\n|-|-|\n|1|2|3|\n|4|5|", "3", "9", "|a|b|\n|-|-|\n| 1 | 2 | 9 |\n|4|5|"),
            listOf("|a|b|\r\n|-|-|\r\n|1|2|\r\n|3|4|", "1", "9", "|a|b|\r\n|-|-|\r\n| 9 | 2 |\r\n|3|4|"),
            listOf("Prices:\n|a|b|\n|-|-|\n|1|2|\nafter", "1", "9", "Prices:\n|a|b|\n|-|-|\n| 9 | 2 |\nafter"),
        ).forEach { (md, word, text, saved) -> assertEquals(saved, edited(md, word, text)) }
    }

    @Test
    fun `an edit in the header of a table that a longer row widens changes the header and its delimiter, and no row`() {
        assertEquals("| x | b |  |\n| --- | --: | --- |\n|1|2|3|\n|4|5|", edited("|a|b|\n|-|-:|\n|1|2|3|\n|4|5|", "a", "x"))
    }

    @Test
    fun `a cell keeps what is typed in it`() {
        listOf(
            Triple("x|y", "| x\\|y | 2 |", "x|y"),
            Triple("x\\|y", "| x\\\\|y | 2 |", "x\\|y"),
            Triple(" x ", "| x | 2 |", "x"),
            Triple("", "|  | 2 |", ""),
            Triple("`x|`", "| `x\\|` | 2 |", "`x|`"),
        ).forEach { (typed, row, read) ->
            val saved = edited("|a|b|\n|-|-|\n|1|2|\n|3|4|", "1", typed)
            assertEquals("|a|b|\n|-|-|\n$row\n|3|4|", saved)
            assertEquals(listOf(read, "2"), tables(saved).single()[1])
        }
    }

    @Test
    fun `text the readers do not draw as a table stays text`() {
        listOf(
            sized(MOST_COLUMNS + 1, 1),
            sized(MOST_COLUMNS, MOST_CELLS / MOST_COLUMNS),
            "| a | b |\n| - |",
            "a | b\nc | d",
            "|\n|",
            "> | a | b |\n> | - | - |\n> | 1 | 2 |",
            "- one\n\n  | a | b |\n  | - | - |\n  | 1 | 2 |",
            "- one\n\n  a | b\n  - | -\n  1 | 2",
        ).forEach { md ->
            assertEquals(emptyList<Any>(), tables(md))
            assertEquals("First\n\n$md", edited("first\n\n$md", "first", "First"))
        }
    }

    @Test
    fun `the lines of a table over the limits are one text, whatever they look like`() {
        val wide = List(MOST_COLUMNS + 1) { "h" }.joinToString(" | ") + "\n- | " + List(MOST_COLUMNS) { "-" }.joinToString(" | ")
        assertEquals(listOf(BlockKind.Paragraph), kinds(wide))
    }

    @Test
    fun `the tables of a text share its cells, those in a list too`() {
        val half = sized(MOST_COLUMNS, MOST_CELLS / MOST_COLUMNS / 2 - 1)
        val one = "| a |\n| - |"
        assertEquals(listOf(BlockKind.Table, BlockKind.Table, BlockKind.Paragraph), kinds("$half\n\n$half\n\n$one"))
        val nested = half.lines().joinToString("\n") { "  $it" }
        assertEquals(listOf(BlockKind.Table, BlockKind.Paragraph), kinds("- one\n\n$nested\n\n$half\n\n$one").takeLast(2))
        assertEquals(1, tables("- one\n\n$nested\n\n$half\n\n$one").size)
    }

    @Test
    fun `a line edited beside a table does not become a part of it`() {
        val table = "| a | b |\n| - | - |\n| 1 | 2 |"
        assertEquals("$table\n\nx | y", edited("$table\nafter", "after", "x | y"))
        assertEquals("$table\nafter all", edited("$table\nafter", "after", "after all"))
        val dashes = "| - | - |\n| - | - |\n| 1 | 2 |"
        assertEquals("x | y\n\n$dashes", edited("above\n$dashes", "above", "x | y"))
    }
}
