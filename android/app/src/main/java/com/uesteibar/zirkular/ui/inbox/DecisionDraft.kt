package com.uesteibar.zirkular.ui.inbox

import kotlinx.serialization.Serializable
import androidx.compose.ui.graphics.vector.ImageVector
import com.uesteibar.zirkular.api.AnswerDraft
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import com.uesteibar.zirkular.replica.referencedFileIds
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.markdown.plainLines
import kotlinx.serialization.json.JsonObject
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round

/** What the human has set so far: one value per answer block, and their own words. */
@Serializable
data class DecisionDraft(
    val values: Map<String, BlockValue> = emptyMap(),
    val words: String = "",
)

private const val BLOCK_GAP = "\n\n"

/** [markdown] at the end of the free-text block [block], or of the own words when it is null. */
internal fun DecisionDraft.addingTo(block: String?, markdown: String): DecisionDraft {
    fun joined(text: String) = listOf(text, markdown).filter { it.isNotBlank() }.joinToString(BLOCK_GAP)
    if (block == null) return copy(words = joined(words))
    return copy(values = values + (block to BlockValue.FreeText(joined((values[block] as? BlockValue.FreeText)?.text.orEmpty()))))
}

/** How long the human who answered may take the answer back: the server's restore window (10 min). */
const val REOPEN_WINDOW_MS = 10L * 60L * 1000L

private val PREFIX_UNITS = setOf("€", "$", "£")

fun isPrefixUnit(unit: String?): Boolean = unit != null && unit in PREFIX_UNITS

fun formatNumber(v: Double): String {
    val fmt = NumberFormat.getNumberInstance(Locale.US).apply {
        maximumFractionDigits = 6
        isGroupingUsed = true
    }
    return if (v.isFinite() && floor(v) == v && v >= Long.MIN_VALUE.toDouble() && v <= Long.MAX_VALUE.toDouble()) {
        fmt.format(v.toLong())
    } else {
        fmt.format(v)
    }
}

fun formatValue(v: Double, unit: String?): String {
    val n = formatNumber(v)
    if (unit.isNullOrEmpty()) return n
    return if (isPrefixUnit(unit)) "$unit$n" else "$n $unit"
}

/** View blocks in the order the agent gave them. */
fun viewBlocks(r: AgentRequest): List<DecisionBlock.View> =
    r.parsedBlocks().filterIsInstance<DecisionBlock.View>()

/** Answer blocks in order. */
fun answerBlocks(r: AgentRequest): List<DecisionBlock.Answer> =
    r.parsedBlocks().filterIsInstance<DecisionBlock.Answer>()

/** The approval or draft block (which is then the only answer block). */
fun approvalOf(r: AgentRequest): DecisionBlock.Answer? =
    answerBlocks(r).firstOrNull { it is DecisionBlock.Approval || it is DecisionBlock.Draft }

/** A request whose only answer is one single choice sends on tap. */
fun sendsOnPick(r: AgentRequest): Boolean {
    val a = answerBlocks(r)
    return a.size == 1 && a[0] is DecisionBlock.Choice
}

/** Recommended options first, the rest as asked. */
fun <T : OptionItem> ordered(options: List<T>): List<T> =
    options.filter { it.recommended } + options.filterNot { it.recommended }

fun initialValue(b: DecisionBlock.Answer): BlockValue? = when (b) {
    is DecisionBlock.Number -> b.suggested?.let { BlockValue.Number(value = it) }
    is DecisionBlock.Range -> b.suggested?.let { (lo, hi) -> BlockValue.Range(min = lo, max = hi) }
        ?: BlockValue.Range(min = b.min, max = b.max)
    is DecisionBlock.Draft -> BlockValue.Draft(approved = true, text = b.text)
    else -> null
}

fun initialDraft(r: AgentRequest): DecisionDraft {
    val map = LinkedHashMap<String, BlockValue>()
    for (b in answerBlocks(r)) {
        initialValue(b)?.let { map[b.id] = it }
    }
    return DecisionDraft(values = map, words = "")
}

/** Ids of blocks still missing a valid value before Send can go. */
fun blockers(r: AgentRequest, d: DecisionDraft): List<String> {
    if (d.words.isNotBlank()) return emptyList()
    return answerBlocks(r).filter { b ->
        val v = d.values[b.id]
        when (b) {
            is DecisionBlock.Multi -> (v as? BlockValue.Multi)?.options?.size.let { it ?: 0 } < (b.min ?: 1)
            is DecisionBlock.FreeText -> if (b.optional) false else (v as? BlockValue.FreeText)?.text?.isBlank() != false
            is DecisionBlock.Choice,
            is DecisionBlock.Variants,
            is DecisionBlock.Number,
            is DecisionBlock.Range,
            -> v == null
            is DecisionBlock.Approval,
            is DecisionBlock.Draft,
            -> false
        }
    }.map { it.id }
}

