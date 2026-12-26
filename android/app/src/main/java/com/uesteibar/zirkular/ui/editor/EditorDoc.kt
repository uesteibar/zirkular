package com.uesteibar.zirkular.ui.editor

import com.uesteibar.zirkular.ui.markdown.endsTable
import com.uesteibar.zirkular.ui.markdown.tableAt
import com.uesteibar.zirkular.ui.markdown.tablesIn
import java.util.concurrent.atomic.AtomicLong

/**
 * The kinds of block the editor knows: the Markdown the reader draws (`ui/markdown`). A [Cell] is never in the
 * document's own list: it is in a [Table]'s rows.
 */
enum class BlockKind { Paragraph, Heading, Bullet, Numbered, Task, Quote, Code, Rule, Table, Cell }

private val blockIds = AtomicLong(0)

internal fun nextBlockId(): Long = blockIds.incrementAndGet()

/**
 * One block of the document. A list item and a quote line are one block each, as in any editor.
 * [text] is the block's inline Markdown as it is typed (the body for [BlockKind.Code]).
 *
 * [source] is the block's text exactly as it was read; it stays until the block is edited, so that a
 * document nobody changed is saved byte for byte, whatever the writer's habits (`*` bullets, spaced
 * headings, odd numbering). [gap] is what separated the block from the one before; `null` asks for the
 * usual one.
 */
data class EditorBlock(
    val kind: BlockKind,
    val text: String,
    val level: Int = 1,
    val checked: Boolean = false,
    val lang: String? = null,
    /** The blanks ahead of a list item's marker, as written: what nests it under the item before. */
    val indent: String = "",
    /** The number written ahead of a numbered item; `null` for one the editor made, which counts on from its list. */
    val number: Int? = null,
    val source: String? = null,
    val gap: String? = null,
    /** The rows of a [BlockKind.Table], whose own [text] is empty. */
    val table: EditorTable? = null,
    val id: Long = nextBlockId(),
) {
    /** The same block with other text; the original source no longer says what it holds. */
    fun withText(text: String): EditorBlock = if (text == this.text) this else copy(text = text, source = null)

    internal fun withTable(table: EditorTable): EditorBlock = if (table === this.table) this else copy(table = table, source = null)

    fun edited(
        kind: BlockKind = this.kind,
        level: Int = this.level,
        checked: Boolean = this.checked,
        lang: String? = this.lang,
        text: String = this.text,
    ): EditorBlock =
        if (kind == this.kind && level == this.level && checked == this.checked && lang == this.lang && text == this.text) this
        else copy(
            kind = kind, level = level, checked = checked, lang = lang, text = text, source = null,
            number = number.takeIf { kind == this.kind },
        )

    /** An empty paragraph the writer left: it has nothing to say in Markdown. */
    internal val isBlankParagraph: Boolean get() = source == null && kind == BlockKind.Paragraph && text.isBlank()

    /** Whether the block itself is a field: a table's cells are, and it is not. */
    internal val typeable: Boolean get() = kind != BlockKind.Rule && kind != BlockKind.Table && picture() == null

    /** The block written afresh: [position] is its number in its list, [marked] keeps an item with no text an item. */
    internal fun canonical(position: Int, marked: Boolean): String = when (kind) {
        BlockKind.Paragraph -> text
        BlockKind.Heading -> "#".repeat(level.coerceIn(1, MAX_HEADING)) + " " + text
        BlockKind.Bullet -> listItem("- ", marked = marked)
        BlockKind.Numbered -> listItem("${number ?: position}. ", marked = marked)
        BlockKind.Task -> listItem("- ", "[${if (checked) "x" else " "}] ", marked)
        BlockKind.Quote -> "> $text"
        BlockKind.Code -> {
            // Inside an item the fences and the body start where the item's text does, or the block leaves the item.
            val body = text.split('\n').joinToString("\n") { if (it.isEmpty()) it else indent + it }
            "$indent$FENCE${lang ?: ""}\n$body\n$indent$FENCE"
        }
        BlockKind.Rule -> RULE_TEXT
        BlockKind.Table -> table!!.toMarkdown()
        BlockKind.Cell -> error("a cell is written by its table")
    }

    /** Wrapped lines start in the column after [marker], or they leave the list. */
    private fun listItem(marker: String, box: String = "", marked: Boolean): String =
        indent + marker + box + (if (marked) EMPTY_ITEM else text.replace("\n", "\n" + indent + " ".repeat(marker.length)))
}

internal const val MAX_HEADING = 4
internal const val FENCE = "```"
internal const val RULE_TEXT = "---"
private const val LINE_GAP = "\n"
private const val BLOCK_GAP = "\n\n"

/** An item with no text, where the bare marker would not survive: the server trims the text. The reader's `EMPTY_ITEM`. */
private const val EMPTY_ITEM = "&nbsp;"

private val RULE = Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")
private val HEADING = Regex("""^(#{1,4})\s+(.*)$""")
private val TASK = Regex("""^(\s*)[-*]\s+\[([ xX])\]\s+(.*)$""")
private val BULLET = Regex("""^(\s*)[-*]\s+(.*)$""")
private val NUMBERED = Regex("""^(\s*)(\d+)[.)]\s+(.*)$""")
private val QUOTE = Regex("""^>\s?(.*)$""")
private val SPACES = Regex("\\s+")

