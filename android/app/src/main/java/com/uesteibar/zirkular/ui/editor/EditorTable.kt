package com.uesteibar.zirkular.ui.editor

import com.uesteibar.zirkular.ui.markdown.Align
import com.uesteibar.zirkular.ui.markdown.MAX_CELLS
import com.uesteibar.zirkular.ui.markdown.MAX_COLUMNS
import com.uesteibar.zirkular.ui.markdown.TableLines
import com.uesteibar.zirkular.ui.markdown.cellsOf

internal const val HEADER = 0
private const val LINE_BREAK = "\n"
private const val CARRIAGE_RETURN = "\r"
private val LINE_BREAKS = Regex("""\s*[\r\n]+\s*""")

/**
 * One row. [cells] are blocks of the kind [BlockKind.Cell], as many as the table has columns, each with its own field.
 * [source] is the line as it was read, until the row changes. [lead] is the line break ahead of it.
 */
data class EditorRow(val cells: List<EditorBlock>, val source: String? = null, val lead: String = LINE_BREAK, val id: Long = nextBlockId()) {
    internal fun toMarkdown(): String =
        source ?: cells.joinToString(" | ", "| ", " |") { cellLine(it.text).replace("|", "\\|") }
}

/** Where a cell is: its table's place in the document, then its row and column. Row 0 is the header. */
data class CellAt(val block: Int, val row: Int, val column: Int)

/**
 * A table that is edited in its cells: the header, then the body [rows]. Each line keeps the way it was written until
 * it changes, [delimiter] too. [lineBreak] is the one the table was written with, and [trail] what follows its last line.
 */
data class EditorTable(
    val rows: List<EditorRow>,
    val align: List<Align?>,
    val delimiter: String? = null,
    val lineBreak: String = LINE_BREAK,
    val trail: String = "",
) {
    val width: Int get() = align.size
    val cells: List<EditorBlock> get() = rows.flatMap { it.cells }

    /** The table with other text in one cell. Only the cell's row is written afresh. */
    internal fun withText(row: Int, column: Int, text: String): EditorTable {
        val before = rows[row].cells[column]
        val cell = before.withText(text)
        if (cell === before) return this
        val changed = rows[row].copy(cells = rows[row].cells.replaced(column, cell), source = null)
        // A header written afresh has a cell for every column, and a table's delimiter is as wide as its header.
        val fits = row != HEADER || delimiter?.let(::cellsOf)?.size == width
        return copy(rows = rows.replaced(row, changed), delimiter = delimiter.takeIf { fits })
    }

    /** The table with other columns: every line is written afresh, or the lines would not have the same columns. */
    internal fun withColumns(align: List<Align?>, cells: (EditorRow) -> List<EditorBlock>): EditorTable =
        copy(rows = rows.map { it.copy(cells = cells(it), source = null) }, align = align, delimiter = null)

    /** This table with the ids of [old], place by place: what is on screen for a cell stays, and so does its caret. */
    internal fun withIdsOf(old: EditorTable): EditorTable = copy(
        rows = rows.mapIndexed { r, row ->
            val was = old.rows.getOrNull(r) ?: return@mapIndexed row
            row.copy(id = was.id, cells = row.cells.mapIndexed { c, cell -> was.cells.getOrNull(c)?.let { cell.copy(id = it.id) } ?: cell })
        },
    )

    internal fun toMarkdown(): String = buildString {
        append(rows.first().toMarkdown())
        append(lineBreak)
        append(delimiter ?: align.joinToString(" | ", "| ", " |") { it.mark() })
        rows.drop(1).forEach { append(it.lead).append(it.toMarkdown()) }
        append(trail)
    }

    companion object {
        /** The table the reader found in [lines], which end in `\r` where the text says so. */
        internal fun of(found: TableLines, lines: List<String>): EditorTable {
            fun lead(i: Int) = if (lines[i - 1].endsWith(CARRIAGE_RETURN)) CARRIAGE_RETURN + LINE_BREAK else LINE_BREAK
            fun row(cells: List<String>, line: Int) = EditorRow(
                List(found.width) { cell(cells.getOrElse(it) { "" }) },
                lines[line].removeSuffix(CARRIAGE_RETURN),
                if (line == HEADER) "" else lead(line),
            )
            return EditorTable(
                rows = listOf(row(found.head, HEADER)) + found.rows.mapIndexed { i, cells -> row(cells, i + 2) },
                align = found.align,
                delimiter = lines[1].removeSuffix(CARRIAGE_RETURN),
                lineBreak = lead(1),
                trail = if (lines.last().endsWith(CARRIAGE_RETURN)) CARRIAGE_RETURN else "",
            )
        }
    }
}

internal fun cell(text: String = "") = EditorBlock(BlockKind.Cell, text)

