package com.uesteibar.zirkular.ui.markdown

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withAnnotation
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.mediaKind
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.ctxmenu.CtxMenuActions
import com.uesteibar.zirkular.ui.files.FileMedia
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.members.copyToClipboard
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkColors
import com.uesteibar.zirkular.ui.theme.ZkDimens

/**
 * Where a tap in a text goes. The reader only reports it; the screen decides the route. [onCode] gets the exact
 * code of a tapped inline code or code block, to copy ([codeCopier]).
 */
class MarkdownLinks(
    val onMember: (String) -> Unit,
    val onProject: (String) -> Unit,
    val onIssue: (String) -> Unit,
    val onUrl: (String) -> Unit,
    val onPicture: (IssueFile) -> Unit,
    val onCode: (String) -> Unit,
)

const val CODE_COPIED = "Code copied"
const val COPY_CODE = "Copy code"
private const val CODE_CLIP_LABEL = "Code"
private const val CODE_TAG = "code"
private const val LINKED_CODE_TAG = "linked-code"

/** Copies a tapped code and says so on the shell's toast, or that the clipboard refused it. */
fun codeCopier(context: Context, toast: (String) -> Unit): (String) -> Unit = { code ->
    toast(if (copyToClipboard(context, CODE_CLIP_LABEL, code)) CODE_COPIED else CtxMenuActions.COPY_FAILED)
}

/**
 * Compose refuses a node with 32 custom actions or more: it throws as soon as an accessibility service reads it.
 * A text with more codes than this offers the first ones; the others still copy on a tap.
 */
private const val MAX_CODE_ACTIONS = 31

/** One TalkBack action per code, named by its code when there is more than one. Shared by the reader and the editor. */
internal fun copyCodeActions(codes: List<String>, copy: (String) -> Unit): List<CustomAccessibilityAction> =
    codes.take(MAX_CODE_ACTIONS).map { code ->
        CustomAccessibilityAction(if (codes.size == 1) COPY_CODE else "$COPY_CODE: $code") { copy(code); true }
    }

/**
 * [onCode], after the focus is cleared: a selection in another text ends, as a tap outside it ends it, and does not
 * stay on screen next to the code that was copied.
 */
@Composable
internal fun rememberCodeCopy(onCode: (String) -> Unit): (String) -> Unit {
    val focus = LocalFocusManager.current
    val latest by rememberUpdatedState(onCode)
    return remember(focus) { { code -> focus.clearFocus(); latest(code) } }
}

/** What copying a code block gives: its text, without the line break that ends it. */
fun copiedCode(text: String): String = text.trimEnd('\n')

fun copiedCode(block: Block.Pre): String = copiedCode(block.text)

/**
 * A code block on its wash, with a copy button at its top right. The code has the width left of the button, so it
 * never runs under it. [tap] is the block's own tap, which the button's is not part of. The button is the block's
 * one TalkBack copy action. It leaves the focus where it is, so whoever is writing goes on writing.
 */
@Composable
internal fun CodeBlockFrame(code: String, onCopy: (String) -> Unit, tap: Modifier, content: @Composable () -> Unit) {
    val c = Zk.colors
    Box(Modifier.fillMaxWidth().background(c.wash, RoundedCornerShape(12.dp))) {
        Box(Modifier.fillMaxWidth().then(tap).padding(end = ZkDimens.control)) { content() }
        if (code.isNotBlank()) {
            DisableSelection {
                ZkIconButton(
                    ZkIcons.Copy,
                    COPY_CODE,
                    { onCopy(code) },
                    Modifier.align(Alignment.TopEnd),
                    look = ZkButtonLook.Plain,
                    iconSize = COPY_ICON,
                    tint = c.t3,
                )
            }
        }
    }
}

private const val MENTION_PREFIX = "@"
private val BLOCK_GAP = 10.dp
private val LIST_INDENT = 22.dp
private val COPY_ICON = 16.dp

/**
 * Reads [source] as Markdown, the web reader's subset, at the width it is given. Names and titles come
 * from [replica]; pictures and videos load with [credentials]. A long press selects, across its paragraphs;
 * a tap on code copies it.
 */
@Composable
fun Markdown(
    source: String,
    replica: Replica,
    credentials: Credentials?,
    links: MarkdownLinks,
    modifier: Modifier = Modifier,
    style: TextStyle = Zk.type.body,
) {
    val blocks = remember(source) { parseMarkdown(source) }
    SelectionContainer(modifier) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BLOCK_GAP)) {
            blocks.forEach { BlockView(it, style, replica, credentials, links) }
        }
    }
}

