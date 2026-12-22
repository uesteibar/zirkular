package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.theme.Zk

private val GLYPH = 14.sp
private val GLYPH_SLOT = 18.sp
private val CHIP_HEIGHT = 18.sp
private val CHIP_PAD = 7.dp
private val CHIP_GAP = 5.dp
private val LABEL_DOT = 6.dp

/** Covers the rounding between pixels and sp. */
private val CHIP_SLACK = 1.dp

/** Kept beside a chip as wide as the sentence, so the time stays on its line. */
private val TIME_ROOM = 48.dp

/** Stands for a picture in the text: read aloud as nothing, and never apart from the word after it. */
private const val SILENT = "\u2060"

private val STATUS_OF = IssueStatus.entries.associateBy { it.wire }

/**
 * [parts] as one text that wraps like any other, with glyphs, avatars and chips in it, then how long ago [at] was.
 * People, issues and pull requests open where they lead. Read aloud it is the sentence of the parts.
 */
@Composable
internal fun SentenceText(parts: List<Part>, at: Long?, ctx: IssueContext, modifier: Modifier = Modifier) {
    val time = at?.let { rel(it, ctx.now) }
    // Only a chip needs the width of the line, to know where to cut its text.
    if (parts.any { it.isChip }) {
        BoxWithConstraints(modifier) { Flow(parts, time, ctx, chipRoom = maxWidth - TIME_ROOM) }
    } else {
        Flow(parts, time, ctx, chipRoom = 0.dp, modifier)
    }
}

private val Part.isChip get() = this is Part.Label || (this is Part.Issue && title != null)

@Composable
private fun Flow(parts: List<Part>, time: String?, ctx: IssueContext, chipRoom: Dp, modifier: Modifier = Modifier) {
    val c = Zk.colors
    val nav by rememberUpdatedState(ctx.nav)
    val strong = SpanStyle(color = c.t1, fontWeight = FontWeight.Medium)
    val named = SpanStyle(color = c.t2)
    val text = remember(parts, time, c.isDark) {
        buildAnnotatedString {
            fun link(opens: () -> Unit, block: AnnotatedString.Builder.() -> Unit) =
                withLink(LinkAnnotation.Clickable("opens", TextLinkStyles(strong)) { opens() }) { block() }
            parts.forEachIndexed { i, part ->
                when (part) {
                    is Part.Quiet -> append(part.text)
                    is Part.Value -> withStyle(strong) { append(part.text) }
                    is Part.Name -> withStyle(named) { append(part.text) }
                    is Part.Edit -> withStyle(SpanStyle(color = c.t1, textDecoration = TextDecoration.Underline)) { append(part.text) }
                    is Part.Actor -> link({ nav.member(part.id) }) { append(part.text) }
                    is Part.Url -> link({ nav.url(part.url) }) { append(part.text) }
                    is Part.Person -> link({ nav.member(part.id) }) {
                        appendInlineContent(slot(i), SILENT)
                        append(part.text)
                    }
                    is Part.Status -> {
                        appendInlineContent(slot(i), SILENT)
                        if (part.isNew) withStyle(strong) { append(part.text) } else append(part.text)
                    }
                    is Part.Label -> appendInlineContent(slot(i), part.text)
                    is Part.Issue -> link({ nav.issue(part.key) }) {
                        if (part.title == null) append(part.key) else appendInlineContent(slot(i), part.text)
                    }
                }
            }
            if (time != null) append(" ·$NBSP$time")
        }
    }
    BasicText(text, modifier, style = Zk.type.secondary.copy(color = c.t3), inlineContent = inlineOf(parts, ctx.r, chipRoom))
}

private fun slot(part: Int) = "part$part"

/** What stands in the text for each part that is more than words. */
@Composable
private fun inlineOf(parts: List<Part>, r: Replica, chipRoom: Dp): Map<String, InlineTextContent> {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // The widest weight a chip draws, so its text is never cut for want of a pixel.
    val chipStyle = Zk.type.caption.copy(fontWeight = FontWeight.Medium)
    return remember(parts, r.members, r.issues, chipRoom, density) {
        fun chipWidth(words: String, rest: Dp): TextUnit = with(density) {
            val width = measurer.measure(words, chipStyle, maxLines = 1).size.width.toDp() + CHIP_SLACK
            min(width + rest + CHIP_PAD * 2, chipRoom).toSp()
        }
        buildMap {
            parts.forEachIndexed { i, part ->
                val content = when (part) {
                    is Part.Status -> inline(GLYPH_SLOT) { Glyph(part.wire) }
                    is Part.Person -> r.members[part.id]?.let { member -> inline(GLYPH_SLOT) { ZkAvatar(member, size = glyphSize()) } }
                        ?: inline(GLYPH_SLOT) {}
                    is Part.Label -> inline(chipWidth(part.text, LABEL_DOT + CHIP_GAP), CHIP_HEIGHT) { LabelChip(part.text) }
                    is Part.Issue -> part.title?.let { title ->
                        val status = r.issues[part.key]?.status
                        inline(chipWidth("${part.key} $title", with(density) { GLYPH.toDp() } + CHIP_GAP), CHIP_HEIGHT) { IssueChip(part.key, title, status) }
                    }
                    else -> null
                }
                if (content != null) put(slot(i), content)
            }
        }
    }
}

private fun inline(width: TextUnit, height: TextUnit = GLYPH, content: @Composable () -> Unit) =
    InlineTextContent(Placeholder(width, height, PlaceholderVerticalAlign.TextCenter)) {
        // The text already says it.
        Box(Modifier.clearAndSetSemantics {}, contentAlignment = Alignment.CenterStart) { content() }
    }

@Composable
private fun glyphSize(): Dp = with(LocalDensity.current) { GLYPH.toDp() }

@Composable
private fun Glyph(status: String?) {
    STATUS_OF[status]?.let { StatusGlyph(it, size = glyphSize()) }
}

@Composable
private fun LabelChip(label: String) {
    val c = Zk.colors
    Row(
        Modifier.fillMaxSize().border(1.dp, c.line2, CircleShape).padding(horizontal = CHIP_PAD),
        horizontalArrangement = Arrangement.spacedBy(CHIP_GAP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(LABEL_DOT).background(c.t4, CircleShape))
        ZkText(label, style = Zk.type.caption, color = c.t2)
    }
}

/** An issue as the web shows it in a sentence: where it stands, its key and its title, cut to fit. */
@Composable
private fun IssueChip(key: String, title: String, status: String?) {
    val c = Zk.colors
    val words = remember(key, title, c.isDark) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = c.t3, fontWeight = FontWeight.Medium)) { append(key) }
            append(" ")
            append(title)
        }
    }
    Row(
        Modifier.fillMaxSize().border(1.dp, c.line2, RoundedCornerShape(6.dp)).padding(horizontal = CHIP_PAD),
        horizontalArrangement = Arrangement.spacedBy(CHIP_GAP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(status)
        BasicText(
            words,
            style = Zk.type.caption.copy(color = c.t2),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
