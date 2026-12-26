@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.uesteibar.zirkular.ui.editor

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import com.uesteibar.zirkular.replica.Replica

private const val NEWLINE = '\n'
private const val CARRIAGE_RETURN = '\r'
private const val PICTURE_LABEL = "Picture"

/**
 * What the keyboard may do to one block's field. Enter, Backspace at the start and a pasted table are not
 * text edits here: they change the document, so they are undone in the field and handed to the [editor].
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
            if (inserted == NEWLINE && (was.length == 0 || kind == BlockKind.Cell)) {
                val at = now.start - LEAD.length
                revertAllChanges()
                editor.requestEnter(id, at)
                return
            }
            val pasted = asCharSequence().substring(now.start, now.end)
            if (kind != BlockKind.Cell && kind != BlockKind.Code && NEWLINE in pasted) {
                val at = TextRange((was.min - LEAD.length).coerceAtLeast(0), (was.max - LEAD.length).coerceAtLeast(0))
                if (editor.requestPaste(id, originalText.toString().removePrefix(LEAD), at, pasted)) {
                    revertAllChanges()
                    return
                }
            }
            val atStart = was.start == 0 && was.end == LEAD.length && now.length == 0 && originalSelection.collapsed
            if (atStart) {
                revertAllChanges()
                editor.requestBackspace(id)
                return
            }
        }
        if (kind == BlockKind.Cell && asCharSequence().any { it == NEWLINE || it == CARRIAGE_RETURN } && !keepLine()) return
        if (kind != BlockKind.Paragraph && kind != BlockKind.Code) {
            // A pasted line break would end the item in Markdown: keep it on one line.
            for (i in 0 until length) if (asCharSequence()[i] == NEWLINE) replace(i, i + 1, " ")
        }
        if (length == 0 || asCharSequence()[0] != FIELD_LEAD) replace(0, 0, LEAD)
        if (selection.min < LEAD.length) selection = TextRange(maxOf(selection.start, LEAD.length), maxOf(selection.end, LEAD.length))
    }

    /** Puts what was pasted on the cell's one line. False when nothing is left of it: the change is undone, and the selected words stay. */
    private fun TextFieldBuffer.keepLine(): Boolean {
        val pasted = changes.getRange(0)
        val line = cellLine(asCharSequence().substring(pasted.start, pasted.end))
        if (line.isEmpty()) {
            revertAllChanges()
            return false
        }
        replace(pasted.start, pasted.end, line)
        selection = TextRange(pasted.start + line.length)
        return true
    }
}

/** Colours the inline forms need, taken from the theme by the caller. */
internal data class InlineLook(val chipBackground: Color, val codeBackground: Color) {
    val chip: SpanStyle get() = SpanStyle(fontWeight = FontWeight.Medium, background = chipBackground)
}

internal data class BlockEdit(val start: Int, val end: Int, val label: String? = null, val chip: Boolean = false) {
    /** How many characters shorter the edit makes the text. */
    val hides: Int get() = (end - start) - (label?.length ?: 0)
}

/**
 * The blank that leads a mention's drawn label, where the editor draws the member's avatar or the
 * project's icon. Six no-break spaces are 1.5 em (24 sp at the 16 sp body): 4 dp of padding, a
 * 16 dp avatar and 4 dp before the name, and the slot never breaks away from the name.
 */
internal const val ATOM_SLOT = "\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0"

internal enum class ChipTargetKind { Issue, Member, Project, Url, Code }

/**
 * What a tap may follow in a block's visual text, a chip, a link or a code to copy: [start] and [end] are offsets after
 * the Markdown marks are hidden and mentions replaced. A code's [value] is the code itself, without its backticks.
 */
internal data class ChipTarget(val kind: ChipTargetKind, val value: String, val start: Int, val end: Int)