private fun <T> List<T>.replaced(at: Int, with: T): List<T> = mapIndexed { i, x -> if (i == at) with else x }

private fun <T> List<T>.with(at: Int, item: T): List<T> = take(at) + item + drop(at)

private fun <T> List<T>.without(at: Int): List<T> = filterIndexed { i, _ -> i != at }

/** What the delimiter line says of a column. */
private fun Align?.mark(): String = when (this) {
    Align.Left -> ":--"
    Align.Center -> ":-:"
    Align.Right -> "--:"
    null -> "---"
}

/** The cell [id] is of, or null when it is a block's own or gone. */
internal fun EditorDoc.cellAt(id: Long): CellAt? {
    blocks.forEachIndexed { b, block ->
        block.table?.rows?.forEachIndexed { r, row ->
            val c = row.cells.indexOfFirst { it.id == id }
            if (c >= 0) return CellAt(b, r, c)
        }
    }
    return null
}

/** What [id] is of: a block, or a cell of a table. */
internal fun EditorDoc.typed(id: Long): EditorBlock? =
    blocks.firstOrNull { it.id == id } ?: cellAt(id)?.let { blocks[it.block].table!!.rows[it.row].cells[it.column] }

/** The document with [to] as the id of the block or cell [from]. */
internal fun EditorDoc.withId(from: Long, to: Long): EditorDoc = copy(
    blocks = blocks.map { b ->
        val holds = b.table?.cells?.any { it.id == from } == true
        when {
            b.id == from -> b.copy(id = to)
            holds -> b.copy(table = b.table!!.run { copy(rows = rows.map { r -> r.copy(cells = r.cells.map { if (it.id == from) it.copy(id = to) else it }) }) })
            else -> b
        }
    },
)

/** The document with the ids of the tables of [old], whose blocks are [moved] places further here. */
internal fun EditorDoc.withTableIdsOf(old: EditorDoc, moved: Int): EditorDoc = copy(
    blocks = blocks.mapIndexed { i, b ->
        val was = old.blocks.getOrNull(i - moved)
        if (b.table == null || was?.table == null) b else b.copy(id = was.id, table = b.table.withIdsOf(was.table))
    },
)

/** Where the table at [block] of [old] is now: tables are told apart by their order. [block] itself when it is gone. */
internal fun EditorDoc.sameTableAs(old: EditorDoc, block: Int): Int {
    val before = old.blocks.take(block).count { it.kind == BlockKind.Table }
    return blocks.indices.filter { blocks[it].kind == BlockKind.Table }.getOrElse(before) { block }
}

/** The document with other text in the block or the cell [id]. */
internal fun EditorDoc.withText(id: Long, text: String): EditorDoc {
    val at = cellAt(id)
    return copy(
        blocks = blocks.mapIndexed { i, b ->
            when {
                b.id == id -> b.withText(text)
                i == at?.block -> b.withTable(b.table!!.withText(at.row, at.column, text))
                else -> b
            }
        },
    )
}

/** What a writer can do to the table that has the caret, beside writing in its cells. */
enum class TableAction { AddRow, AddColumn, DeleteRow, DeleteColumn }

/** What deleting a row or a column took: the table [before] and [after] it, and the cell that had the caret. */
internal class TableCut(val action: TableAction, val before: EditorTable, val after: EditorTable, val at: CellAt) {
    val tookText: Boolean
        get() = when (action) {
            TableAction.DeleteRow -> before.rows[at.row].cells
            TableAction.DeleteColumn -> before.rows.map { it.cells[at.column] }
            TableAction.AddRow, TableAction.AddColumn -> emptyList()
        }.any { it.text.isNotBlank() }
}

/** The ways a table changes, as pure functions. Each leaves the caret at the end of a cell's words. */
internal object TableOps {
    private fun EditorDoc.table(at: CellAt): EditorTable = blocks[at.block].table!!

    private fun EditorDoc.withTable(i: Int, table: EditorTable) = copy(blocks = blocks.replaced(i, blocks[i].withTable(table)))

    private fun caretIn(doc: EditorDoc, block: Int, row: Int, column: Int): Edit {
        val cell = doc.blocks[block].table!!.rows[row].cells[column]
        return Edit(doc, block, cell.text.length, cell.id)
    }

    /** Whether [action] can be done. The header and the last column stay, and no table grows into one the readers show as text. */
    fun can(doc: EditorDoc, at: CellAt, action: TableAction): Boolean {
        val table = doc.table(at)
        fun room(more: Int) = doc.blocks.sumOf { b -> b.table?.let { it.width * it.rows.size } ?: 0 } + more <= MAX_CELLS
        return when (action) {
            TableAction.AddRow -> room(table.width)
            TableAction.AddColumn -> table.width < MAX_COLUMNS && room(table.rows.size)
            TableAction.DeleteRow -> at.row != HEADER
            TableAction.DeleteColumn -> table.width > 1
        }
    }