private fun optionLabel(options: List<OptionItem>, id: String): String =
    options.firstOrNull { it.id == id }?.label ?: id

private fun fitted(b: DecisionBlock.Answer, v: BlockValue): BlockValue = when {
    b is DecisionBlock.Choice && v is BlockValue.Choice -> v.copy(label = optionLabel(b.options, v.option))
    b is DecisionBlock.Variants && v is BlockValue.Variants -> v.copy(label = optionLabel(b.options, v.option))
    b is DecisionBlock.Multi && v is BlockValue.Multi -> {
        val picked = b.options.filter { it.id in v.options }
        BlockValue.Multi(options = picked.map { it.id }, labels = picked.map { it.label })
    }
    v is BlockValue.FreeText -> BlockValue.FreeText(v.text.trim())
    b is DecisionBlock.Draft && v is BlockValue.Draft -> {
        val text = v.text ?: b.text
        BlockValue.Draft(approved = v.approved, text = text, changed = text != b.text, note = v.note)
    }
    else -> v
}

/**
 * Typed answer draft as sent to `POST /api/requests/{id}/answer`.
 * Own words replace the controls, except on an approval or draft where they become `note`.
 */
fun payloadValuesOf(
    r: AgentRequest,
    d: DecisionDraft,
    approved: Boolean? = null,
): Pair<Map<String, BlockValue>, String?> {
    val decision = approvalOf(r)
    if (decision != null) {
        val cur = d.values[decision.id]
        val yes = approved ?: (cur as? BlockValue.Draft)?.approved ?: true
        val note = d.words.trim().ifEmpty { null }
        val v = when (decision) {
            is DecisionBlock.Approval -> BlockValue.Approval(approved = yes, note = note)
            is DecisionBlock.Draft -> BlockValue.Draft(
                approved = yes,
                text = (cur as? BlockValue.Draft)?.text ?: decision.text,
                note = note,
            )
            else -> error("unexpected decision block")
        }
        return mapOf(decision.id to fitted(decision, v)) to null
    }
    val words = d.words.trim()
    if (words.isNotEmpty()) return emptyMap<String, BlockValue>() to words
    val out = LinkedHashMap<String, BlockValue>()
    for (b in answerBlocks(r)) {
        val v = d.values[b.id] ?: continue
        if (b is DecisionBlock.FreeText && b.optional && v is BlockValue.FreeText && v.text.isBlank()) continue
        out[b.id] = fitted(b, v)
    }
    return out to null
}

fun toApiAnswerDraft(r: AgentRequest, d: DecisionDraft, approved: Boolean? = null): AnswerDraft {
    val (vals, words) = payloadValuesOf(r, d, approved)
    val jsonValues = JsonObject(vals.mapValues { (_, v) -> v.toJsonObject() })
    return AnswerDraft(values = jsonValues, words = words)
}

fun plural(n: Int, one: String): String = "$n $one${if (n == 1) "" else "s"}"

/** One block's answer in a few words. */
fun blockSummary(b: DecisionBlock.Answer, v: BlockValue): String = when {
    b is DecisionBlock.Choice && v is BlockValue.Choice -> v.label.ifEmpty { optionLabel(b.options, v.option) }
    b is DecisionBlock.Variants && v is BlockValue.Variants -> v.label.ifEmpty { optionLabel(b.options, v.option) }
    b is DecisionBlock.Multi && v is BlockValue.Multi -> v.options.joinToString(", ") { optionLabel(b.options, it) }
    b is DecisionBlock.Number && v is BlockValue.Number -> formatValue(v.value, b.unit)
    b is DecisionBlock.Range && v is BlockValue.Range -> "${formatValue(v.min, b.unit)}–${formatValue(v.max, b.unit)}"
    v is BlockValue.FreeText -> v.text
    v is BlockValue.Approval -> if (v.approved) "Approved" else "Rejected"
    b is DecisionBlock.Draft && v is BlockValue.Draft -> {
        if (!v.approved) {
            "Rejected"
        } else {
            val n = changeCount(b.text, v.text ?: b.text)
            if (n > 0) "Approved with ${plural(n, "change")}" else "Approved as written"
        }
    }
    else -> ""
}

/** What a line says of a picture that has no name. */
private const val NAMELESS = "Picture"

/**
 * Written Markdown in plain words, for a line that shows the first of its lines or clips them. A picture is its name.
 * Answers have no mentions, so one keeps its id.
 */
fun plainAnswer(markdown: String): String =
    plainLines(markdown).ifEmpty { if (referencedFileIds(markdown).isEmpty()) "" else NAMELESS }

