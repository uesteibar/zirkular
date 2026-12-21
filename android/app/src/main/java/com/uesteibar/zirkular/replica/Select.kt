package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus

/*
 * The web's selectors (web/src/replica/select.ts). A status is its wire name, as in [Issue.status].
 * Where the web tests a value for truth (`!epicId`, `!m.revoked_at`), an empty text and a zero count
 * as absent here too.
 */

/** The name of each status, by wire name. */
val STATUS_LABEL: Map<String, String> = listOf(
    IssueStatus.InReview,
    IssueStatus.InProgress,
    IssueStatus.Waiting,
    IssueStatus.Todo,
    IssueStatus.Backlog,
    IssueStatus.Done,
    IssueStatus.Canceled,
).associate { it.wire to it.label }

/** The order of the list view and of the status menu. */
val LIST_ORDER: List<String> = listOf(
    IssueStatus.InReview.wire,
    IssueStatus.Waiting.wire,
    IssueStatus.InProgress.wire,
    IssueStatus.Todo.wire,
    IssueStatus.Backlog.wire,
    IssueStatus.Done.wire,
    IssueStatus.Canceled.wire,
)

/** How hard an issue is, as the server names it. */
object Complexity {
    const val TRIVIAL = "trivial"
    const val MID = "mid"
    const val DEEP = "deep"
}

val COMPLEXITY_LABEL: Map<String, String> = mapOf(
    Complexity.TRIVIAL to "Trivial",
    Complexity.MID to "Mid",
    Complexity.DEEP to "Deep",
)

/** What each value means, in words that do not assume code: the note in the picker. */
val COMPLEXITY_MEANING: Map<String, String> = mapOf(
    Complexity.TRIVIAL to "Clear and mechanical",
    Complexity.MID to "Needs some judgement",
    Complexity.DEEP to "Ambiguous or high stakes",
)

val COMPLEXITIES: List<String> = listOf(Complexity.TRIVIAL, Complexity.MID, Complexity.DEEP)

val STATUS_FLOW: List<String> = listOf(
    IssueStatus.Backlog.wire,
    IssueStatus.Todo.wire,
    IssueStatus.InProgress.wire,
    IssueStatus.Waiting.wire,
    IssueStatus.InReview.wire,
    IssueStatus.Done.wire,
    IssueStatus.Canceled.wire,
)

private const val DONE_RECENT_MS = 24 * 60 * 60 * 1000L

/** Issues by rank: plain string comparison, code unit by code unit, as the web's `<` on strings. */
val byRank: Comparator<Issue> = compareBy { it.rank }

/** The members of one kind that are not revoked, in the order they joined. */
fun activeMembers(r: Replica, kind: String): List<Member> =
    r.members.values.filter { it.kind == kind && (it.revokedAt ?: 0L) == 0L }.sortedBy { it.createdAt }

fun issuesOf(r: Replica): List<Issue> = r.issues.values.toList()

fun projectIssues(r: Replica, projectId: String, epicId: String? = null): List<Issue> =
    issuesOf(r).filter { it.projectId == projectId && (epicId.isNullOrEmpty() || it.epicId == epicId) }

/** The epics of a project, archived or not. */
fun everyEpic(r: Replica, projectId: String): List<Epic> =
    r.epics.values.filter { it.projectId == projectId }.sortedBy { it.createdAt }

/** The epics people can pick, filter by and see in lists: the ones not archived. */
fun projectEpics(r: Replica, projectId: String): List<Epic> = everyEpic(r, projectId).filter { !it.archived }

/** The archived epics of a project, in the order they were made. */
fun archivedEpics(r: Replica, projectId: String): List<Epic> = everyEpic(r, projectId).filter { it.archived }

/** The recurrences anyone may see: those of a deleted project stay in the replica until it comes back or a snapshot. */
fun visibleRecurrences(r: Replica): List<Recurrence> = r.recurrences.values.filter { it.projectId in r.projects }

/** A project's recurrences, newest first, as the server lists them. */
fun projectRecurrences(r: Replica, projectId: String): List<Recurrence> =
    if (projectId !in r.projects) emptyList() else r.recurrences.values.filter { it.projectId == projectId }.sortedByDescending { it.createdAt }

private val FINISHED = setOf(IssueStatus.Done.wire, IssueStatus.Canceled.wire)

/** Finished issues out of all of them; `share` is `done / total`, 0 for none. */
data class EpicProgress(val done: Int, val total: Int, val share: Double)

/** How far along an epic is: finished issues, out of all of them. */
fun epicProgress(issues: List<Issue>): EpicProgress {
    val done = issues.count { it.status in FINISHED }
    return EpicProgress(done = done, total = issues.size, share = if (issues.isEmpty()) 0.0 else done.toDouble() / issues.size)
}

fun sortedProjects(r: Replica): List<Project> = r.projects.values.sortedBy { it.createdAt }

/** Requests a human has to answer, oldest first. */
fun pendingFor(r: Replica, memberId: String): List<AgentRequest> =
    r.requests.values.filter { it.to == memberId && it.state == AgentRequest.PENDING }.sortedBy { it.createdAt }

/** Requests a human has answered, in the order they were answered. */
fun answeredFor(r: Replica, memberId: String): List<AgentRequest> =
    r.requests.values.filter { it.to == memberId && it.state == AgentRequest.ANSWERED }.sortedBy { it.answer?.at ?: 0L }

fun pendingOnIssue(r: Replica, key: String): List<AgentRequest> =
    r.requests.values.filter { it.issueKey == key && it.state == AgentRequest.PENDING }

/** Whether one of the pending requests is for me, and who answers: me, or the one who has waited longest. */
data class WaitingOn(val mine: Boolean, val who: String)

/** Who an issue is waiting on: me when any pending request is for me, else the one who has waited longest. */
fun waitingOn(r: Replica, key: String, me: String): WaitingOn? {
    val pending = pendingOnIssue(r, key).sortedBy { it.createdAt }
    if (pending.isEmpty()) return null
    val mine = pending.any { it.to == me }
    return WaitingOn(mine = mine, who = if (mine) me else pending.first().to)
}

/** Pausing tells agents to stop, so it is offered where an agent has the issue, and always while one is paused. */
fun pauseOffered(r: Replica, key: String): Boolean {
    val issue = r.issues[key] ?: return false
    if (!issue.pausedBy.isNullOrEmpty()) return true
    return !issue.assigneeId.isNullOrEmpty() && r.members[issue.assigneeId]?.isAgent == true
}

fun openCount(r: Replica, memberId: String): Int =
    issuesOf(r).count { it.assigneeId == memberId && it.status !in FINISHED }

/** How many of the issues went to Done in the day before `now` (epoch ms). */
fun doneRecent(issues: List<Issue>, now: Long): Int =
    issues.count { it.status == IssueStatus.Done.wire && now - it.updatedAt < DONE_RECENT_MS }

/** The number in an issue key (`ZIR-12` is 12); null where the key has none, where the web has `NaN`. */
fun issueNumberKey(key: String): Long? = key.split(KEY_DASH).getOrNull(1)?.toLongOrNull()

private const val KEY_DASH = '-'