/** The document: blocks in order, and the whitespace that trails the last one. */
data class EditorDoc(val blocks: List<EditorBlock> = emptyList(), val trail: String = "") {

    /** The blocks to draw: a document with none has one empty paragraph to type in. */
    fun blocksToShow(): List<EditorBlock> = blocks.ifEmpty { listOf(EditorBlock(BlockKind.Paragraph, "")) }

    fun toMarkdown(): String {
        val out = StringBuilder()
        var before: EditorBlock? = null
        var above = ""
        val written = blocks.filterNot { it.isBlankParagraph }
        val depths = depthsOf(written)
        written.forEachIndexed { i, b ->
            val text = b.source ?: b.canonical(if (b.kind == BlockKind.Numbered) numberOf(written, i, depths) else 1, needsMark(written, i, depths))
            val gap = b.gap ?: before?.let { usualGap(it, b) }.orEmpty()
            out.append(if (before != null && joins(before, above, gap, b, text)) BLOCK_GAP else gap)
            out.append(text)
            before = b
            above = text
        }
        return out.append(trail).toString()
    }

    /** The document with nothing kept as it was written: the same for two that say the same. */
    internal fun afresh(): String = copy(
        blocks = blocks.map { b -> b.copy(source = null, gap = null, table = b.table?.run { withColumns(align) { it.cells } }) },
    ).toMarkdown()

    /** Whether [text], one line under [above], would be read as a row of it, or the two as one table. */
    private fun joins(before: EditorBlock, above: String, gap: String, block: EditorBlock, text: String): Boolean {
        if (gap.count { it == '\n' } > 1) return false
        val first = text.lineSequence().first()
        if (before.kind == BlockKind.Table) return !endsTable(first)
        // As written, the line above may belong to a list item: then it is no header, and nothing is added.
        val asWritten = before.source != null && block.source != null
        return !asWritten && before.kind == BlockKind.Paragraph && block.kind == BlockKind.Table && tableAt(listOf(above.lines().last(), first), 0) != null
    }

    companion object {
        /** The Markdown of one block, laid out as the reader reads it (`parseMarkdown`). */
        fun parse(src: String): EditorDoc {
            val lines = src.split('\n')
            val starts = IntArray(lines.size)
            var offset = 0
            lines.forEachIndexed { i, l ->
                starts[i] = offset
                offset += l.length + 1
            }
            val flat = lines.map { it.removeSuffix("\r") }
            val found = mutableListOf<Found>()
            val tables = tablesIn(flat).associateBy { it.start }

            var para = -1
            fun flush(end: Int) {
                if (para >= 0) found += Found(para, end, EditorBlock(BlockKind.Paragraph, flat.subList(para, end + 1).joinToString("\n")))
                para = -1
            }

            var k = 0
            while (k < flat.size) {
                val line = flat[k]
                val table = tables[k]
                if (table != null) {
                    val end = table.lines.end
                    if (table.drawn) {
                        flush(k - 1)
                        found += Found(k, end, EditorBlock(BlockKind.Table, "", table = EditorTable.of(table.lines, lines.subList(k, end + 1))))
                    } else if (para < 0) {
                        para = k
                    }
                    k = end + 1
                    continue
                }
                if (line.trim().startsWith(FENCE)) {
                    flush(k - 1)
                    val lang = line.trim().removePrefix(FENCE).trim().split(SPACES).first().ifEmpty { null }
                    val indent = line.takeWhile { it.isWhitespace() }
                    val from = k++
                    val body = mutableListOf<String>()
                    while (k < flat.size && !flat[k].trim().startsWith(FENCE)) body += flat[k++].dropIndent(indent.length)
                    val to = minOf(k, flat.size - 1)
                    found += Found(from, to, EditorBlock(BlockKind.Code, body.joinToString("\n"), lang = lang, indent = indent))
                    k++
                    continue
                }
                if (line.isBlank()) {
                    flush(k - 1)
                    k++
                    continue
                }
                if (RULE.matches(line)) {
                    flush(k - 1)
                    found += Found(k, k, EditorBlock(BlockKind.Rule, ""))
                    k++
                    continue
                }
                val heading = HEADING.find(line)
                if (heading != null) {
                    flush(k - 1)
                    found += Found(k, k, EditorBlock(BlockKind.Heading, heading.groupValues[2], level = heading.groupValues[1].length))
                    k++
                    continue
                }
                val item = item(line)
                if (item != null) {
                    flush(k - 1)
                    val from = k++
                    val text = mutableListOf(item.text)
                    while (k < flat.size && goesOn(flat[k], item)) text += flat[k++].trimStart()
                    val said = text.joinToString("\n")
                    found += Found(from, k - 1, item.copy(text = if (said == EMPTY_ITEM) "" else said))
                    continue
                }
                val quote = QUOTE.find(line)
                if (quote != null) {
                    flush(k - 1)
                    while (k < flat.size) {
                        val q = QUOTE.find(flat[k]) ?: break
                        found += Found(k, k, EditorBlock(BlockKind.Quote, q.groupValues[1]))
                        k++
                    }
                    continue
                }
                if (para < 0) para = k
                k++
            }
            flush(flat.size - 1)

            var prevEnd = 0
            val blocks = found.map { f ->
                val from = starts[f.from]
                val to = starts[f.to] + lines[f.to].length
                val block = f.block.copy(source = src.substring(from, to), gap = src.substring(prevEnd, from))
                prevEnd = to
                block
            }
            return EditorDoc(blocks, src.substring(prevEnd))
        }

        /** Whether [line] carries on the text of [item]: indented under it and not the start of anything else. */
        private fun goesOn(line: String, item: EditorBlock): Boolean {
            val start = line.trimStart()
            val width = EditorBlock(item.kind, "", indent = line.dropLast(start.length)).indentWidth
            return start.isNotEmpty() && width >= item.indentWidth + NEST_INDENT && item(start) == null &&
                !start.startsWith(FENCE) && !RULE.matches(start) && !HEADING.matches(start) && !QUOTE.matches(start)
        }

        /** A list item's marker line, as a block of the kind of list it belongs to. */
        private fun item(line: String): EditorBlock? {
            TASK.find(line)?.let {
                val (indent, mark, text) = it.destructured
                return EditorBlock(BlockKind.Task, text, checked = mark != " ", indent = indent)
            }
            BULLET.find(line)?.let { return EditorBlock(BlockKind.Bullet, it.groupValues[2], indent = it.groupValues[1]) }
            NUMBERED.find(line)?.let {
                val (indent, number, text) = it.destructured
                return EditorBlock(BlockKind.Numbered, text, indent = indent, number = number.toIntOrNull())
            }
            return null
        }
    }