@Composable
private fun BlockView(block: Block, style: TextStyle, r: Replica, creds: Credentials?, links: MarkdownLinks) {
    val c = Zk.colors
    when (block) {
        is Block.Paragraph -> Inlines(block.children, style, r, creds, links)
        is Block.Heading -> Inlines(block.children, style.copy(fontWeight = FontWeight.SemiBold), r, creds, links)
        is Block.Bullets -> block.items.forEachIndexed { i, it ->
            ListItem("•", it, style, r, creds, links)
            Nested(block.nested.getOrNull(i).orEmpty(), style, r, creds, links)
        }
        is Block.Numbered -> block.items.forEachIndexed { i, it ->
            ListItem("${block.start + i}.", it, style, r, creds, links)
            Nested(block.nested.getOrNull(i).orEmpty(), style, r, creds, links)
        }
        is Block.Tasks -> block.items.forEach { task ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Checkbox(task.checked)
                Inlines(task.children, if (task.checked) style.copy(color = c.t3) else style, r, creds, links, Modifier.weight(1f))
            }
            Nested(task.nested, style, r, creds, links)
        }
        is Block.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(Modifier.width(2.dp).fillMaxHeight().background(c.line2))
            Spacer(Modifier.width(12.dp))
            Inlines(block.children, style.copy(color = c.t2), r, creds, links)
        }
        is Block.Pre -> {
            val code = copiedCode(block)
            val copy = rememberCodeCopy(links.onCode)
            CodeBlockFrame(code, links.onCode, Modifier.pointerInput(code) { onTapOnly({ true }) { copy(code) } }) {
                Box(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp)) {
                    BasicText(code, style = Zk.type.mono.copy(color = c.t1), softWrap = false)
                }
            }
        }
        Block.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(c.line))
        is Block.Table -> Table(block, style, r, creds, links)
    }
}

@Composable
private fun Table(table: Block.Table, style: TextStyle, r: Replica, creds: Credentials?, links: MarkdownLinks) {
    val rows = listOf(table.head) + table.rows
    val columns = table.align.size
    val c = Zk.colors
    val head = table.align.map { cellStyle(style, header = true, it) }
    val body = table.align.map { cellStyle(style, header = false, it) }
    val texts = if (drawnWhole(rows.size, columns)) null else remember(table, style, r.members, r.projects, r.issues, c.isDark) {
        rows.flatMapIndexed { y, row -> row.mapIndexed { x, cell -> cellText(cell, if (y == 0) head[x] else body[x], r, links, c) } }
    }
    TableLayout(rows.size, columns, texts) { at ->
        val x = at % columns
        val y = at / columns
        // One node per cell, also for an empty one, so the layout can count them.
        Box(Modifier.padding(cellPadding(x, columns))) {
            Inlines(rows[y][x], if (y == 0) head[x] else body[x], r, creds, links)
        }
    }
}

/** What [Inlines] draws for a cell's [nodes], or null when there is a picture in them. */
private fun cellText(nodes: List<Inline>, style: TextStyle, r: Replica, links: MarkdownLinks, c: ZkColors): CellText? {
    val runs = splitAtFiles(nodes)
    if (runs.any { it is Run.Media }) return null
    val text = annotate(runs.filterIsInstance<Run.Text>().flatMap { it.nodes }, r, links, c)
    // Measuring a text leaves out the style its links have when drawn, and a chip's makes the words wider.
    val styled = AnnotatedString.Builder(text.text).apply {
        text.spanStyles.forEach { addStyle(it.item, it.start, it.end) }
        text.getLinkAnnotations(0, text.length).forEach { link -> link.item.styles?.style?.let { addStyle(it, link.start, link.end) } }
    }
    return CellText(styled.toAnnotatedString(), style)
}

@Composable
internal fun cellStyle(style: TextStyle, header: Boolean, align: Align?): TextStyle {
    val textAlign = when (align) {
        Align.Center -> TextAlign.Center
        Align.Right -> TextAlign.End
        Align.Left, null -> TextAlign.Start
    }
    return if (header) style.copy(fontWeight = FontWeight.Medium, color = Zk.colors.t1, textAlign = textAlign) else style.copy(textAlign = textAlign)
}

/** What sits under a list item, one level in. */
@Composable
private fun Nested(blocks: List<Block>, style: TextStyle, r: Replica, creds: Credentials?, links: MarkdownLinks) {
    if (blocks.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(start = LIST_INDENT), verticalArrangement = Arrangement.spacedBy(BLOCK_GAP)) {
        blocks.forEach { BlockView(it, style, r, creds, links) }
    }
}