/** One-line summary of an answer, in plain words (for list rows, receipts, history). */
fun summarizeValues(r: AgentRequest, values: Map<String, BlockValue>, words: String?): String {
    if (!words.isNullOrEmpty()) return plainAnswer(words)
    return answerBlocks(r).mapNotNull { b ->
        values[b.id]?.let { v -> if (v is BlockValue.FreeText) plainAnswer(v.text) else blockSummary(b, v) }
    }.joinToString(" · ")
}

fun summarize(r: AgentRequest, a: Answer): String = summarizeValues(r, a.parsedValues(), a.words)

fun summarizeDraft(r: AgentRequest, d: DecisionDraft, approved: Boolean? = null): String {
    val (vals, words) = payloadValuesOf(r, d, approved)
    return summarizeValues(r, vals, words)
}

fun noteOfValues(values: Map<String, BlockValue>): String? =
    values.values.firstNotNullOfOrNull { v ->
        when (v) {
            is BlockValue.Approval -> v.note?.takeIf { it.isNotEmpty() }
            is BlockValue.Draft -> v.note?.takeIf { it.isNotEmpty() }
            else -> null
        }
    }

fun noteOfAnswer(a: Answer): String? = noteOfValues(a.parsedValues())

/** Only the human who answered, within the 10-minute window; never an answer recorded from elsewhere. */
fun mayReopen(a: Answer?, me: String?, now: Long): Boolean =
    a != null && a.via == null && !me.isNullOrEmpty() && a.by == me && (now - a.at) < REOPEN_WINDOW_MS

data class LiveSummary(val text: String, val ready: Boolean)

/** [uploading]: a picture is on its way, and nothing can be sent. */
fun liveSummary(r: AgentRequest, d: DecisionDraft, uploading: Boolean = false): LiveSummary {
    if (uploading) return LiveSummary("Uploading…", ready = false)
    if (d.words.isNotBlank() && approvalOf(r) == null) return LiveSummary("Your own words", ready = true)
    val missing = blockers(r, d)
    if (missing.isNotEmpty()) {
        val b = answerBlocks(r).firstOrNull { it.id == missing[0] }
        val need = when (b) {
            is DecisionBlock.Multi -> "Pick at least ${b.min ?: 1}"
            is DecisionBlock.FreeText -> "Write your answer"
            else -> "Pick one"
        }
        return LiveSummary(need, ready = false)
    }
    return LiveSummary(summarizeDraft(r, d), ready = true)
}

fun clampDouble(n: Double, lo: Double, hi: Double): Double = n.coerceIn(lo, hi)

fun snapDouble(n: Double, step: Double, from: Double): Double {
    if (step <= 0.0) return n
    val snapped = from + round((n - from) / step) * step
    // Avoid IEEE-754 trailing dust like 0.30000000000000004.
    val scale = 1e9
    return round(snapped * scale) / scale
}

/** A number typed into a field, or null while the text is not one yet (empty, "-", "1e"). */
fun parseTypedNumber(raw: String): Double? = raw.replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() }

/** What a typed [n] commits to: snapped to the step from [min], then inside the bounds. */
fun commitNumber(n: Double, min: Double, max: Double, step: Double): Double =
    clampDouble(snapDouble(n, step, min), min, max)

/** The range [a]..[z] commits to: both ends snapped and inside the bounds, [a] never past [z]. */
fun commitRange(a: Double, z: Double, min: Double, max: Double, step: Double): Pair<Double, Double> {
    val lo = clampDouble(snapDouble(a, step, min), min, z)
    val hi = clampDouble(snapDouble(z, step, min), lo, max)
    return lo to hi
}

/**
 * The text a focused field shows: what the user [typed] while it still stands for the field's [value]
 * (it commits to it, or it commits nothing and the value has not moved since [typedAt]); otherwise
 * [fallback], because a slider, stepper or other field changed the value under it.
 */
fun typedTextToShow(
    typed: String,
    typedAt: Double,
    value: Double,
    fallback: String,
    commitOf: (Double) -> Double,
): String {
    val n = parseTypedNumber(typed)
    val stands = if (n == null) value == typedAt else commitOf(n) == value
    return if (stands) typed else fallback
}

/** The value under a finger at [x] on a slider track [width] wide with [pad] of padding at each end. */
fun sliderValueAt(x: Float, width: Float, pad: Float, min: Double, max: Double): Double {
    val usable = (width - pad * 2).coerceAtLeast(1f)
    val f = ((x - pad) / usable).coerceIn(0f, 1f)
    return min + f * (max - min)
}

enum class RangeHandle { Lo, Hi }

/** The handle a touch at [v] takes: the nearer one; stacked handles go the way the finger is from them. */
fun nearestHandle(v: Double, lo: Double, hi: Double): RangeHandle {
    val toLo = abs(v - lo)
    val toHi = abs(v - hi)
    return when {
        toLo < toHi -> RangeHandle.Lo
        toHi < toLo -> RangeHandle.Hi
        v > hi -> RangeHandle.Hi
        else -> RangeHandle.Lo
    }
}

