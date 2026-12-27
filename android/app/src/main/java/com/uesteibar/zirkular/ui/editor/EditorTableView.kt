@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.uesteibar.zirkular.ui.editor

import android.net.Uri
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.markdown.CellText
import com.uesteibar.zirkular.ui.markdown.TableLayout
import com.uesteibar.zirkular.ui.markdown.cellPadding
import com.uesteibar.zirkular.ui.markdown.cellStyle
import com.uesteibar.zirkular.ui.markdown.drawnWhole
import com.uesteibar.zirkular.ui.markdown.copyCodeActions
import com.uesteibar.zirkular.ui.markdown.rememberCodeCopy
import com.uesteibar.zirkular.ui.theme.Zk

private const val EDIT_CELL = "Edit cell"
private val CARET_LINE = 1.5.dp

/**
 * A table written in its cells, drawn as the reader draws it. Only the cell with the caret is a field: a table can have
 * 5000 cells, and that many fields would stop the app. The others are texts that take the caret on a tap.
 */
@Composable
internal fun EditorTableView(
    editor: EditorState,
    table: EditorTable,
    style: TextStyle,
    r: Replica,
    links: MarkdownLinks,
    followLinks: Boolean,
    openUrls: Boolean,
    onPicture: ((Uri) -> Unit)?,
) {
    val columns = table.width
    val paddings = remember(columns) { List(columns) { cellPadding(it, columns) } }
    val caretIn = editor.focusedId
    val caretTo = editor.focusRequest?.blockId
    val head = table.align.map { cellStyle(style, header = true, it) }
    val body = table.align.map { cellStyle(style, header = false, it) }
    val cells = remember(table) { table.cells }
    val look = InlineLook(Zk.colors.wash, Zk.colors.wash)
    val drawn = remember(r.members, r.projects, r.issues, look) { HashMap<String, AnnotatedString>() }
    val texts = if (drawnWhole(table.rows.size, columns)) null else remember(cells, drawn, style) {
        cells.mapIndexed { at, cell ->
            val text = drawn.getOrPut(cell.text) { drawnCell(planBlock(BlockKind.Cell, cell.text, r), cell.text, look, r) }
            CellText(text, if (at < columns) head[at] else body[at % columns])
        }
    }
    // Asked for, a cell must be a field to take the caret.
    val fields = cells.indices.filter { cells[it].id == caretIn || cells[it].id == caretTo }.toSet()
    TableLayout(
        table.rows.size,
        columns,
        texts,
        Modifier.onPreviewKeyEvent { tableKey(editor, it) },
        kept = fields,
        keyOf = { cells[it].id },
    ) { at ->
        TableCell(
            editor,
            cells[at],
            isField = at in fields,
            style = if (at < columns) head[at] else body[at % columns],
            padding = paddings[at % columns],
            r,
            links,
            followLinks,
            openUrls,
            onPicture,
        )
    }
}

/** What a cell draws for [raw], as a text or as the field with the caret. */
private fun drawnCell(plan: BlockPlan, raw: String, look: InlineLook, r: Replica): AnnotatedString =
    AnnotatedString(CELL_LEAD) + plan.drawn(raw, look, r)

/** What a hardware keyboard does in a cell beside writing. True when the key was the table's. */
private fun tableKey(editor: EditorState, event: KeyEvent): Boolean {
    val modified = event.isShiftPressed || event.isCtrlPressed || event.isMetaPressed || event.isAltPressed
    val act: () -> Unit = when (event.key) {
        Key.Tab -> if (event.isShiftPressed) editor::previousCell else editor::nextCell
        Key.Escape -> editor::leaveTable
        // A cell holds one line: these would break it.
        Key.Enter, Key.NumPadEnter -> if (modified) ({}) else return false
        else -> return false
    }
    if (event.type == KeyEventType.KeyDown) act()
    return true
}

/**
 * The field at the size of the text under it. The table asks its cells how wide they want to be, and a field must not
 * be asked: it would lay its text out at that width and then at its own, again on every frame.
 */