@Composable
internal fun Checkbox(checked: Boolean) {
    val c = Zk.colors
    Box(
        Modifier
            .padding(top = 3.dp)
            .size(18.dp)
            .then(if (checked) Modifier.background(c.ink, RoundedCornerShape(5.dp)) else Modifier.border(1.5.dp, c.t4, RoundedCornerShape(5.dp)))
            .semantics { contentDescription = if (checked) "Done" else "Not done" },
        contentAlignment = Alignment.Center,
    ) {
        if (checked) ZkIcon(ZkIcons.Check, tint = c.onInk, size = 13.dp)
    }
}

@Composable
private fun ListItem(marker: String, children: List<Inline>, style: TextStyle, r: Replica, creds: Credentials?, links: MarkdownLinks) {
    Row(Modifier.fillMaxWidth()) {
        // A selection copies the items, not their markers, as the web's does.
        DisableSelection { BasicText(marker, Modifier.width(LIST_INDENT), style = style.copy(color = Zk.colors.t3)) }
        Inlines(children, style, r, creds, links, Modifier.weight(1f))
    }
}

/** Text runs, with a picture or video taking its own line where the text names one. */
@Composable
private fun Inlines(
    nodes: List<Inline>,
    style: TextStyle,
    r: Replica,
    creds: Credentials?,
    links: MarkdownLinks,
    modifier: Modifier = Modifier,
) {
    val runs = remember(nodes) { splitAtFiles(nodes) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BLOCK_GAP)) {
        runs.forEach { run ->
            when (run) {
                is Run.Text -> CodeTapText(
                    annotated(run.nodes, r, links),
                    if (style.color == Color.Unspecified) style.copy(color = Zk.colors.t1) else style,
                    links.onCode,
                    // Text aligned to anything but the start needs the whole width to align in.
                    if (style.textAlign == TextAlign.Center || style.textAlign == TextAlign.End) Modifier.fillMaxWidth() else Modifier,
                )
                is Run.Media -> {
                    val file = r.files[run.node.id]
                    if (file != null && mediaKind(file) == null) {
                        // Not something a page shows: it is offered, whatever the text called it.
                        ZkText(file.name, style = Zk.type.body, color = Zk.colors.t1)
                    } else {
                        FileMedia(file, run.node.alt, creds, links.onPicture)
                    }
                }
            }
        }
    }
}

/**
 * A run of text whose inline codes copy on a tap. The tap is taken only as it ends, and only when it was short and
 * still: the press stays the selection's, so a long press on code still selects, and a drag still scrolls.
 * The codes' wash is drawn behind the text, not as a span background, so that a selection's highlight shows on it.
 */
@Composable
private fun CodeTapText(text: AnnotatedString, style: TextStyle, onCode: (String) -> Unit, modifier: Modifier) {
    val codes = remember(text) { text.getStringAnnotations(CODE_TAG, 0, text.length) }
    val washed = remember(text) { codes + text.getStringAnnotations(LINKED_CODE_TAG, 0, text.length) }
    if (washed.isEmpty()) {
        BasicText(text, modifier, style = style)
        return
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val copy = rememberCodeCopy(onCode)
    val wash = Zk.colors.wash
    BasicText(
        text,
        modifier
            .drawBehind {
                val l = layout ?: return@drawBehind
                for (code in washed) codeBoxes(l, code.start, code.end).forEach { drawRect(wash, it.topLeft, it.size) }
            }
            .pointerInput(codes) {
                var hit: String? = null
                onTapOnly({ at -> hit = codeAt(layout, codes, at); hit != null }) { hit?.let(copy) }
            }
            .semantics {
                // Each code is an action; the text itself is still read as it is.
                customActions = copyCodeActions(codes.map { it.item }, copy)
            },
        style = style,
        onTextLayout = { layout = it },
    )
}

/**
 * The wash of a code from [start] to [end], one box per line it is on: from the leftmost to the rightmost edge of
 * its drawn characters there, whatever the text's direction, and the line's full height. The space where it wraps
 * is not drawn, as a span background did not draw it.
 */
private fun codeBoxes(layout: TextLayoutResult, start: Int, end: Int): List<Rect> {
    val length = layout.layoutInput.text.length
    if (start >= end || end > length) return emptyList()
    val boxes = mutableListOf<Rect>()
    for (line in layout.getLineForOffset(start)..layout.getLineForOffset(end - 1)) {
        val from = maxOf(start, layout.getLineStart(line))
        val to = minOf(end, layout.getLineEnd(line, visibleEnd = true))
        if (to <= from) continue
        var left = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        for (i in from until to) {
            val box = layout.getBoundingBox(i)
            left = minOf(left, box.left)
            right = maxOf(right, box.right)
        }
        boxes += Rect(left, layout.getLineTop(line), right, layout.getLineBottom(line))
    }
    return boxes
}

/** The code a touch at [at] is on, testing each drawn character's box so the space after a line is not a hit. */
private fun codeAt(layout: TextLayoutResult?, codes: List<AnnotatedString.Range<String>>, at: Offset): String? {
    if (layout == null) return null
    val length = layout.layoutInput.text.length
    for (code in codes) {
        for (i in code.start until minOf(code.end, length)) {
            val box = layout.getBoundingBox(i)
            if (at.x >= box.left && at.x < box.right && at.y >= box.top && at.y < box.bottom) return code.item
        }
    }
    return null
}

/**
 * Calls [onTap] for a touch that [starts] accepts at its first point and that ends as a tap: one finger, short, and
 * never moved past the touch slop, even if it comes back. Nothing else is consumed, so the press, a long press, a
 * drag and a pinch still go where they went.
 */
internal suspend fun PointerInputScope.onTapOnly(starts: (Offset) -> Boolean, onTap: () -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!starts(down.position)) return@awaitEachGesture
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            // A second finger off this element is not in the changes; the platform event still counts it.
            if ((event.motionEvent?.pointerCount ?: event.changes.size) > 1) return@awaitEachGesture
            val finger = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (finger.isConsumed) return@awaitEachGesture
            if ((finger.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
            if (!finger.pressed) {
                if (finger.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                    finger.consume()
                    onTap()
                }
                return@awaitEachGesture
            }
        }
    }
}

