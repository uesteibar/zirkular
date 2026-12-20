package com.uesteibar.zirkular.ui.lists

import androidx.compose.runtime.Immutable
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Claim
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.Progress
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.WaitingOn
import com.uesteibar.zirkular.replica.isFinished
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Claim freshness (`web/src/replica/claims.ts`), status lookup, due-date formatting
 * (`web/src/ui/dueDate.ts`), and O(1) pre-indexed marks for 600-issue 60fps scrolling.
 */

private val STATUS_BY_WIRE: Map<String, IssueStatus> = IssueStatus.entries.associateBy { it.wire }
private val CLOSED_STATUSES = setOf(IssueStatus.Done.wire, IssueStatus.Canceled.wire)
private val SHORT_SAME_YEAR = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private val SHORT_OTHER_YEAR = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

/** Precomputed O(1) lookup tables for parent crumbs, sub-issue progress, open blockers, and waiting marks. */
@Immutable
class IssueMarksIndex(
    val parentTitleByChild: Map<String, String>,
    val subProgressByParent: Map<String, Progress>,
    val hasOpenBlockers: Set<String>,
    val waitingByIssue: Map<String, WaitingOn>,
) {
    companion object {
        fun build(view: Replica, me: String): IssueMarksIndex {
            val parentTitleByChild = HashMap<String, String>()
            val subCounts = HashMap<String, IntArray>() // [done, total]
            val hasOpenBlockers = HashSet<String>()

            for (link in view.links) {
                when (link.kind) {
                    LinkKind.PARENT -> {
                        val parent = view.issues[link.to]
                        val child = view.issues[link.from]
                        if (parent != null && link.from !in parentTitleByChild) {
                            parentTitleByChild[link.from] = parent.title
                        }
                        if (child != null) {
                            val counts = subCounts.getOrPut(link.to) { IntArray(2) }
                            counts[1] += 1
                            if (isFinished(child.status)) counts[0] += 1
                        }
                    }
                    LinkKind.BLOCKS -> {
                        val blocker = view.issues[link.from]
                        if (blocker != null && !isFinished(blocker.status)) {
                            hasOpenBlockers += link.to
                        }
                    }
                }
            }

            val subProgressByParent = HashMap<String, Progress>(subCounts.size)
            for ((parentKey, counts) in subCounts) {
                subProgressByParent[parentKey] = Progress(done = counts[0], total = counts[1])
            }

            val pendingByIssue = HashMap<String, MutableList<AgentRequest>>()
            for (req in view.requests.values) {
                if (req.state == AgentRequest.PENDING) {
                    pendingByIssue.getOrPut(req.issueKey) { ArrayList(2) }.add(req)
                }
            }
            val waitingByIssue = HashMap<String, WaitingOn>(pendingByIssue.size)
            for ((issueKey, pending) in pendingByIssue) {
                pending.sortBy { it.createdAt }
                val mine = pending.any { it.to == me }
                waitingByIssue[issueKey] = WaitingOn(mine = mine, who = if (mine) me else pending.first().to)
            }

            return IssueMarksIndex(
                parentTitleByChild = parentTitleByChild,
                subProgressByParent = subProgressByParent,
                hasOpenBlockers = hasOpenBlockers,
                waitingByIssue = waitingByIssue,
            )
        }
    }
}

/** Fast O(1) lookup from wire status to [IssueStatus], defaulting to Backlog for unknown future statuses. */
fun issueStatusOf(wire: String): IssueStatus = STATUS_BY_WIRE[wire] ?: IssueStatus.Backlog

/** A claim past its expiry counts as free: the server never sends an event for expiry. */
fun isClaimStale(claim: Claim, nowMs: Long): Boolean = claim.expiresAt <= nowMs

/** The claim currently in force on [issue], or null if none or stale. */
fun activeClaim(issue: Issue, nowMs: Long): Claim? =
    issue.claim?.takeIf { !isClaimStale(it, nowMs) }

fun isClosedStatus(status: String): Boolean = status in CLOSED_STATUSES

/** Past its calendar day and still open. Today is not overdue yet. */
fun isDueOverdue(dueDate: String?, status: String, today: LocalDate = LocalDate.now()): Boolean {
    if (dueDate.isNullOrEmpty() || isClosedStatus(status)) return false
    val parsed = runCatching { LocalDate.parse(dueDate) }.getOrNull() ?: return false
    return parsed.isBefore(today)
}

/** "Dec 20", or "Dec 20, 2027" when in a different year from [today]. */
fun formatDueLabel(dueDate: String, today: LocalDate = LocalDate.now()): String {
    val parsed = runCatching { LocalDate.parse(dueDate) }.getOrNull() ?: return dueDate
    return if (parsed.year == today.year) {
        parsed.format(SHORT_SAME_YEAR)
    } else {
        parsed.format(SHORT_OTHER_YEAR)
    }
}