private object FieldInCell : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val (text, field) = measurables
        val size = text.measure(constraints)
        val over = field.measure(Constraints.fixed(size.width, size.height))
        return layout(size.width, size.height) {
            size.place(0, 0)
            over.place(0, 0)
        }
    }

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        measurables.first().maxIntrinsicWidth(height)
}

@Composable
private fun TableCell(
    editor: EditorState,
    cell: EditorBlock,
    isField: Boolean,
    style: TextStyle,
    padding: PaddingValues,
    r: Replica,
    links: MarkdownLinks,
    followLinks: Boolean,
    openUrls: Boolean,
    onPicture: ((Uri) -> Unit)?,
) {
    val c = Zk.colors
    val look = InlineLook(c.wash, c.wash)
    // While it is a field, the field is ahead of the document by what was just typed.
    val raw = if (isField) editor.field(cell).text.toString().removePrefix(LEAD) else cell.text
    val plan = remember(raw, r) { planBlock(BlockKind.Cell, raw, r) }
    // Two plain texts have equal plans: the text is the key.
    val drawn = remember(raw, r, look) { drawnCell(plan, raw, look, r) }
    val layout = remember { TextLayoutHolder() }
    val textStyle = if (style.color == Color.Unspecified) style.copy(color = c.t1) else style
    if (isField) {
        val ink = c.ink
        Layout(
            content = {
                // Unseen, it gives the cell the size it has at rest: the table does not move when the caret comes or goes.
                BasicText(drawn, Modifier.alpha(0f).clearAndSetSemantics {}, style = textStyle)
                BlockField(editor, cell, style, r, links, followLinks, openUrls, null, onPicture, Modifier)
            },
            // A layer of its own: the caret's blink redraws this cell, and not all 5000.
            Modifier.graphicsLayer().drawBehind {
                val gap = padding.calculateRightPadding(layoutDirection).toPx()
                drawRect(ink, Offset(0f, size.height - CARET_LINE.toPx()), Size(size.width - gap, CARET_LINE.toPx()))
            }.padding(padding),
            FieldInCell,
        )
        return
    }
    val copyCode = rememberCodeCopy(links.onCode)
    val codes = plan.targets.filter { it.kind == ChipTargetKind.Code }.map { it.value }
        .takeIf { it.isNotEmpty() && copiesCode(openUrls, editing = editor.isFocused) }.orEmpty()
    val latest = rememberUpdatedState { target: ChipTarget -> followChip(target, r, links, copyCode) }
    val chips = if (plan.targets.isEmpty() || !(followLinks || openUrls)) {
        Modifier
    } else {
        val targets = plan.targets.map { it.copy(start = it.start + LEAD.length, end = it.end + LEAD.length) }
        Modifier.pointerInput(plan, followLinks, openUrls) {
            awaitTargetTap(layout, { tappable(targets, followLinks, openUrls, editing = editor.isFocused) }) { latest.value(it) }
        }
    }
    Box(
        Modifier
            .pointerInput(plan, padding) {
                detectTapGestures { at ->
                    val text = layout.layout ?: return@detectTapGestures
                    val visual = text.getOffsetForPosition(at - Offset(0f, padding.calculateTopPadding().toPx())) - LEAD.length
                    editor.placeCaret(cell.id, plan.rawAt(visual.coerceAtLeast(0)))
                }
            }
            .semantics(mergeDescendants = true) {
                onClick(EDIT_CELL) { editor.placeCaret(cell.id, raw.length); true }
                if (codes.isNotEmpty()) customActions = copyCodeActions(codes, copyCode)
            }
            .padding(padding),
    ) {
        val due = LocalDueMark.current?.takeIf { it.place.block == cell.id && it.place.to <= raw.length }
        val dueRange = due?.let { LEAD.length + plan.visualAt(it.place.from) until LEAD.length + plan.visualAt(it.place.to) }
        BasicText(
            drawn,
            Modifier.fillMaxWidth().dueTap(due, layout, dueRange).then(chips).dueWords({ layout.layout }, dueRange, due?.set == true, c),
            style = textStyle,
            onTextLayout = { layout.layout = it },
        )
        if (plan.targets.isNotEmpty()) MentionAtoms(plan, r, layout.layout, LEAD.length)
    }
}