/** The range after [handle] moves to [v]: snapped to the step, inside the bounds, never past the other handle. */
fun moveHandle(
    handle: RangeHandle,
    v: Double,
    lo: Double,
    hi: Double,
    min: Double,
    max: Double,
    step: Double,
): Pair<Double, Double> {
    val snapped = clampDouble(snapDouble(v, step, min), min, max)
    return when (handle) {
        RangeHandle.Lo -> minOf(snapped, hi) to hi
        RangeHandle.Hi -> lo to maxOf(snapped, lo)
    }
}

data class RequestKind(val label: String, val icon: ImageVector)

/** What the request asks for, in a word or two, from its first answer block (`web/src/views/decision/kind.ts`). */
fun kindOf(r: AgentRequest): RequestKind {
    val blocks = r.parsedBlocks()
    val first = blocks.filterIsInstance<DecisionBlock.Answer>().firstOrNull()
    return when (first) {
        is DecisionBlock.Draft -> if (first.format == DraftFormat.Email) {
            RequestKind("Approve email", ZkIcons.Mail)
        } else {
            RequestKind("Approve draft", ZkIcons.FileText)
        }
        is DecisionBlock.Approval -> RequestKind("Approve", ZkIcons.ThumbsUp)
        is DecisionBlock.Variants -> if (first.options.any { it.demo != null }) {
            RequestKind("Try and pick", ZkIcons.AppWindow)
        } else {
            RequestKind("Pick a design", ZkIcons.LayoutGrid)
        }
        is DecisionBlock.Choice -> if (blocks.any { it is DecisionBlock.Compare }) {
            RequestKind("Compare", ZkIcons.Columns2)
        } else {
            RequestKind("Choose", ZkIcons.List)
        }
        is DecisionBlock.Multi -> RequestKind("Pick several", ZkIcons.ListChecks)
        is DecisionBlock.Number, is DecisionBlock.Range -> RequestKind("Set a value", ZkIcons.SlidersHorizontal)
        else -> RequestKind("Answer", ZkIcons.MessageSquare)
    }
}

/** An option of a `variants` question. Its id alone is not enough: two questions of a request may both have a `1`. */
data class OptionRef(val block: String, val option: String) {
    /** The key of its picture or demo in [mediaOf]. */
    val mediaKey: String get() = "o:$block:$option"
}

/** Whether this is the design picked in its question. */
fun DecisionDraft.hasPicked(o: OptionRef): Boolean = (values[o.block] as? BlockValue.Variants)?.option == o.option

/** Picks it in its question, and in no other. */
fun DecisionDraft.picking(o: OptionRef): DecisionDraft = copy(values = values + (o.block to BlockValue.Variants(o.option)))

/** Everything a request carries to look at in the full-screen viewer (`web/src/views/decision/kind.ts`). */
sealed interface MediaItem {
    val key: String
    val label: String
    /** The option it shows, when it is one of the designs to pick. */
    val option: OptionRef?

    data class Image(
        override val key: String,
        override val label: String,
        val attachment: String,
        override val option: OptionRef? = null,
    ) : MediaItem

    data class Compare(
        override val key: String,
        override val label: String,
        val a: Pane,
        val b: Pane,
        val initialSwipe: Boolean = false,
    ) : MediaItem {
        override val option: OptionRef? = null
    }

    data class Demo(
        override val key: String,
        override val label: String,
        val attachment: String,
        val frame: DemoFrame,
        override val option: OptionRef? = null,
    ) : MediaItem
}

fun mediaOf(r: AgentRequest): List<MediaItem> {
    val out = mutableListOf<MediaItem>()
    val blocks = r.parsedBlocks()
    blocks.forEachIndexed { i, v ->
        val key = "v$i"
        when (v) {
            is DecisionBlock.Image -> out += MediaItem.Image(key, v.caption ?: "Image", v.attachment)
            is DecisionBlock.Compare -> out += MediaItem.Compare(key, "${v.a.label} and ${v.b.label}", v.a, v.b)
            is DecisionBlock.Demo -> out += MediaItem.Demo(key, v.title ?: v.caption ?: "Demo", v.attachment, v.frame)
            else -> Unit
        }
    }
    for (b in blocks.filterIsInstance<DecisionBlock.Variants>()) {
        for (o in ordered(b.options)) {
            val option = OptionRef(b.id, o.id)
            when {
                o.demo != null -> out += MediaItem.Demo(option.mediaKey, o.label, o.demo, o.frame ?: DemoFrame.Desktop, option)
                o.image != null -> out += MediaItem.Image(option.mediaKey, o.label, o.image, option)
            }
        }
    }
    return out
}