private sealed interface Run {
    data class Text(val nodes: List<Inline>) : Run
    data class Media(val node: Inline.File) : Run
}

private fun splitAtFiles(nodes: List<Inline>): List<Run> {
    val out = mutableListOf<Run>()
    var pending = mutableListOf<Inline>()
    fun flush() {
        if (pending.any { it !is Inline.Br && !(it is Inline.Text && it.text.isBlank()) }) out += Run.Text(pending)
        pending = mutableListOf()
    }
    for (n in nodes) {
        if (n is Inline.File) {
            flush()
            out += Run.Media(n)
        } else {
            pending += n
        }
    }
    flush()
    return out
}

@Composable
private fun annotated(nodes: List<Inline>, r: Replica, links: MarkdownLinks): AnnotatedString {
    val c = Zk.colors
    return remember(nodes, r.members, r.projects, r.issues, c.isDark) { annotate(nodes, r, links, c) }
}

private fun annotate(nodes: List<Inline>, r: Replica, links: MarkdownLinks, c: ZkColors): AnnotatedString {
    val linkStyle = TextLinkStyles(SpanStyle(color = c.t1, textDecoration = TextDecoration.Underline))
    val chip = SpanStyle(fontWeight = FontWeight.Medium, background = c.wash)
    // Its wash is drawn by [CodeTapText], behind the selection.
    val code = SpanStyle(fontFamily = FontFamily.Monospace)
    return buildAnnotatedString {
        // A code inside a link's label keeps its wash, but the tap is the link's.
        fun emit(list: List<Inline>, inLink: Boolean = false) {
            for (n in list) when (n) {
                is Inline.Text -> append(n.text)
                Inline.Br -> append('\n')
                is Inline.Strong -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { emit(n.children, inLink) }
                is Inline.Em -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { emit(n.children, inLink) }
                is Inline.Code -> withStyle(code) { withAnnotation(if (inLink) LINKED_CODE_TAG else CODE_TAG, n.text) { append(n.text) } }
                is Inline.Link -> withLink(LinkAnnotation.Clickable("url", linkStyle) { links.onUrl(n.href) }) { emit(n.children, inLink = true) }
                is Inline.Mention -> mention(n.id, r, links, chip)
                is Inline.IssueRef -> {
                    val known = r.issues[n.key]
                    if (known == null) append(n.key)
                    else withLink(LinkAnnotation.Clickable("issue", TextLinkStyles(chip)) { links.onIssue(n.key) }) { append(" ${n.key} ") }
                }
                is Inline.File -> Unit
            }
        }
        emit(nodes)
    }
}

private fun AnnotatedString.Builder.mention(id: String, r: Replica, links: MarkdownLinks, chip: SpanStyle) {
    val member = r.members[id]
    val project = r.projects[id]
    when {
        member != null -> withLink(LinkAnnotation.Clickable("member", TextLinkStyles(chip)) { links.onMember(id) }) {
            append(" $MENTION_PREFIX${member.short} ")
        }
        project != null -> withLink(LinkAnnotation.Clickable("project", TextLinkStyles(chip)) { links.onProject(id) }) {
            append(" ${project.name} ")
        }
        else -> append("$MENTION_PREFIX$id")
    }
}
