package com.uesteibar.zirkular.ui.pickers

import com.uesteibar.zirkular.replica.ClosePlan
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.LinkProblem
import com.uesteibar.zirkular.replica.RelationKind
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.STATUS_FLOW
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.closePlan
import com.uesteibar.zirkular.replica.entersWaiting
import com.uesteibar.zirkular.replica.isFinished
import com.uesteibar.zirkular.replica.linkProblem
import com.uesteibar.zirkular.replica.lockOwner
import com.uesteibar.zirkular.replica.lockReason
import com.uesteibar.zirkular.replica.mayMoveTo
import com.uesteibar.zirkular.replica.ownedMessage
import com.uesteibar.zirkular.replica.parentOf

/*
 * What the property pickers offer and what a pick does, as plain data: the cards draw it, ZIR-84's context menu
 * can ask the same questions. Nothing here knows about the issue page.
 */

/** One row of the status picker. [refusal] is the server's reason when this person may not move the issue there. */
data class StatusOption(val status: String, val label: String, val selected: Boolean, val refusal: String?)

fun statusOptions(r: Replica, issue: Issue, me: String): List<StatusOption> {
    val owner = lockOwner(r, issue, me)
    return STATUS_FLOW.map { status ->
        StatusOption(
            status = status,
            label = STATUS_LABEL.getValue(status),
            selected = status == issue.status,
            refusal = if (mayMoveTo(r, issue, me, status) || owner == null) null else lockReason(owner.name),
        )
    }
}

/** The line that says why only Backlog, or Todo from Backlog, is open to this person, in the server's words; null when nothing is locked. */
fun ownershipNote(r: Replica, issue: Issue, me: String): String? = lockOwner(r, issue, me)?.let { ownedMessage(it.name) }

/** What a pick of a status leads to before anything is sent. */
sealed interface StatusStep {
    /** Nothing to ask: send the change. */
    data object Send : StatusStep

    /** A move into Waiting carries a note (law 22). */
    data object AskNote : StatusStep

    /** Closing a parent takes its open sub-issues along; [stay] are the agents' ones, which stay open. */
    data class AskClose(val close: List<Issue>, val stay: List<Issue>) : StatusStep
}

fun statusStep(r: Replica, issue: Issue, me: String, to: String): StatusStep {
    if (entersWaiting(issue, to)) return StatusStep.AskNote
    if (isFinished(to) && !isFinished(issue.status)) {
        val plan: ClosePlan = closePlan(r, issue.key, me)
        if (plan.close.isNotEmpty() || plan.stay.isNotEmpty()) return StatusStep.AskClose(plan.close, plan.stay)
    }
    return StatusStep.Send
}

/** One row of the parent picker. [problem] is why the issue cannot be the parent; the current parent has none. */
data class ParentOption(val issue: Issue, val current: Boolean, val problem: LinkProblem?)

/** The other issues, the most recently changed first, narrowed by [query] on key or title. */
fun parentOptions(r: Replica, key: String, query: String): List<ParentOption> {
    val current = parentOf(r, key)
    val needle = query.trim().lowercase()
    return r.issues.values
        .filter { it.key != key }
        .filter { needle.isEmpty() || it.key.lowercase().contains(needle) || it.title.lowercase().contains(needle) }
        .sortedByDescending { it.updatedAt }
        .map { issue ->
            val isCurrent = issue.key == current
            ParentOption(issue, isCurrent, if (isCurrent) null else linkProblem(r, LinkKind.PARENT, key, issue.key))
        }
}

/** One issue that could be the other end of a relation; [problem] says why it cannot. */
data class RelationOption(val issue: Issue, val problem: LinkProblem?)

/** The other issues of the same project, the most recently changed first, narrowed by [query] on key or title. */
fun relationOptions(r: Replica, kind: RelationKind, key: String, query: String): List<RelationOption> {
    val project = r.issues[key]?.projectId
    val needle = query.trim().lowercase()
    return r.issues.values
        .filter { it.key != key && it.projectId == project }
        .filter { needle.isEmpty() || it.key.lowercase().contains(needle) || it.title.lowercase().contains(needle) }
        .sortedByDescending { it.updatedAt }
        .map { issue ->
            val link = kind.link(key, issue.key)
            RelationOption(issue, linkProblem(r, link.kind, link.from, link.to))
        }
}

/** The name to create a label with: trimmed, and only when no label has it already (case aside). Null otherwise. */
fun newLabelName(existing: List<String>, typed: String): String? {
    val name = typed.trim()
    return name.takeIf { it.isNotEmpty() && existing.none { e -> e.equals(it, ignoreCase = true) } }
}
