package com.uesteibar.zirkular.ui.markdown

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
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.mediaKind
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.files.FileMedia
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk

/** Where a tap in a text goes. The reader only reports it; the screen decides the route. */
class MarkdownLinks(
    val onMember: (String) -> Unit,
    val onProject: (String) -> Unit,
    val onIssue: (String) -> Unit,
    val onUrl: (String) -> Unit,
    val onPicture: (IssueFile) -> Unit,
)

private const val MENTION_PREFIX = "@"
private val BLOCK_GAP = 10.dp
private val LIST_INDENT = 22.dp
private val CELL_GAP = 16.dp
private val CELL_PAD = 5.dp
private val CELL_MIN = 24.dp
private val CELL_MAX = 240.dp

/**
 * Reads [source] as Markdown, the web reader's subset, at the width it is given. Names and titles come
 * from [replica]; pictures and videos load with [credentials].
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
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BLOCK_GAP)) {
        blocks.forEach { BlockView(it, style, replica, credentials, links) }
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
        is Block.Pre -> Box(
            Modifier.fillMaxWidth().background(c.wash, RoundedCornerShape(12.dp)).horizontalScroll(rememberScrollState()).padding(12.dp),
        ) {
            BasicText(block.text.trimEnd('\n'), style = Zk.type.mono.copy(color = c.t1), softWrap = false)
        }
        Block.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(c.line))
        is Block.Table -> Table(block, style, r, creds, links)
    }
}

/**
 * A table takes its own width and scrolls sideways when that is wider than the text. A column is as wide as
 * its longest cell, between [CELL_MIN] and [CELL_MAX], so none is squeezed to a few letters a line.
 */
@Composable
private fun Table(table: Block.Table, style: TextStyle, r: Replica, creds: Credentials?, links: MarkdownLinks) {
    val c = Zk.colors
    val rows = listOf(table.head) + table.rows
    val columns = table.align.size
    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Layout(
            content = {
                rows.forEachIndexed { y, row ->
                    val rowStyle = if (y == 0) style.copy(fontWeight = FontWeight.Medium, color = c.t1) else style
                    row.forEachIndexed { x, cell ->
                        val align = when (table.align[x]) {
                            Align.Center -> TextAlign.Center
                            Align.Right -> TextAlign.End
                            Align.Left, null -> TextAlign.Start
                        }
                        // One node per cell, also for an empty one, so the layout can count them.
                        Box(Modifier.padding(end = if (x == columns - 1) 0.dp else CELL_GAP, top = CELL_PAD, bottom = CELL_PAD)) {
                            Inlines(cell, rowStyle.copy(textAlign = align), r, creds, links)
                        }
                    }
                }
                // A hairline under every row but the last, the header's a step darker.
                repeat(rows.size - 1) { y -> Box(Modifier.height(1.dp).background(if (y == 0) c.line2 else c.line)) }
            },
        ) { measurables, _ ->
            val cells = measurables.take(rows.size * columns)
            val rules = measurables.drop(cells.size)
            val widths = List(columns) { x ->
                val gap = if (x == columns - 1) 0 else CELL_GAP.roundToPx()
                val widest = rows.indices.maxOf { y -> cells[y * columns + x].maxIntrinsicWidth(Constraints.Infinity) }
                widest.coerceIn(CELL_MIN.roundToPx() + gap, CELL_MAX.roundToPx() + gap)
            }
            val placed = cells.mapIndexed { i, cell -> cell.measure(Constraints.fixedWidth(widths[i % columns])) }.chunked(columns)
            val width = widths.sum()
            val lines = rules.map { it.measure(Constraints.fixedWidth(width)) }
            val heights = placed.map { row -> row.maxOf { it.height } }
            layout(width, heights.sum() + lines.sumOf { it.height }) {
                var y = 0
                placed.forEachIndexed { i, row ->
                    var x = 0
                    row.forEachIndexed { column, cell ->
                        cell.place(x, y)
                        x += widths[column]
                    }
                    y += heights[i]
                    lines.getOrNull(i)?.let {
                        it.place(0, y)
                        y += it.height
                    }
                }
            }
        }
    }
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
        BasicText(marker, Modifier.width(LIST_INDENT), style = style.copy(color = Zk.colors.t3))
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
                is Run.Text -> BasicText(
                    annotated(run.nodes, r, links),
                    // Text aligned to anything but the start needs the whole width to align in.
                    if (style.textAlign == TextAlign.Center || style.textAlign == TextAlign.End) Modifier.fillMaxWidth() else Modifier,
                    style = if (style.color == Color.Unspecified) style.copy(color = Zk.colors.t1) else style,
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
    val linkStyle = TextLinkStyles(SpanStyle(color = c.t1, textDecoration = TextDecoration.Underline))
    val chip = SpanStyle(fontWeight = FontWeight.Medium, background = c.wash)
    val code = SpanStyle(fontFamily = FontFamily.Monospace, background = c.wash)
    return remember(nodes, r.members, r.projects, r.issues, c.isDark) {
        buildAnnotatedString {
            fun emit(list: List<Inline>) {
                for (n in list) when (n) {
                    is Inline.Text -> append(n.text)
                    Inline.Br -> append('\n')
                    is Inline.Strong -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { emit(n.children) }
                    is Inline.Em -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { emit(n.children) }
                    is Inline.Code -> withStyle(code) { append(n.text) }
                    is Inline.Link -> withLink(LinkAnnotation.Clickable("url", linkStyle) { links.onUrl(n.href) }) { emit(n.children) }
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
