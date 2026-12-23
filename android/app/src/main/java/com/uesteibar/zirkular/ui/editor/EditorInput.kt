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

internal data class BlockEdit(val start: Int, val end: Int, val label: String? = null, val chip: Boolean = false)

/**
 * The blank that leads a mention's drawn label, where the editor draws the member's avatar or the
 * project's icon. Six no-break spaces are 1.5 em (24 sp at the 16 sp body): 4 dp of padding, a
 * 16 dp avatar and 4 dp before the name, and the slot never breaks away from the name.
 */
internal const val ATOM_SLOT = "\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0"

internal enum class ChipTargetKind { Issue, Member, Project, Url }

/** What a tap may follow in a block's visual text, a chip or a link: [start] and [end] are offsets after the Markdown marks are hidden and mentions replaced. */
internal data class ChipTarget(val kind: ChipTargetKind, val value: String, val start: Int, val end: Int)

internal data class BlockPlan(
    val spans: List<InlineSpan>,
    val edits: List<BlockEdit>,
    val targets: List<ChipTarget>,
) {
    companion object {
        val EMPTY = BlockPlan(emptyList(), emptyList(), emptyList())
    }
}

private data class PendingTarget(val kind: ChipTargetKind, val value: String, val start: Int, val length: Int)

/** The addresses a device can open by itself. A relative link stays text to edit. */
private val OPENABLE_URL = Regex("^(https?://|mailto:)", RegexOption.IGNORE_CASE)

private val MARKED = setOf(SpanKind.Strong, SpanKind.Em, SpanKind.Code, SpanKind.Link)

/**
 * What drawing a block's raw text (without the field's invisible lead) does: the hidden marks and replaced
 * mentions, and the chips and links a tap may follow, at their positions in the drawn text. Unknown issue keys and
 * mention ids stay plain text and are not chips. Links come after the chips: a tap on a chip inside a link's
 * label is the chip's.
 */
internal fun planBlock(kind: BlockKind, raw: String, replica: Replica): BlockPlan {
    if (kind == BlockKind.Code) return BlockPlan.EMPTY
    val spans = scanInline(raw)
    val edits = mutableListOf<BlockEdit>()
    val pending = mutableListOf<PendingTarget>()
    for (s in spans) {
        when (s.kind) {
            SpanKind.Mention -> {
                val member = replica.members[s.value]
                val project = replica.projects[s.value]
                val label = when {
                    member != null -> ATOM_SLOT + member.short
                    project != null -> ATOM_SLOT + project.name
                    else -> null
                }
                if (label != null) {
                    edits += BlockEdit(s.start, s.end, label, chip = true)
                    val target = if (member != null) ChipTargetKind.Member else ChipTargetKind.Project
                    pending += PendingTarget(target, s.value, s.start, label.length)
                }
            }
            SpanKind.File -> edits += BlockEdit(s.start, s.end, s.value.ifBlank { PICTURE_LABEL }, chip = true)
            SpanKind.Issue -> if (replica.issues.containsKey(s.value)) {
                pending += PendingTarget(ChipTargetKind.Issue, s.value, s.start, s.end - s.start)
            }
            else -> Unit
        }
        if (s.kind in MARKED) {
            edits += BlockEdit(s.start, s.start + s.open)
            edits += BlockEdit(s.end - s.close, s.end)
        }
    }
    val ordered = edits.sortedBy { it.end }
    fun visual(p: Int): Int {
        var delta = 0
        for (e in ordered) {
            if (e.end > p) break
            delta += (e.end - e.start) - (e.label?.length ?: 0)
        }
        return p - delta
    }
    val chips = pending.map { t ->
        val start = visual(t.start)
        ChipTarget(t.kind, t.value, start, start + t.length)
    }
    val links = spans
        .filter { (it.kind == SpanKind.Link || it.kind == SpanKind.Url) && OPENABLE_URL.containsMatchIn(it.value) }
        .map { ChipTarget(ChipTargetKind.Url, it.value, visual(it.start), visual(it.end)) }
    return BlockPlan(spans, edits, chips + links)
}

/**
 * What is drawn for a block's raw text: the Markdown marks are hidden and what they make is styled, a mention
 * is one chip of its name. The raw text is what is kept; the caret maps through the hidden and replaced parts.
 * [targets] are the chips and links in the drawn text, refreshed with every transformation.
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

    /** Chips and links in the drawn field text, including the invisible lead. A plain field read by the tap gesture. */
    var targets: List<ChipTarget> = emptyList()

    override fun TextFieldBuffer.transformOutput() {
        targets = emptyList()
        if (kind == BlockKind.Code || length == 0) return
        val replica = replicaOf()
        val text = asCharSequence().toString()
        val base = if (text.startsWith(LEAD)) LEAD.length else 0
        val plan = planBlock(kind, text.substring(base), replica)
        targets = plan.targets.map { it.copy(start = it.start + base, end = it.end + base) }
        for (s in plan.spans) {
            val from = base + s.start
            val to = base + s.end
            when (s.kind) {
                SpanKind.Strong -> style(SpanStyle(fontWeight = FontWeight.SemiBold), from + s.open, to - s.close)
                SpanKind.Em -> style(SpanStyle(fontStyle = FontStyle.Italic), from + s.open, to - s.close)
                SpanKind.Code -> style(code, from + s.open, to - s.close)
                SpanKind.Link -> style(SpanStyle(textDecoration = TextDecoration.Underline), from + s.open, to - s.close)
                SpanKind.Url -> style(SpanStyle(textDecoration = TextDecoration.Underline), from, to)
                SpanKind.Issue -> if (replica.issues.containsKey(s.value)) style(chip, from, to)
                SpanKind.Mention, SpanKind.File -> Unit
            }
        }
        // Back to front, so that the places still to come are the places they were.
        for (e in plan.edits.sortedByDescending { it.start }) {
            val from = base + e.start
            val to = base + e.end
            if (e.label == null) {
                replace(from, to, "")
            } else {
                replace(from, to, e.label)
                addStyle(chip, from, from + e.label.length)
            }
        }
    }

    private fun TextFieldBuffer.style(style: SpanStyle, from: Int, to: Int) {
        if (to > from) addStyle(style, from, to)
    }
}
