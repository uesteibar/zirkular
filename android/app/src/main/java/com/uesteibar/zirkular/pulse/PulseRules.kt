package com.uesteibar.zirkular.pulse

import com.uesteibar.zirkular.api.PulseChoice
import com.uesteibar.zirkular.api.PulsePeriod
import com.uesteibar.zirkular.api.PulsePiece
import com.uesteibar.zirkular.api.PulseQuery
import com.uesteibar.zirkular.api.PulseQuiet
import com.uesteibar.zirkular.api.ZkJson
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.serialization.Serializable

// The rules of the Pulse page: what it asks for, and how it says the answer. The web has the same ones, in `views/pulse/pulse.ts`.

/** What the reader chose in one workspace. No pick in a filter means all of it. */
@Serializable
data class PulsePicks(
    val period: String = PulsePeriod.DAY,
    val projects: List<String> = emptyList(),
    val members: List<String> = emptyList(),
)

/** The ids the phone's data has. */
data class PulseKnown(val projects: Set<String>, val members: Set<String>)

/** The picks this phone kept, or the defaults when there are none or they cannot be read. */
fun readPicks(kept: String?): PulsePicks =
    kept?.let { runCatching { ZkJson.decodeFromString(PulsePicks.serializer(), it) }.getOrNull() } ?: PulsePicks()

/** The picks that are still in the data. The others stay kept, and count for nothing. */
fun known(picked: List<String>, data: Set<String>): List<String> = picked.filter { it in data }

fun toggled(picked: List<String>, id: String): List<String> = if (id in picked) picked - id else picked + id

/** What a tap on a member's name leaves picked: only them, or everyone when they were the only one. */
fun only(picked: List<String>, id: String): List<String> = if (picked == listOf(id)) emptyList() else listOf(id)

/** What to ask for. Picks that are gone are left out, as the server refuses an id it does not know. */
fun pulseQuery(picks: PulsePicks, data: PulseKnown, tz: String): PulseQuery {
    // Every workspace has members: without any, the data is not here yet, and no pick is known to be gone.
    if (data.members.isEmpty()) return PulseQuery(picks.period, tz, picks.projects, picks.members)
    return PulseQuery(picks.period, tz, known(picks.projects, data.projects), known(picks.members, data.members))
}

/** The rows of an open menu. A new answer changes their counts and can add rows, but moves and removes none under the finger. */
fun menuChoices(before: List<PulseChoice>, now: List<PulseChoice>): List<PulseChoice> {
    val fresh = now.associateBy { it.id }
    val had = before.mapTo(HashSet()) { it.id }
    return before.map { fresh[it.id] ?: it } + now.filter { it.id !in had }
}

private const val PICTURES = 3

/** Whose pictures a selector shows: the selected ones, or the first choices when none is. */
fun pictured(selected: List<String>, choices: List<PulseChoice>): List<String> =
    selected.ifEmpty { choices.map { it.id } }.take(PICTURES)

/** The words from [start] to [end] of a [Spoken] text: they open [issues], or they are the selector [slot]. */
data class SpokenMark(val start: Int, val end: Int, val issues: List<String>, val slot: String?)

/** A sentence as the page draws it. */
data class Spoken(val text: String, val marks: List<SpokenMark>)

private const val SEPARATOR = " · "
private const val TIED_SEPARATOR = "\u00a0· "

/** Joins the pieces of a sentence. No line can start with a separator. A sentence on its [ownLine] starts with a capital. */
fun spoken(pieces: List<PulsePiece>, ownLine: Boolean = false): Spoken {
    val marks = mutableListOf<SpokenMark>()
    val text = buildString {
        for (piece in pieces.filter { it.text.isNotEmpty() }) {
            val opens = piece.issues.isNotEmpty() || piece.slot != null
            val start = length
            append(if (ownLine && start == 0 && !opens) capitalized(piece.text) else piece.text)
            if (opens) marks += SpokenMark(start, length, piece.issues, piece.slot)
        }
    }
    // As long as the one it replaces, so the marks still fit.
    return Spoken(text.replace(SEPARATOR, TIED_SEPARATOR), marks)
}

fun capitalized(text: String): String = text.replaceFirstChar { it.uppercaseChar() }

fun finishedLabel(n: Int): String = when (n) {
    0 -> "Nothing finished"
    1 -> "1 issue finished"
    else -> "$n issues finished"
}

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val WEEKDAY = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.US)
private val DATE = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.US)

/** From here on a weekday could be read as the wrong week. */
private const val WEEKDAY_DAYS = 6L

/** When something happened: 14:05 for today, Mon 14:05 for the days before, 11 Mar, 14:05 from a week ago on. */
fun whenLabel(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val moment = Instant.ofEpochMilli(at).atZone(zone)
    val days = ChronoUnit.DAYS.between(moment.toLocalDate(), Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
    return moment.format(if (days <= 0) CLOCK else if (days <= WEEKDAY_DAYS) WEEKDAY else DATE)
}

fun offlineLabel(until: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    "Offline · as of ${whenLabel(until, now, zone)}"

/** Who did nothing in the period, and when they last did. */
fun quietLine(quiet: List<PulseQuiet>, now: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    quiet.joinToString(TIED_SEPARATOR, "Quiet: ", ".") { "${it.name}, last seen ${whenLabel(it.lastAt, now, zone)}" }

/** New events refresh the page at most this often. */
const val PULSE_REFRESH_MS = 5_000L

/** How long a refresh for new events waits, after the last request. */
fun refreshWait(lastAsked: Long?, now: Long): Long =
    if (lastAsked == null) 0 else (lastAsked + PULSE_REFRESH_MS - now).coerceAtLeast(0)
