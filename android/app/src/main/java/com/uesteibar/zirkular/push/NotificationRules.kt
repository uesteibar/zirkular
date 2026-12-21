package com.uesteibar.zirkular.push

/** The three notification channels. Android lets the user mute each one in system settings. */
enum class PushChannel(val id: String, val label: String) {
    Requests("requests", "Requests"),
    Mentions("mentions", "Mentions"),
    Replies("replies", "Replies"),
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
)

/** The rules of wire section 4 for notifications: one per issue, tagged with its key, grouped under one summary. */
object NotificationRules {
    /** Negative, so no issue's id can be it. The summary has no tag. */
    const val SUMMARY_ID = -1

    private const val LINK_ISSUE = "zirkular://issue/"
    private const val LINK_REQUEST = "zirkular://request/"

    fun specFor(m: PushMessage.Show): NotificationSpec {
        val more = if (m.count > 1) " · ${m.count} new" else ""
        return NotificationSpec(
            tag = m.issue,
            id = idFor(m.issue),
            channel = when (m.newest.kind) {
                PushKind.Request -> PushChannel.Requests
                PushKind.Mention -> PushChannel.Mentions
                PushKind.Reply -> PushChannel.Replies
            },
            title = "${m.issue} ${m.title}",
            text = "${m.newest.actor}: ${m.newest.text}$more",
            // A silent update to a notification that is up must not sound again; an alert may.
            onlyAlertOnce = !m.alert,
            silent = !m.alert,
            link = linkFor(m.open),
        )
    }

    /** The same integer for a key every time, so a `show` replaces and a `clear` finds it. */
    fun idFor(issueKey: String): Int = issueKey.hashCode() and Int.MAX_VALUE

    fun linkFor(open: PushOpen): String = when (open) {
        is PushOpen.Issue -> LINK_ISSUE + open.key
        is PushOpen.Request -> LINK_REQUEST + open.id
    }

    fun summaryText(issues: Int): String = if (issues == 1) "1 issue" else "$issues issues"

    fun summaryNeeded(issues: Int): Boolean = issues > 0

    /** How many issues stay up once [cleared] goes, whether or not the system has dropped it yet. */
    fun remainingAfterClear(up: List<String>, cleared: String): Int = up.count { it != cleared }
}
