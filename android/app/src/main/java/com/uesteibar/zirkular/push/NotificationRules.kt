package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.replica.dueAt
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.ui.shell.AppLink
import com.uesteibar.zirkular.ui.shell.LinkTarget
import java.time.Clock
import java.time.LocalDate

/**
 * The notification channels. Android lets the user mute each one in system settings; an [urgent] one comes in over
 * what is on screen.
 */
enum class PushChannel(val id: String, val label: String, val urgent: Boolean = false) {
    Requests("requests", "Requests", urgent = true),
    Mentions("mentions", "Mentions"),
    Replies("replies", "Replies"),
    Due("due", "Due times", urgent = true),
}

/** How late a reminder may be and still say "now". */
private const val DUE_NOW_MS = 5 * 60_000L

/**
 * When it was due, by this phone's clock and zone: the words of `dueWords` in web/public/sw.js.
 * android/parity/reminder-words.json holds both to them.
 */
private fun dueWords(at: Long, clock: Clock): String {
    val due = dueAt(at, clock.zone)
    if (clock.millis() - at <= DUE_NOW_MS) return "Due now · ${due.time}"
    val today = LocalDate.now(clock)
    return if (due.day == today.toString()) "Was due at ${due.time}" else "Was due ${dueLabel(due, today)}"
}

/** What one `show` becomes on the phone, before any Android class is involved. */
data class NotificationSpec(
    val tag: String,
    val id: Int,
    val channel: PushChannel,
    val title: String,
    val text: String,
    val onlyAlertOnce: Boolean,
    /** No sound or vibration at all: a silent update that has to post the notification again. */
    val silent: Boolean,
    val link: String,
    /** The name of the workspace it is from, when that is not the open one. */
    val workspace: String? = null,
    /** Who wrote the newest item, when the phone knows them: their picture goes on the notification. */
    val author: Member? = null,
)

/**
 * The rules of wire section 4 for notifications: one per issue, tagged with its workspace and key,
 * grouped under one summary.
 */
object NotificationRules {
    /** Negative, so no issue's id can be it. The summary has no tag. */
    const val SUMMARY_ID = -1

    /** [from] is the name to show for the push's workspace: see [otherWorkspace]. [clock] dates a reminder as it is shown. */
    fun specFor(
        m: PushMessage.Show,
        from: String? = null,
        author: Member? = null,
        clock: Clock = Clock.systemDefaultZone(),
    ): NotificationSpec {
        // A reminder is nobody's words: the title goes without the key, which follows when it was due.
        val dueAt = m.newest.dueAt
        val said = if (dueAt != null) "${dueWords(dueAt, clock)} · ${m.issue}" else "${m.newest.actor}: ${m.newest.text}"

        val more = if (m.count > 1) " · ${m.count} new" else ""
        val tag = tagFor(m.workspace, m.issue)
        return NotificationSpec(
            tag = tag,
            id = idFor(tag),
            channel = when (m.newest.kind) {
                PushKind.Request -> PushChannel.Requests
                PushKind.Mention -> PushChannel.Mentions
                PushKind.Reply -> PushChannel.Replies
                PushKind.Due -> PushChannel.Due
            },
            title = if (dueAt != null) m.title else "${m.issue} ${m.title}",
            text = "$said$more",
            // A silent update to a notification that is up must not sound again; an alert may.
            onlyAlertOnce = !m.alert,
            silent = !m.alert,
            link = AppLink(m.workspace, targetOf(m.open)).text,
            workspace = from,
            author = author,
        )
    }

    /** Two workspaces can have an issue with the same key. */
    fun tagFor(m: PushMessage.Clear): String = tagFor(m.workspace, m.issue)

    private fun tagFor(workspace: String?, issue: String) = if (workspace == null) issue else "$workspace/$issue"

    /** The same integer for a tag every time, so a `show` replaces and a `clear` finds it. */
    fun idFor(tag: String): Int = tag.hashCode() and Int.MAX_VALUE

    private fun targetOf(open: PushOpen): LinkTarget = when (open) {
        is PushOpen.Issue -> LinkTarget.Issue(open.key)
        is PushOpen.Request -> LinkTarget.Request(open.id)
    }

    /** What to call the workspace of a push, or null when it is the open one. */
    fun otherWorkspace(slug: String?, open: Workspace?, mine: List<Workspace>): String? =
        slug?.takeIf { it != open?.slug }?.let { from -> mine.find { it.slug == from }?.name ?: from }

    fun summaryText(issues: Int): String = if (issues == 1) "1 issue" else "$issues issues"

    fun summaryNeeded(issues: Int): Boolean = issues > 0

    /** How many issues stay up once [cleared] goes, whether or not the system has dropped it yet. */
    fun remainingAfterClear(up: List<String>, cleared: String): Int = up.count { it != cleared }
}
