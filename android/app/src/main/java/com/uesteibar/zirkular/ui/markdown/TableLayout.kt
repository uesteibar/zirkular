package com.uesteibar.zirkular.ui.markdown

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.theme.Zk
import kotlin.math.roundToInt

private val CELL_GAP = 16.dp
private val CELL_PAD = 5.dp
private val CELL_MIN = 24.dp
private val CELL_MAX = 240.dp
private val RULE = 1.dp

/** A table of more cells than this draws only those near the screen. Drawn, a cell takes about 12 KB: 15,000 stop the app. */
private const val MAX_DRAWN_WHOLE = 500

/** How far past the screen cells are drawn, and how far a scroll goes before others are. */
private val VIEW_STEP = 160.dp

/** The cells drawn before the table knows where it is. */
private val FIRST_VIEW = TableView(rows = 0..19, columns = 0..7)

/** The room around a cell's words. The last column has no gap after it. */
internal fun cellPadding(column: Int, columns: Int): PaddingValues =
    PaddingValues(end = if (column == columns - 1) 0.dp else CELL_GAP, top = CELL_PAD, bottom = CELL_PAD)

/** The words of a cell as they are drawn, so that a table knows the cell's size and does not have to draw it. */
internal data class CellText(val text: AnnotatedString, val style: TextStyle)

/** True when a table of this size draws all its cells, and needs no [CellText]s. */
internal fun drawnWhole(rows: Int, columns: Int): Boolean = rows * columns <= MAX_DRAWN_WHOLE

/** The rows and columns of a table that are drawn. */
internal data class TableView(val rows: IntRange, val columns: IntRange) {
    /** The cells in view of a table of [rows] and [columns], and the ones in [always], as places counted row by row. */
    fun cells(rows: Int, columns: Int, always: Set<Int>): List<Int> {
        val seen = this.rows.filter { it < rows }.flatMap { y -> this.columns.filter { it < columns }.map { x -> y * columns + x } }
        return if (seen.containsAll(always)) seen else (seen + always).distinct().sorted()
    }
}

/** How wide a table's columns and how high its rows are, with a line of [rule] under each row but the last. */
internal data class TableGrid(val widths: List<Int>, val heights: List<Int>, val rule: Int) {
    val lefts: List<Int> = widths.runningFold(0) { x, width -> x + width }.dropLast(1)
    val tops: List<Int> = heights.runningFold(0) { y, height -> y + height + rule }.dropLast(1)
    val width: Int get() = lefts.last() + widths.last()
    val height: Int get() = tops.last() + heights.last()

    /** The rows that reach into the part of the table between [top] and [bottom]. */
    fun rowsIn(top: Int, bottom: Int): IntRange = reaching(tops, heights, top, bottom)

    /** The columns that reach into the part of the table between [left] and [right]. */
    fun columnsIn(left: Int, right: Int): IntRange = reaching(lefts, widths, left, right)

    private fun reaching(starts: List<Int>, sizes: List<Int>, from: Int, to: Int): IntRange {
        val first = starts.indices.firstOrNull { starts[it] + sizes[it] > from } ?: return IntRange.EMPTY
        return first..starts.indexOfLast { it < to }
    }
}

/** The sizes of cells that are not drawn. A text is measured once for as long as the table holds it. */
private class CellSizes(private val measurer: TextMeasurer) {
    private var whole = HashMap<CellText, IntSize>()
    private var wrapped = HashMap<Pair<CellText, Int>, Int>()

    /** The size of each text on as few lines as it can have. */
    fun of(texts: List<CellText?>): List<IntSize?> {
        val now = HashMap<CellText, IntSize>()
        val sizes = texts.map { cell ->
            when {
                cell == null -> null
                // The reader draws nothing for an empty cell, not an empty line.
                cell.text.isEmpty() -> IntSize.Zero
                else -> now.getOrPut(cell) { whole[cell] ?: measurer.measure(cell.text, cell.style).size }
            }
        }
        whole = now
        return sizes
    }

    /** The height of each of the [texts] in a column as wide as [widthAt] says. [sizes] is what [of] gave for them. */
    fun heights(texts: List<CellText?>, sizes: List<IntSize?>, widthAt: (Int) -> Int): List<Int> {
        val now = HashMap<Pair<CellText, Int>, Int>()
        val heights = texts.mapIndexed { at, cell ->
            val size = sizes[at]
            val width = widthAt(at)
            when {
                cell == null || size == null -> 0
                size.width <= width -> size.height
                else -> now.getOrPut(cell to width) {
                    wrapped[cell to width] ?: measurer.measure(cell.text, cell.style, constraints = Constraints.fixedWidth(width)).size.height
                }
            }
        }
        wrapped = now
        return heights
    }
}

