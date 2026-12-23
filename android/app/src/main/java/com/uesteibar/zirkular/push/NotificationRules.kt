package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.ui.shell.AppLink
import com.uesteibar.zirkular.ui.shell.LinkTarget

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

    /** [from] is the name to show for the push's workspace: see [otherWorkspace]. */
    fun specFor(m: PushMessage.Show, from: String? = null, author: Member? = null): NotificationSpec {
        val more = if (m.count > 1) " · ${m.count} new" else ""
        val tag = tagFor(m.workspace, m.issue)
        return NotificationSpec(
            tag = tag,
            id = idFor(tag),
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
