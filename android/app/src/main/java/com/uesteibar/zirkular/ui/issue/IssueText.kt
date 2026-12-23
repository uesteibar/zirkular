package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.Claim
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.STATUS_LABEL
import java.net.URI

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR
private const val WEEK = 7 * DAY

/** Keeps two words on one line. */
internal const val NBSP = "\u00A0"

/** A dot between two things, on the line of the second. */
internal const val DOT = " ·$NBSP"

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
    val due: (Due) -> String,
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

private fun incomingLink(kind: String, removed: Boolean, other: String): List<Part> = when (kind) {
    LinkKind.BLOCKS -> listOf(Part.Quiet(if (removed) "marked it as no longer blocked by " else "marked it as blocked by "), Part.Issue(other))
    LinkKind.RELATES -> listOf(Part.Quiet(if (removed) "unrelated it from " else "related it to "), Part.Issue(other))
    LinkKind.DUPLICATE_OF ->
        if (removed) listOf(Part.Quiet("removed the duplicate mark from "), Part.Issue(other))
        else listOf(Part.Quiet("marked "), Part.Issue(other), Part.Quiet(" as a duplicate of this"))
    else -> listOf(Part.Quiet(if (removed) "removed sub-issue " else "added sub-issue "), Part.Issue(other))
}

private fun statusName(wire: String) = STATUS_LABEL[wire] ?: wire
private fun complexityName(wire: String) = COMPLEXITY_LABEL[wire] ?: wire

/** A piece of a line of Activity. The pieces' [text] in a row is the whole sentence; their kind is how each looks and what it opens. */
sealed interface Part {
    val text: String

    data class Quiet(override val text: String) : Part

    /** The new value, which stands out. */
    data class Value(override val text: String) : Part

    /** What a thing is or was called. */
    data class Name(override val text: String) : Part
    data class Status(val wire: String, val isNew: Boolean) : Part {
        override val text get() = statusName(wire)
    }

    /** Who did it, by name alone: their avatar is on the line. */
    data class Actor(val id: String, override val text: String) : Part

    /** Someone the line is about, shown with their avatar. */
    data class Person(val id: String, override val text: String) : Part
    data class Label(override val text: String) : Part
    data class Url(val url: String, override val text: String) : Part

    /** With a [title] it shows where the issue stands and what it is called; without one, its key alone. */
    data class Issue(val key: String, val title: String? = null) : Part {
        override val text get() = listOfNotNull(key, title).joinToString(" ")
    }

    /** Opens and closes what the edit changed. */
    data class Edit(override val text: String) : Part
}

private fun quiet(text: String): List<Part> = listOf(Part.Quiet(text))

/** A due date and its time, on one line whole. */
private fun ChangeNames.day(due: Due) = due(due).replace(" ", NBSP)

/** What a line of Activity says after the name of who did it, in the web's words. */
fun changeParts(change: Change, actor: String, names: ChangeNames): List<Part> = when (change) {
    Change.Created -> quiet("created the issue")
    Change.CreatedByRecurrence -> quiet("Created by a recurrence")
    is Change.Assign -> when {
        change.to == null -> quiet("removed the assignee")
        change.to == actor -> quiet("assigned it to themself")
        else -> quiet("assigned it to ") + Part.Person(change.to, names.member(change.to))
    }
    is Change.Status ->
        quiet("moved it from ") + Part.Status(change.from, isNew = false) + Part.Quiet(" to ") + Part.Status(change.to, isNew = true)
    is Change.Epic -> change.to?.let { quiet("set the epic to ") + Part.Value(names.epic(it).orEmpty()) } ?: quiet("removed the epic")
    is Change.DueDate -> when {
        change.to == null -> quiet("removed the due date")
        change.from != null -> quiet("changed the due date from ${names.day(change.from)} to ") + Part.Value(names.day(change.to))
        else -> quiet("set the due date to ") + Part.Value(names.day(change.to))
    }
    is Change.Complexity -> when {
        change.to == null -> quiet("removed complexity")
        change.from != null -> quiet("changed complexity from ${complexityName(change.from)} to ") + Part.Value(complexityName(change.to))
        else -> quiet("set complexity to ") + Part.Value(complexityName(change.to))
    }
    is Change.Label -> quiet("${if (change.removed) "removed" else "added"} the label ") + Part.Label(change.label)
    is Change.Pr -> quiet("${if (change.removed) "unlinked" else "linked"} PR ") + Part.Url(change.url, describePullRequest(change.url).label.replace(" · ", DOT))
    is Change.Link ->
        if (change.incoming) incomingLink(change.kind, change.removed, change.to)
        else quiet("${linkVerb(change.kind, change.removed)} ") + Part.Issue(change.to)
    is Change.Title -> quiet("renamed it from ") + Part.Name("“${change.from}”")
    is Change.Description -> quiet("edited the ") + Part.Edit("description")
    Change.Paused -> quiet("paused the issue")
    Change.Resumed -> quiet("resumed the issue")
    is Change.Claimed -> quiet("claimed this${change.label?.takeIf { it.isNotEmpty() }?.let { "$DOT$it" }.orEmpty()}")
    Change.Released -> quiet("released the claim")
    Change.Restored -> quiet("restored the issue after deleting it")
    is Change.Moved -> quiet("moved this from ") + Part.Value(change.from)
    Change.MoveUndone -> quiet("undid the move")
    is Change.Reopened -> names.request(change.requestId)?.let { quiet("took back the answer to ") + Part.Name("“$it”") } ?: quiet("took back the answer")
    is Change.File -> quiet(
        when (change.how) {
            FileHow.Added -> "attached "
            FileHow.Removed -> "removed "
            FileHow.Restored -> "restored "
        },
    ) + Part.Name(change.name)
}

/**
 * A whole line of Activity: who did it, then what. Under an icon instead of their avatar, who did it shows it in the
 * sentence. A recurring copy's creation is nobody's doing, so it names no one.
 */
fun lineParts(change: Change, actor: String, names: ChangeNames): List<Part> {
    val what = changeParts(change, actor, names)
    val who = when (change) {
        Change.CreatedByRecurrence -> return what
        Change.Paused, Change.Resumed -> Part.Person(actor, names.member(actor))
        else -> Part.Actor(actor, names.member(actor))
    }
    return listOf(who, Part.Quiet(" ")) + what
}

/** What the line of a mention from another issue says after the name of who wrote it. */
fun mentionParts(from: String, title: String?): List<Part> = quiet("mentioned this in ") + Part.Issue(from, title)

fun changeSentence(change: Change, actor: String, names: ChangeNames): String =
    changeParts(change, actor, names).joinToString("") { it.text }
