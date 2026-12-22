package com.uesteibar.zirkular.ui.pulse

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.roundToIntRect
import com.uesteibar.zirkular.pulse.Spoken
import com.uesteibar.zirkular.pulse.SpokenMark

/** No line ends here. A picture has no letters, so a line could end on either side of it. */
private const val WORD_JOINER = '\u2060'
private const val PICTURE = '\uFFFD'

/** The height of a capital in Geist, in ems. A picture sits on its middle, where the eye puts the middle of a line. */
private const val CAPITAL_EM = 0.71f

private val TapMargin = 3.dp
private val TapCorner = 7.dp

private class SentenceTap(val start: Int, val end: Int, val name: String, val action: String, val onClick: () -> Unit)

/**
 * A sentence with pictures between its words, and words that answer a tap. All of it is one text,
 * so a long title or a large font wraps as any sentence does.
 */
internal class SentenceText {
    private val text = AnnotatedString.Builder()
    private val taps = mutableListOf<SentenceTap>()
    val pictures = mutableMapOf<String, InlineTextContent>()

    fun words(words: String, style: SpanStyle = SpanStyle()) {
        text.withStyle(style) { append(words) }
    }

    /** A picture [widthEm] wide, on the middle of the letters beside it. */
    fun picture(id: String, widthEm: Float, content: @Composable () -> Unit) {
        text.appendInlineContent(id, PICTURE.toString())
        pictures[id] = InlineTextContent(Placeholder(widthEm.em, CAPITAL_EM.em, PlaceholderVerticalAlign.AboveBaseline)) {
            Box(Modifier.fillMaxSize().wrapContentSize(Alignment.CenterStart, unbounded = true)) { content() }
        }
    }

    /** Keeps what comes next on the line of what came before. */
    fun joined() {
        text.append(WORD_JOINER)
    }

    /** What [said] adds answers a tap, and a screen reader calls it [name]. */
    fun tap(name: String, action: String, onClick: () -> Unit, said: SentenceText.() -> Unit) {
        val start = text.length
        said()
        taps += SentenceTap(start, text.length, name, action, onClick)
    }

    /** A sentence of the server, whose marks [marked] writes. */
    fun say(spoken: Spoken, marked: SentenceText.(mark: SpokenMark, words: String) -> Unit) {
        var at = 0
        for (mark in spoken.marks) {
            words(spoken.text.substring(at, mark.start))
            marked(mark, spoken.text.substring(mark.start, mark.end))
            at = mark.end
        }
        words(spoken.text.substring(at))
    }

    @Composable
    fun Draw(style: TextStyle, modifier: Modifier) {
        val drawn = text.toAnnotatedString()
        val aloud = remember(drawn) { drawn.text.filter { it != PICTURE && it != WORD_JOINER } }
        val margin = with(LocalDensity.current) { TapMargin.toPx() }
        var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
        val areas = remember(drawn, layout, margin) {
            layout?.takeIf { it.layoutInput.text == drawn }?.let { placed -> taps.map { TapArea(placed.linesOf(it.start, it.end, margin)) } }.orEmpty()
        }
        Box(modifier) {
            // The colour of a press goes behind the words. What answers the press goes over them:
            // a screen reader does not find what lies under a text.
            areas.forEach { Box(it.modifier().indication(it.presses, LocalIndication.current)) }
            BasicText(
                drawn,
                Modifier.clearAndSetSemantics { contentDescription = aloud },
                style = style,
                inlineContent = pictures,
                onTextLayout = { layout = it },
            )
            areas.zip(taps) { area, tap ->
                Box(
                    area.modifier()
                        .clickable(area.presses, indication = null, role = Role.Button, onClickLabel = tap.action, onClick = tap.onClick)
                        .semantics { contentDescription = tap.name },
                )
            }
        }
    }
}

@Composable
internal fun Sentence(style: TextStyle, modifier: Modifier = Modifier, said: SentenceText.() -> Unit) =
    SentenceText().apply(said).Draw(style, modifier)

/** The place of some words that answer a tap: [lines] has a rectangle for each line they have a part of. */
private class TapArea(lines: List<Rect>) {
    val presses = MutableInteractionSource()
    private val box = lines.reduce { a, b -> Rect(minOf(a.left, b.left), a.top, maxOf(a.right, b.right), b.bottom) }.roundToIntRect()
    private val shape = LinesShape(lines.map { it.translate(-box.left.toFloat(), -box.top.toFloat()) })

    /** Puts something there without making the text any larger. */
    fun modifier() = Modifier
        .layout { measurable, _ ->
            val area = measurable.measure(Constraints.fixed(box.width, box.height))
            layout(0, 0) { area.place(box.topLeft) }
        }
        .clip(shape)
}

/** Where the text from [start] to [end] is: one rectangle in each line it has a part of. */
private fun TextLayoutResult.linesOf(start: Int, end: Int, margin: Float): List<Rect> =
    (getLineForOffset(start)..getLineForOffset(end - 1)).map { line ->
        val left = if (start <= getLineStart(line)) getLineLeft(line) else getHorizontalPosition(start, usePrimaryDirection = true)
        // The offset where a line ends is already the start of the next one.
        val right = if (end >= getLineEnd(line, visibleEnd = true)) getLineRight(line) else getHorizontalPosition(end, usePrimaryDirection = true)
        Rect(left - margin, getLineTop(line), right + margin, getLineBottom(line))
    }

private class LinesShape(private val lines: List<Rect>) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val corner = CornerRadius(with(density) { TapCorner.toPx() })
        return Outline.Generic(Path().apply { lines.forEach { addRoundRect(RoundRect(it, corner)) } })
    }
}
