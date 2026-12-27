package com.uesteibar.zirkular.ui.editor

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.theme.ZkColors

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

/** The words of the description that a due date or a repeat comes from ([set]) or that only offer one, and what a tap on them does. */
internal data class DueMark(val place: DuePlace, val set: Boolean, val onTap: () -> Unit)

/** Set by a sheet that reads words: no other editor draws or takes any of this. */
internal val LocalDueMarks = compositionLocalOf<List<DueMark>> { emptyList() }

/** A mark on the drawn text of one field: the characters of its words there. */
internal data class DrawnMark(val range: IntRange, val set: Boolean, val onTap: () -> Unit)

/** The marks of [block] whose words are within its [length], where [drawnAt] puts them on screen. */
internal fun List<DueMark>.drawnIn(block: Long, length: Int, drawnAt: (Int) -> Int): List<DrawnMark> =
    filter { it.place.block == block && it.place.to <= length }
        .map { DrawnMark(drawnAt(it.place.from) until drawnAt(it.place.to), it.set, it.onTap) }

/** A box around the characters of [range] on each line they are on. */
private fun lineBoxes(layout: TextLayoutResult, range: IntRange): List<Rect> {
    if (range.first < 0 || range.last >= layout.layoutInput.text.length) return emptyList()
    return range.groupBy(layout::getLineForOffset).map { (line, offsets) ->
        val boxes = offsets.map(layout::getBoundingBox)
        Rect(boxes.minOf { it.left }, layout.getLineTop(line), boxes.maxOf { it.right }, layout.getLineBottom(line))
    }
}

private val WASH_RADIUS = 4.dp
private val WASH_OVERHANG = 1.dp
private val DASH = 3.dp
private val DASH_WIDTH = 1.5.dp
private val DASH_DROP = 4.dp

/** Colour behind the words that set a value, a dashed line under those that only offer one. */
internal fun Modifier.dueWords(layout: () -> TextLayoutResult?, marks: List<DrawnMark>, colors: ZkColors): Modifier =
    if (marks.isEmpty()) this else drawBehind {
        val text = layout() ?: return@drawBehind
        for (mark in marks) {
            for (box in lineBoxes(text, mark.range)) drawWords(text, box, mark.set, colors)
        }
    }

/** The words of one line, within [box]. */
private fun DrawScope.drawWords(text: TextLayoutResult, box: Rect, set: Boolean, colors: ZkColors) {
    if (set) {
        val over = box.copy(left = box.left - WASH_OVERHANG.toPx(), right = box.right + WASH_OVERHANG.toPx())
        drawRoundRect(colors.dueWash, over.topLeft, over.size, CornerRadius(WASH_RADIUS.toPx()))
    } else {
        val y = text.getLineBaseline(text.getLineForVerticalPosition(box.center.y)) + DASH_DROP.toPx()
        val dashes = PathEffect.dashPathEffect(floatArrayOf(DASH.toPx(), DASH.toPx()))
        drawLine(colors.dueLine, Offset(box.left, y), Offset(box.right, y), DASH_WIDTH.toPx(), pathEffect = dashes)
    }
}

/** A tap on marked words. A long press stays with the field, which selects. */
@Composable
internal fun Modifier.dueTap(layout: TextLayoutHolder, marks: List<DrawnMark>): Modifier {
    val words = rememberUpdatedState(marks)
    return pointerInput(layout) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val text = layout.layout ?: return@awaitEachGesture
            val mark = words.value.firstOrNull { mark -> lineBoxes(text, mark.range).any { it.contains(down.position) } }
                ?: return@awaitEachGesture
            takeTap(down, takesPress = false) { mark.onTap() }
        }
    }
}