    /** [action] from the cell [at], or null when it cannot be done. */
    fun act(doc: EditorDoc, at: CellAt, action: TableAction): Edit? {
        if (!can(doc, at, action)) return null
        val (block, row, column) = at
        val table = doc.table(at)
        return when (action) {
            TableAction.AddRow -> {
                val added = EditorRow(List(table.width) { cell() }, lead = table.lineBreak)
                caretIn(doc.withTable(block, table.copy(rows = table.rows.with(row + 1, added))), block, row + 1, column)
            }
            TableAction.AddColumn -> {
                val wider = table.withColumns(table.align.with(column + 1, null)) { it.cells.with(column + 1, cell()) }
                caretIn(doc.withTable(block, wider), block, row, column + 1)
            }
            TableAction.DeleteRow -> {
                val shorter = table.copy(rows = table.rows.without(row))
                caretIn(doc.withTable(block, shorter), block, minOf(row, shorter.rows.lastIndex), column)
            }
            TableAction.DeleteColumn -> {
                val narrower = table.withColumns(table.align.without(column)) { it.cells.without(column) }
                caretIn(doc.withTable(block, narrower), block, row, minOf(column, narrower.width - 1))
            }
        }
    }

    /** The document with what [cut] took from the table in block [i] back in it, beside all that was written since. */
    fun undo(doc: EditorDoc, i: Int, cut: TableCut): Edit {
        val now = doc.blocks[i].table!!
        val (_, row, column) = cut.at
        val table = when {
            now === cut.after -> cut.before
            cut.action == TableAction.DeleteRow -> {
                // The columns may be others by now: each cell goes back under its own header.
                val taken = cut.before.rows[row]
                val headers = cut.before.rows[HEADER].cells.map { it.id }
                val cells = now.rows[HEADER].cells.map { taken.cells.getOrNull(headers.indexOf(it.id)) ?: cell() }
                val source = taken.source.takeIf { cells == taken.cells }
                now.copy(rows = now.rows.with(minOf(row, now.rows.size), taken.copy(cells = cells, source = source)))
            }
            else -> {
                val taken = cut.before.rows.associate { it.id to it.cells[column] }
                val to = minOf(column, now.width)
                now.withColumns(now.align.with(to, cut.before.align[column])) { it.cells.with(to, taken[it.id] ?: cell()) }
            }
        }
        val back = doc.withTable(i, table)
        val at = back.cellAt(cut.before.rows[row].cells[column].id)
        return if (at == null) caretIn(back, i, HEADER, 0) else caretIn(back, i, at.row, at.column)
    }

    /** The cell after [at] in reading order. After the last one there is a new row. */
    fun next(doc: EditorDoc, at: CellAt): Edit? {
        val table = doc.table(at)
        return when {
            at.column < table.width - 1 -> caretIn(doc, at.block, at.row, at.column + 1)
            at.row < table.rows.lastIndex -> caretIn(doc, at.block, at.row + 1, 0)
            else -> act(doc, at.copy(column = 0), TableAction.AddRow)
        }
    }

    fun previous(doc: EditorDoc, at: CellAt): Edit? = when {
        at.column > 0 -> caretIn(doc, at.block, at.row, at.column - 1)
        at.row > HEADER -> caretIn(doc, at.block, at.row - 1, doc.table(at).width - 1)
        else -> null
    }

    /** The cell under [at]. Under the last row there is a new one. */
    fun below(doc: EditorDoc, at: CellAt): Edit? =
        if (at.row < doc.table(at).rows.lastIndex) caretIn(doc, at.block, at.row + 1, at.column) else act(doc, at, TableAction.AddRow)

    /** The start of the text after the table, or of a new empty one when there is none to write in. */
    fun leave(doc: EditorDoc, at: CellAt): Edit {
        val after = at.block + 1
        if (doc.blocks.getOrNull(after)?.typeable == true) return Edit(doc, after, 0)
        return Edit(doc.copy(blocks = doc.blocks.with(after, EditorBlock(BlockKind.Paragraph, ""))), after, 0)
    }

    /** Backspace at the start of a cell takes out a table that says nothing, and never joins cells. */
    fun backspaceAtStart(doc: EditorDoc, at: CellAt): Edit? {
        if (doc.table(at).cells.any { it.text.isNotBlank() }) return null
        val line = EditorBlock(BlockKind.Paragraph, "")
        return Edit(doc.copy(blocks = doc.blocks.replaced(at.block, line)), at.block, 0)
    }
}

/** What a cell can hold of pasted text: one line. */
internal fun cellLine(text: String): String = text.trim().replace(LINE_BREAKS, " ")
