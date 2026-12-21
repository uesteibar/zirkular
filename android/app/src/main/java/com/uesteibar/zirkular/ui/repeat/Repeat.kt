package com.uesteibar.zirkular.ui.repeat

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RecurrencePreviewBody
import com.uesteibar.zirkular.api.RuleKind
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Recurrence
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** How long the typing must pause before the field is read on the server. */
const val PREVIEW_DEBOUNCE_MS = 150L

/** What a rule's preview shows while the connection fails: nothing about the rule itself. */
const val READ_FAILED = "Could not read the rule: check the connection and try again"

/** The field's hint: one example of each form the server reads. */
const val REPEAT_PLACEHOLDER = "every weekday at 9 · 0 9 * * 1-5 · FREQ=…"

/** The rule a new recurring issue starts from, as the web's "New recurring issue" opens it. */
const val NEW_RECURRING_RULE = "every weekday at 9"

enum class RuleForm(val label: String) { English("English"), Cron("cron"), RRule("RRULE") }

data class Example(val form: RuleForm, val text: String)

/** A 400 about a rule text: what went wrong, and the working examples the server ends it with. */
data class Teaching(val headline: String, val examples: List<Example>)

data class Preset(val label: String, val text: String)

private val RRULE_TEXT = Regex("^(RRULE:)?FREQ=", RegexOption.IGNORE_CASE)
private val CRON_TEXT = Regex("^[\\d*/,\\-a-z]+( [\\d*/,\\-a-z]+){4}$", RegexOption.IGNORE_CASE)
private val QUOTED_EXAMPLE = Regex("such as \"([^\"]+)\"")
private const val SENTENCE_END = ". "

/** What the server reads a text as: it says only `cron` or `rrule`, and English is kept as an RRULE. */
fun formOf(text: String, kind: String? = null): RuleForm {
    val t = text.trim()
    if (kind == RuleKind.CRON || (kind == null && CRON_TEXT.matches(t))) return RuleForm.Cron
    return if (RRULE_TEXT.containsMatchIn(t)) RuleForm.RRule else RuleForm.English
}

private fun String.capital() = replaceFirstChar { it.uppercase() }

/**
 * The server ends a rule's teaching error with one sentence of examples, one per form. Examples come only from
 * that last sentence, so the quoted words of a one-sentence message stay in its headline.
 */
fun readTeaching(message: String): Teaching {
    val cut = message.lastIndexOf(SENTENCE_END)
    val examples =
        if (cut < 0) emptyList()
        else QUOTED_EXAMPLE.findAll(message.substring(cut)).map { m -> m.groupValues[1].let { Example(formOf(it), it) } }.toList()
    return if (examples.isNotEmpty()) Teaching(message.substring(0, cut + 1).capital(), examples) else Teaching(message.capital(), emptyList())
}

private fun ordinal(n: Int): String {
    val suffix = when {
        n % 100 in 11..13 -> "th"
        n % 10 == 1 -> "st"
        n % 10 == 2 -> "nd"
        n % 10 == 3 -> "rd"
        else -> "th"
    }
    return "$n$suffix"
}

/** What an empty field offers, each naming today; a press fills the field with English the server reads. */
fun repeatPresets(today: LocalDate): List<Preset> {
    val weekday = today.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    val day = ordinal(today.dayOfMonth)
    val date = "${today.dayOfMonth} ${today.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}"
    return listOf(
        Preset("Every day", "every day"),
        Preset("Every weekday", "every weekday"),
        Preset("Every week on $weekday", "every ${weekday.lowercase()}"),
        Preset("Every month on the $day", "every month on the $day"),
        Preset("Every year on $date", "every year on ${date.lowercase()}"),
    )
}

/** The calendar day (`YYYY-MM-DD`) of a moment in a zone: how the server dates a period. */
fun dayIn(at: Long, tz: String): String = Instant.ofEpochMilli(at).atZone(zoneOf(tz)).toLocalDate().toString()

/** A zone the phone does not know reads as UTC rather than failing a screen. */
fun zoneOf(tz: String): ZoneId = runCatching { ZoneId.of(tz) }.getOrDefault(ZoneId.of("UTC"))

data class NextRow(val at: Long, val weekday: String, val day: String, val time: String)

private val WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

/** The next periods as the app writes days and times, read in the rule's zone: the zone the sentence speaks in. */
fun nextRows(next: List<Long>, tz: String): List<NextRow> = next.map { at ->
    val t = Instant.ofEpochMilli(at).atZone(zoneOf(tz))
    NextRow(at, WEEKDAY.format(t), DAY.format(t), TIME.format(t))
}

private val LEGACY_ZONES = listOf("SystemV/", "Etc/")

/** Every IANA region the phone knows, sorted, without legacy aliases. */
val TIME_ZONES: List<String> by lazy {
    ZoneId.getAvailableZoneIds().filter { id -> (id.contains('/') && LEGACY_ZONES.none { id.startsWith(it) }) || id == "UTC" }.sorted()
}

/** The zones whose name holds [query], read with spaces for underscores and any case. */
fun zonesMatching(query: String): List<String> {
    val q = query.trim().replace(' ', '_')
    return if (q.isEmpty()) TIME_ZONES else TIME_ZONES.filter { it.contains(q, ignoreCase = true) }
}

/**
 * The field as last typed and what the server read of it. While `reading`, the last answer stays on screen so
 * nothing flashes; `tz` null leaves the zone to the server's default, which its answer names.
 */
data class PreviewState(
    val text: String = "",
    val tz: String? = null,
    val reading: Boolean = false,
    val preview: RecurrencePreview? = null,
    val problem: Teaching? = null,
)

fun canSet(s: PreviewState): Boolean = s.text.isNotBlank() && !s.reading && s.preview != null && s.problem == null

internal fun teachingOf(e: Throwable): Teaching =
    if (e is ApiException && e.status == 400) readTeaching(e.message.orEmpty()) else Teaching(READ_FAILED, emptyList())

/** The body a preview asks with: the zone only once one is chosen. */
internal fun previewBody(text: String, tz: String?) = RecurrencePreviewBody(text = text.trim(), tz = tz)

/** The rule a new issue's sheet holds until Create, and what the server read of it. */
data class RepeatDraft(val text: String, val tz: String?, val preview: RecurrencePreview)

/** The day the first copy is due: its period's calendar day in the rule's zone. */
fun firstDay(preview: RecurrencePreview): String? = preview.next.firstOrNull()?.let { dayIn(it, preview.tz) }

/** What a Repeat sheet sets. */
sealed interface RepeatTarget {
    /** The New issue sheet's rule, until Create. */
    data object OfDraft : RepeatTarget

    /** An issue that becomes the first copy of a new recurrence. */
    data class OfIssue(val key: String) : RepeatTarget

    /** A recurrence; [copy] names the copy whose screen opened the sheet. */
    data class OfRecurrence(val id: String, val copy: String? = null) : RepeatTarget
}

/**
 * What an issue's Repeat sets: the recurrence that made it, or the issue itself, which then becomes the first
 * copy of a new recurrence. Null for a copy whose recurrence was deleted: the server keeps it a copy of that
 * one, so it cannot start another.
 */
fun repeatOf(issue: Issue, recurrences: Map<String, Recurrence>): RepeatTarget? {
    val id = issue.recurrenceId ?: return RepeatTarget.OfIssue(issue.key)
    return if (id in recurrences) RepeatTarget.OfRecurrence(id, copy = issue.key) else null
}
