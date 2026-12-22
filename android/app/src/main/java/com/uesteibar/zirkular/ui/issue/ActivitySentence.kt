package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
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

/** Read aloud as nothing, and no line breaks beside it. */
private const val JOINER = "\u2060"

/** A picture that stays with the word after it: the text it stands for is not part of how lines break, so it takes one more. */
private fun AnnotatedString.Builder.picture(id: String) {
    appendInlineContent(id, JOINER)
    append(JOINER)
}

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

private val Part.isInline get() = isChip || this is Part.Status || this is Part.Person
private val Part.isChip get() = this is Part.Label || (this is Part.Issue && title != null)

@Composable
private fun Flow(parts: List<Part>, time: String?, ctx: IssueContext, chipRoom: Dp, modifier: Modifier = Modifier) {
    val c = Zk.colors
    val nav by rememberUpdatedState(ctx.nav)
    val strong = SpanStyle(color = c.t1, fontWeight = FontWeight.Medium)
    val named = SpanStyle(color = c.t2)
    val links = remember(parts, time, c.isDark) { mutableListOf<TextLink>() }
    val text = remember(links) {
        buildAnnotatedString {
            fun link(opens: () -> Unit, block: AnnotatedString.Builder.() -> Unit) {
                val start = length
                withStyle(strong) { block() }
                links += TextLink(start, length, opens)
            }
            parts.forEachIndexed { i, part ->
                when (part) {
                    is Part.Quiet -> append(part.text)
                    is Part.Value -> withStyle(strong) { append(part.text) }
                    is Part.Name -> withStyle(named) { append(part.text) }
                    is Part.Edit -> withStyle(SpanStyle(color = c.t1, textDecoration = TextDecoration.Underline)) { append(part.text) }
                    is Part.Actor -> link({ nav.member(part.id) }) { append(part.text) }
                    is Part.Url -> link({ nav.url(part.url) }) { append(part.text) }
                    is Part.Person -> link({ nav.member(part.id) }) {
                        picture(slot(i))
                        append(part.text)
                    }
                    is Part.Status -> {
                        picture(slot(i))
                        if (part.isNew) withStyle(strong) { append(part.text) } else append(part.text)
                    }
                    is Part.Label -> appendInlineContent(slot(i), part.text)
                    is Part.Issue -> link({ nav.issue(part.key) }) {
                        if (part.title == null) append(part.key) else appendInlineContent(slot(i), part.text)
                    }
                }
            }
            if (time != null) append("$DOT$time")
        }
    }
    val placed = remember { PlacedText() }
    BasicText(
        text,
        modifier.opensLinks(text, links, placed),
        style = Zk.type.secondary.copy(color = c.t3),
        inlineContent = if (parts.any { it.isInline }) inlineOf(parts, ctx.r, chipRoom) else emptyMap(),
        onTextLayout = { placed.layout = it },
    )
}

/** Words of a sentence that open something. */
private class TextLink(val start: Int, val end: Int, val open: () -> Unit)

private class PlacedText {
    var layout: TextLayoutResult? = null
}

/**
 * Opens the link under a tap, and tells TalkBack about the links of the text. A `LinkAnnotation` in the drawn text
 * would do both, but gives each link a layer of its own: with a long history, that halves the speed of the page.
 */
private fun Modifier.opensLinks(text: AnnotatedString, links: List<TextLink>, placed: PlacedText): Modifier =
    if (links.isEmpty()) this
    else semantics {
        this.text = buildAnnotatedString {
            append(text)
            links.forEach { link -> addLink(LinkAnnotation.Clickable("opens") { link.open() }, link.start, link.end) }
        }
    }.pointerInput(links) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val layout = placed.layout ?: return@awaitEachGesture
            if (down.position.x > layout.getLineRight(layout.getLineForVerticalPosition(down.position.y))) return@awaitEachGesture
            // The end counts too: the right half of a chip or of a last letter is nearer to it than to the start.
            val at = layout.getOffsetForPosition(down.position)
            val link = links.firstOrNull { at in it.start..it.end } ?: return@awaitEachGesture
            down.consume()
            waitForUpOrCancellation()?.let {
                it.consume()
                link.open()
            }
        }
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
