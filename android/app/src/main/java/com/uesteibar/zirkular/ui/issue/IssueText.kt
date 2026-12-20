package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.Claim
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.STATUS_LABEL
import java.net.URI

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR
private const val WEEK = 7 * DAY

/** Compact age: now, 5m, 3h, 2d, 1w. */
fun rel(at: Long, now: Long): String {
    val ms = maxOf(0L, now - at)
    return when {
        ms < MINUTE -> "now"
        ms < HOUR -> "${Math.round(ms.toDouble() / MINUTE)}m"
        ms < DAY -> "${ms / HOUR}h"
        ms < WEEK -> "${ms / DAY}d"
        else -> "${ms / WEEK}w"
    }
}

fun relLong(at: Long, now: Long): String = rel(at, now).let { if (it == "now") "just now" else "$it ago" }

/** A claim past its expiry counts as free: the server never sends an event for it. */
fun isStale(claim: Claim, now: Long): Boolean = claim.expiresAt <= now

/** `Tenex · PM chat · renewed 12m ago`: who, which chat, and how fresh. */
fun claimSummary(claim: Claim, holder: String?, now: Long): String =
    listOfNotNull(holder ?: "someone", claim.label?.takeIf { it.isNotEmpty() }, "renewed ${relLong(claim.renewedAt, now)}").joinToString(" · ")

/** What a pull request link shows: `owner/repo #12` for GitHub, `host · repo !7` for merge requests, else host and path. */
data class PullRequestLink(val url: String, val label: String)

private const val GITHUB_HOST = "github.com"
private val GITHUB_PULL = Regex("""^/([^/]+)/([^/]+)/pull/(\d+)$""")
private val GITLAB_MERGE_REQUEST = Regex("""^/(?:.+/)?([^/]+)/-/merge_requests/(\d+)$""")
private val FORGEJO_PULL = Regex("""^/[^/]+/([^/]+)/pulls/(\d+)$""")
private val PULL_ON_ANOTHER_HOST = Regex("""^/[^/]+/([^/]+)/pull/(\d+)$""")

fun describePullRequest(url: String): PullRequestLink {
    val parsed = runCatching { URI(url) }.getOrNull()
    val host = parsed?.authority
    val path = parsed?.path.orEmpty()
    if (host == null) return PullRequestLink(url, url)
    if (host == GITHUB_HOST) {
        GITHUB_PULL.find(path)?.let { return PullRequestLink(url, "${it.groupValues[1]}/${it.groupValues[2]} #${it.groupValues[3]}") }
    }
    val other = GITLAB_MERGE_REQUEST.find(path) ?: FORGEJO_PULL.find(path) ?: PULL_ON_ANOTHER_HOST.find(path)
    if (other != null) return PullRequestLink(url, "$host · ${other.groupValues[1]} !${other.groupValues[2]}")
    return PullRequestLink(url, "$host$path")
}

/** The names a line of Activity looks up. */
class ChangeNames(
    val member: (String) -> String,
    val epic: (String) -> String?,
    val request: (String) -> String?,
    val due: (String) -> String,
)

private fun linkVerb(kind: String, removed: Boolean): String {
    val pair = when (kind) {
        LinkKind.BLOCKS -> "marked it as blocking" to "no longer blocks"
        LinkKind.RELATES -> "related it to" to "unrelated it from"
        LinkKind.DUPLICATE_OF -> "marked it a duplicate of" to "removed the duplicate mark of"
        else -> "made it a sub-issue of" to "removed it from"
    }
    return if (removed) pair.second else pair.first
}

private fun incomingLink(kind: String, removed: Boolean, other: String): String = when (kind) {
    LinkKind.BLOCKS -> "${if (removed) "marked it as no longer blocked by" else "marked it as blocked by"} $other"
    LinkKind.RELATES -> "${if (removed) "unrelated it from" else "related it to"} $other"
    LinkKind.DUPLICATE_OF -> if (removed) "removed the duplicate mark from $other" else "marked $other as a duplicate of this"
    else -> "${if (removed) "removed sub-issue" else "added sub-issue"} $other"
}

private fun statusName(wire: String) = STATUS_LABEL[wire] ?: wire
private fun complexityName(wire: String) = COMPLEXITY_LABEL[wire] ?: wire

/** What a line of Activity says after the name of who did it, in the web's words. */
fun changeSentence(change: Change, actor: String, names: ChangeNames): String = when (change) {
    Change.Created -> "created the issue"
    is Change.Assign -> when {
        change.to == null -> "removed the assignee"
        change.to == actor -> "assigned it to themself"
        else -> "assigned it to ${names.member(change.to)}"
    }
    is Change.Status -> "moved it from ${statusName(change.from)} to ${statusName(change.to)}"
    is Change.Epic -> change.to?.let { "set the epic to ${names.epic(it).orEmpty()}" } ?: "removed the epic"
    is Change.Due -> when {
        change.to == null -> "removed the due date"
        change.from != null -> "changed the due date from ${names.due(change.from)} to ${names.due(change.to)}"
        else -> "set the due date to ${names.due(change.to)}"
    }
    is Change.Complexity -> when {
        change.to == null -> "removed complexity"
        change.from != null -> "changed complexity from ${complexityName(change.from)} to ${complexityName(change.to)}"
        else -> "set complexity to ${complexityName(change.to)}"
    }
    is Change.Label -> "${if (change.removed) "removed" else "added"} the label ${change.label}"
    is Change.Pr -> "${if (change.removed) "unlinked" else "linked"} PR ${describePullRequest(change.url).label}"
    is Change.Link -> if (change.incoming) incomingLink(change.kind, change.removed, change.to) else "${linkVerb(change.kind, change.removed)} ${change.to}"
    is Change.Title -> "renamed it from “${change.from}”"
    is Change.Description -> "edited the description"
    Change.Paused -> "paused the issue"
    Change.Resumed -> "resumed the issue"
    is Change.Claimed -> "claimed this${change.label?.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()}"
    Change.Released -> "released the claim"
    Change.Restored -> "restored the issue after deleting it"
    is Change.Reopened -> "took back the answer${names.request(change.requestId)?.let { " to “$it”" }.orEmpty()}"
    is Change.File -> "${when (change.how) {
        FileHow.Added -> "attached"
        FileHow.Removed -> "removed"
        FileHow.Restored -> "restored"
    }} ${change.name}"
}