    private class Found(val from: Int, val to: Int, val block: EditorBlock)
}

/** The line without up to [width] of its leading whitespace. */
private fun String.dropIndent(width: Int): String = drop(minOf(width, takeWhile { it.isWhitespace() }.length))

/** Items of one list (with what nests in it), and the lines of one quote, sit on consecutive lines; anything else is a paragraph apart. */
internal fun usualGap(before: EditorBlock, block: EditorBlock): String {
    val sameRun = before.kind == block.kind && block.kind in RUN_KINDS
    val nest = before.isListItem && block.isListItem && (before.indent.isNotEmpty() || block.indent.isNotEmpty())
    return if (sameRun || nest) LINE_GAP else BLOCK_GAP
}

internal val EditorBlock.isListItem: Boolean get() = kind in LIST_KINDS

/** A marker indented this much further than the one above it is nested under it, as in the reader. */
private const val NEST_INDENT = 2
private const val TAB_WIDTH = 4

internal val EditorBlock.indentWidth: Int get() = indent.sumOf { c: Char -> if (c == '\t') TAB_WIDTH else 1 }

/** How many lists each block is nested in: 0 for an outermost item and for any block that sits under none. */
internal fun depthsOf(blocks: List<EditorBlock>): List<Int> {
    val open = mutableListOf<Int>()
    return blocks.map { b ->
        if (!b.isListItem && b.kind != BlockKind.Code) {
            open.clear()
            return@map 0
        }
        val width = b.indentWidth
        while (open.isNotEmpty() && width < open.last() + NEST_INDENT) open.removeAt(open.lastIndex)
        if (!b.isListItem) return@map open.size
        open.add(width)
        open.lastIndex
    }
}

/** An empty item needs its mark at the end of the text and, unless a box holds its place, over what nests in it. */
private fun needsMark(blocks: List<EditorBlock>, i: Int, depths: List<Int>): Boolean {
    val b = blocks[i]
    if (!b.isListItem || b.text.isNotEmpty()) return false
    return i == blocks.lastIndex || (b.kind != BlockKind.Task && depths[i + 1] > depths[i])
}

/** The number of numbered block [i]: its list counts on from where it opens; what is nested does not break the run. */
internal fun numberOf(blocks: List<EditorBlock>, i: Int, depths: List<Int> = depthsOf(blocks)): Int {
    var first = i
    var ahead = 0
    var k = i - 1
    while (k >= 0 && (blocks[k].isListItem || depths[k] > 0) && depths[k] >= depths[i]) {
        if (depths[k] == depths[i]) {
            if (blocks[k].kind != BlockKind.Numbered) break
            first = k
            ahead++
        }
        k--
    }
    return startOf(blocks, first, depths) + ahead
}

/** The number written on the list that opens at [first], or on the item a new one was put above; 1 when neither says. */
private fun startOf(blocks: List<EditorBlock>, first: Int, depths: List<Int>): Int {
    var k = first
    while (k < blocks.size && depths[k] >= depths[first]) {
        if (depths[k] == depths[first]) {
            if (blocks[k].kind != BlockKind.Numbered) break
            blocks[k].number?.let { return it }
        }
        k++
    }
    return 1
}

private val LIST_KINDS = setOf(BlockKind.Bullet, BlockKind.Numbered, BlockKind.Task)
private val RUN_KINDS = LIST_KINDS + BlockKind.Quote