/**
 * A table takes its own width and scrolls sideways when that is wider than the text. A column is as wide as
 * its longest cell, between [CELL_MIN] and [CELL_MAX], so none is squeezed to a few letters a line.
 * Shared by the reader and the editor.
 *
 * [cell] puts exactly one node for the cell at a place, counted row by row, with [cellPadding] in it. [texts] is null
 * for a table that is [drawnWhole]. For a larger one it has what each cell draws, or null for a cell that only
 * knows its size when it is drawn (a picture): that one is always drawn, and so are the [kept] ones.
 */
@Composable
internal fun TableLayout(
    rows: Int,
    columns: Int,
    texts: List<CellText?>?,
    modifier: Modifier = Modifier,
    kept: Set<Int> = emptySet(),
    keyOf: (Int) -> Any = { it },
    cell: @Composable (Int) -> Unit,
) {
    val c = Zk.colors
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val known = remember(measurer) { CellSizes(measurer) }
    val sizes = remember(known, texts) { texts?.let(known::of) }
    var view by remember { mutableStateOf(FIRST_VIEW) }
    var grid by remember { mutableStateOf<TableGrid?>(null) }
    val step = with(LocalDensity.current) { VIEW_STEP.roundToPx() }
    val drawn = remember(rows, columns, texts, kept, view) {
        if (texts == null) (0 until rows * columns).toList()
        else view.cells(rows, columns, kept + texts.indices.filter { texts[it] == null })
    }
    Box(modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Layout(
            content = { drawn.forEach { at -> key(keyOf(at)) { cell(at) } } },
            // A hairline under every row but the last, the header's a step darker.
            modifier = Modifier
                .onGloballyPositioned { place -> if (texts != null) grid?.let { view = it.viewAt(place, step) } }
                .drawBehind {
                    val g = grid ?: return@drawBehind
                    for (y in 0 until g.heights.lastIndex) {
                        val top = (g.tops[y] + g.heights[y]).toFloat()
                        drawRect(if (y == 0) c.line2 else c.line, Offset(0f, top), Size(size.width, g.rule.toFloat()))
                    }
                },
        ) { measurables, _ ->
            fun gap(x: Int) = if (x == columns - 1) 0 else CELL_GAP.roundToPx()
            val words = IntArray(columns)
            sizes?.forEachIndexed { at, size -> if (size != null) words[at % columns] = maxOf(words[at % columns], size.width) }
            drawn.forEachIndexed { i, at ->
                val x = at % columns
                if (sizes?.get(at) == null) words[x] = maxOf(words[x], measurables[i].maxIntrinsicWidth(Constraints.Infinity) - gap(x))
            }
            for (x in words.indices) words[x] = words[x].coerceIn(CELL_MIN.roundToPx(), CELL_MAX.roundToPx())
            val placed = drawn.mapIndexed { i, at -> measurables[i].measure(Constraints.fixedWidth(words[at % columns] + gap(at % columns))) }
            val heights = IntArray(rows)
            if (texts != null && sizes != null) {
                known.heights(texts, sizes) { words[it % columns] }.forEachIndexed { at, height ->
                    heights[at / columns] = maxOf(heights[at / columns], height + 2 * CELL_PAD.roundToPx())
                }
            }
            drawn.forEachIndexed { i, at -> heights[at / columns] = maxOf(heights[at / columns], placed[i].height) }
            val g = TableGrid(words.mapIndexed { x, width -> width + gap(x) }, heights.toList(), RULE.roundToPx())
            grid = g
            layout(g.width, g.height) {
                drawn.forEachIndexed { i, at -> placed[i].place(g.lefts[at % columns], g.tops[at / columns]) }
            }
        }
    }
}

/** What to draw of a table that is at [place]: what is on the screen and a [step] around it, in whole steps so that a scroll changes it seldom. */
private fun TableGrid.viewAt(place: LayoutCoordinates, step: Int): TableView {
    val at = place.positionInRoot()
    val screen = place.findRootCoordinates().size
    fun start(shift: Float) = (Math.floorDiv(-shift.roundToInt(), step) - 1) * step
    fun end(shift: Float, length: Int) = (Math.floorDiv(length - shift.roundToInt(), step) + 2) * step
    return TableView(rowsIn(start(at.y), end(at.y, screen.height)), columnsIn(start(at.x), end(at.x, screen.width)))
}
