package com.uesteibar.zirkular.ui.editor

/* web/src/editor/dueMark.ts: what a due date is read from, and where its words stand in the document. */

/** Stands for what no date is read from: code, a link, a mention, a file. One for each place, so places stay the same. */
private const val OPAQUE = '\uFFFC'
private val NOT_READ = setOf(BlockKind.Code, BlockKind.Quote, BlockKind.Rule)

/** A piece of one block's Markdown. */
internal data class DuePlace(val block: Long, val from: Int, val to: Int)

/** One block in [DueText.text]: where it starts there, and the place in its Markdown of each character read. */
internal data class DueLine(val at: Int, val block: Long, val places: List<Int>)

/** The description as due dates are read from it: the text without its marks, a line for each block. */
internal data class DueText(val text: String, private val lines: List<DueLine>) {
    /** Where the piece from [from] to [to] of [text] stands. It is within one block. */
    fun placeOf(from: Int, to: Int): DuePlace {
        val line = lines.last { it.at <= from }
        return DuePlace(line.block, line.places[from - line.at], line.places[to - 1 - line.at] + 1)
    }
}

private enum class Read { Text, Hidden, Opaque }

private fun readAs(raw: String): Array<Read> {
    val read = Array(raw.length) { Read.Text }
    fun mark(from: Int, to: Int, how: Read) = read.fill(how, from, to)
    // An outer form is ahead of those inside it, so their marks stay hidden in a link's label.
    for (s in scanInline(raw)) {
        if (s.kind == SpanKind.Strong || s.kind == SpanKind.Em || s.kind == SpanKind.Code || s.kind == SpanKind.Link) {
            mark(s.start, s.start + s.open, Read.Hidden)
            mark(s.end - s.close, s.end, Read.Hidden)
        }
        if (s.kind == SpanKind.Code || s.kind == SpanKind.Link) mark(s.start + s.open, s.end - s.close, Read.Opaque)
        if (s.kind == SpanKind.Url || s.kind == SpanKind.Mention || s.kind == SpanKind.Issue || s.kind == SpanKind.File) {
            mark(s.start, s.end, Read.Opaque)
        }
    }
    return read
}

internal fun dueTextOf(blocks: List<EditorBlock>): DueText {
    val text = StringBuilder()
    val lines = mutableListOf<DueLine>()
    for (block in blocks.flatMap { it.table?.cells ?: listOf(it) }) {
        if (block.kind in NOT_READ) continue
        if (lines.isNotEmpty()) text.append('\n')
        val read = readAs(block.text)
        val places = block.text.indices.filter { read[it] != Read.Hidden }
        lines += DueLine(text.length, block.id, places)
        for (i in places) text.append(if (read[i] == Read.Opaque) OPAQUE else block.text[i])
    }
    return DueText(text.toString(), lines)
}