internal data class BlockPlan(
    val spans: List<InlineSpan>,
    val edits: List<BlockEdit>,
    val targets: List<ChipTarget>,
) {
    /** Where the raw place [p] is in the drawn text. */
    fun visualAt(p: Int): Int = p - edits.filter { it.end <= p }.sumOf { it.hides }

    /** Where in the raw text the caret goes for a tap at [visual] in the drawn text: never inside what is drawn as a chip. */
    fun rawAt(visual: Int): Int {
        var hidden = 0
        for (e in edits.sortedBy { it.start }) {
            val from = e.start - hidden
            if (visual <= from) break
            val label = e.label?.length ?: 0
            if (visual < from + label) return if ((visual - from) * 2 < label) e.start else e.end
            hidden += e.hides
        }
        return visual + hidden
    }

    /** How the inline forms look, at their places in the raw text. A replaced mention is not here: its label is not in that text. */
    fun looks(look: InlineLook, replica: Replica): List<AnnotatedString.Range<SpanStyle>> = spans.mapNotNull { s ->
        val style = when (s.kind) {
            SpanKind.Strong -> SpanStyle(fontWeight = FontWeight.SemiBold)
            SpanKind.Em -> SpanStyle(fontStyle = FontStyle.Italic)
            SpanKind.Code -> SpanStyle(fontFamily = FontFamily.Monospace, background = look.codeBackground)
            SpanKind.Link, SpanKind.Url -> SpanStyle(textDecoration = TextDecoration.Underline)
            SpanKind.Issue -> if (replica.issues.containsKey(s.value)) look.chip else null
            SpanKind.Mention, SpanKind.File -> null
        }
        val (from, to) = if (s.kind in MARKED) s.start + s.open to s.end - s.close else s.start to s.end
        if (style == null || to <= from) null else AnnotatedString.Range(style, from, to)
    }

    /** What a field draws for [raw] ([BlockOutput]), for a text that is not a field. */
    fun drawn(raw: String, look: InlineLook, replica: Replica): AnnotatedString = buildAnnotatedString {
        var at = 0
        for (e in edits.sortedBy { it.start }) {
            append(raw.substring(at, e.start))
            if (e.label != null) withStyle(look.chip) { append(e.label) }
            at = e.end
        }
        append(raw.substring(at))
        looks(look, replica).forEach { addStyle(it.item, visualAt(it.start), visualAt(it.end)) }
    }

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
    val visual = BlockPlan(spans, edits, emptyList())::visualAt
    val chips = pending.map { t ->
        val start = visual(t.start)
        ChipTarget(t.kind, t.value, start, start + t.length)
    }
    val links = spans
        .filter { (it.kind == SpanKind.Link || it.kind == SpanKind.Url) && OPENABLE_URL.containsMatchIn(it.value) }
        .map { ChipTarget(ChipTargetKind.Url, it.value, visual(it.start), visual(it.end)) }
    // After the links: a tap on code inside a link's label opens the link.
    val codes = spans
        .filter { it.kind == SpanKind.Code }
        .map { ChipTarget(ChipTargetKind.Code, raw.substring(it.start + it.open, it.end - it.close), visual(it.start), visual(it.end)) }
    return BlockPlan(spans, edits, chips + links + codes)
}

/**
 * Whether a tap on code copies it: only where links open (the description), and only while nothing in the editor
 * has the focus. Once the person is [editing], a tap on code places the caret.
 */
internal fun copiesCode(openUrls: Boolean, editing: Boolean): Boolean = openUrls && !editing

/** The targets a tap may take: chips with [followLinks], links with [openUrls], and code as [copiesCode] says. */
internal fun tappable(targets: List<ChipTarget>, followLinks: Boolean, openUrls: Boolean, editing: Boolean): List<ChipTarget> =
    targets.filter {
        when (it.kind) {
            ChipTargetKind.Url -> openUrls
            ChipTargetKind.Code -> copiesCode(openUrls, editing)
            ChipTargetKind.Issue, ChipTargetKind.Member, ChipTargetKind.Project -> followLinks
        }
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
    /** Chips, links and codes in the drawn field text, including the invisible lead. A plain field read by the tap gesture. */
    var targets: List<ChipTarget> = emptyList()

    override fun TextFieldBuffer.transformOutput() {
        targets = emptyList()
        if (kind == BlockKind.Code || length == 0) return
        val replica = replicaOf()
        val text = asCharSequence().toString()
        val base = if (text.startsWith(LEAD)) LEAD.length else 0
        val plan = planBlock(kind, text.substring(base), replica)
        targets = plan.targets.map { it.copy(start = it.start + base, end = it.end + base) }
        plan.looks(look, replica).forEach { addStyle(it.item, base + it.start, base + it.end) }
        // Back to front, so that the places still to come are the places they were.
        for (e in plan.edits.sortedByDescending { it.start }) {
            val from = base + e.start
            val to = base + e.end
            if (e.label == null) {
                replace(from, to, "")
            } else {
                replace(from, to, e.label)
                addStyle(look.chip, from, from + e.label.length)
            }
        }
        if (kind == BlockKind.Cell && base > 0) replace(0, base, CELL_LEAD)
    }
}
