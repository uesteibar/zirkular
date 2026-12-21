@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.uesteibar.zirkular.ui.editor

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.uesteibar.zirkular.replica.Replica

private const val NEWLINE = '\n'
private const val PICTURE_LABEL = "Picture"
private const val MENTION_PREFIX = "@"

/**
 * What the keyboard may do to one block's field. Enter and Backspace at the start are not text edits
 * here: they change the document, so they are undone in the field and handed to the [editor].
 */
internal class BlockInput(
    private val id: Long,
    private val kind: BlockKind,
    private val editor: EditorState,
) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (changes.changeCount == 1) {
            val now = changes.getRange(0)
            val was = changes.getOriginalRange(0)
            val inserted = if (now.length == 1) asCharSequence()[now.start] else null
            if (inserted == NEWLINE && was.length == 0) {
                val at = now.start - LEAD.length
                revertAllChanges()
                editor.requestEnter(id, at)
                return
            }
            val atStart = was.start == 0 && was.end == LEAD.length && now.length == 0 && originalSelection.collapsed
            if (atStart) {
                revertAllChanges()
                editor.requestBackspace(id)
                return
            }
        }
        if (kind != BlockKind.Paragraph && kind != BlockKind.Code) {
            // A pasted line break would end the item in Markdown: keep it on one line.
            for (i in 0 until length) if (asCharSequence()[i] == NEWLINE) replace(i, i + 1, " ")
        }
        if (length == 0 || asCharSequence()[0] != FIELD_LEAD) replace(0, 0, LEAD)
        if (selection.min < LEAD.length) selection = TextRange(maxOf(selection.start, LEAD.length), maxOf(selection.end, LEAD.length))
    }
}

/** Colours the inline forms need, taken from the theme by the caller. */
internal data class InlineLook(val chipBackground: Color, val codeBackground: Color)

private class Rewrite(val start: Int, val end: Int, val label: String? = null, val chip: Boolean = false)

/**
 * What is drawn for a block's raw text: the Markdown marks are hidden and what they make is styled, a mention
 * is one chip of its name. The raw text is what is kept; the caret maps through the hidden and replaced parts.
 * [replicaOf] gives the newest replica: the field keeps one transformation while it lives, because a new one
 * restarts the keyboard's input session, and that can close the keyboard while the writer types (ZIR-113).
 */
internal class BlockOutput(
    private val kind: BlockKind,
    private val look: InlineLook,
    private val replicaOf: () -> Replica,
) : OutputTransformation {
    private val chip = SpanStyle(fontWeight = FontWeight.Medium, background = look.chipBackground)
    private val code = SpanStyle(fontFamily = FontFamily.Monospace, background = look.codeBackground)

    override fun TextFieldBuffer.transformOutput() {
        if (kind == BlockKind.Code || length == 0) return
        val replica = replicaOf()
        val text = asCharSequence().toString()
        val base = if (text.startsWith(LEAD)) LEAD.length else 0
        val spans = scanInline(text.substring(base))
        val edits = mutableListOf<Rewrite>()
        for (s in spans) {
            val from = base + s.start
            val to = base + s.end
            when (s.kind) {
                SpanKind.Strong -> style(SpanStyle(fontWeight = FontWeight.SemiBold), from + s.open, to - s.close)
                SpanKind.Em -> style(SpanStyle(fontStyle = FontStyle.Italic), from + s.open, to - s.close)
                SpanKind.Code -> style(code, from + s.open, to - s.close)
                SpanKind.Link -> style(SpanStyle(textDecoration = TextDecoration.Underline), from + s.open, to - s.close)
                SpanKind.Url -> style(SpanStyle(textDecoration = TextDecoration.Underline), from, to)
                SpanKind.Issue -> if (replica.issues.containsKey(s.value)) style(chip, from, to)
                SpanKind.Mention -> mentionLabel(replica, s.value)?.let { edits += Rewrite(from, to, it, chip = true) }
                SpanKind.File -> edits += Rewrite(from, to, s.value.ifBlank { PICTURE_LABEL }, chip = true)
            }
            if (s.kind in MARKED) {
                edits += Rewrite(from, from + s.open)
                edits += Rewrite(to - s.close, to)
            }
        }
        // Back to front, so that the places still to come are the places they were.
        for (e in edits.sortedByDescending { it.start }) {
            if (e.label == null) {
                replace(e.start, e.end, "")
            } else {
                replace(e.start, e.end, e.label)
                addStyle(chip, e.start, e.start + e.label.length)
            }
        }
    }

    private fun TextFieldBuffer.style(style: SpanStyle, from: Int, to: Int) {
        if (to > from) addStyle(style, from, to)
    }

    private fun mentionLabel(replica: Replica, id: String): String? {
        replica.members[id]?.let { return "$MENTION_PREFIX${it.short}" }
        replica.projects[id]?.let { return it.name }
        return null
    }

    private companion object {
        val MARKED = setOf(SpanKind.Strong, SpanKind.Em, SpanKind.Code, SpanKind.Link)
    }
}
