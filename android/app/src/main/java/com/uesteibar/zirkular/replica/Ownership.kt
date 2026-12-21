package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus

/* Who may move an issue, as the web says it before the server does (web/src/replica/ownership.ts). */

/** The agent an issue is assigned to when someone else may not move it, as the server decides it (law 13). */
fun lockOwner(r: Replica, issue: Issue, me: String): Member? {
    val owner = if (issue.assigneeId.isNullOrEmpty()) null else r.members[issue.assigneeId]
    return owner?.takeIf { it.isAgent && it.id != me }
}

/**
 * Whether `me` may send the issue to `status`: staying put and Backlog are always free,
 * and from Backlog the next step is Todo.
 */
fun mayMoveTo(r: Replica, issue: Issue, me: String, status: String): Boolean {
    if (status == issue.status || status == IssueStatus.Backlog.wire || lockOwner(r, issue, me) == null) return true
    return issue.status == IssueStatus.Backlog.wire && status == IssueStatus.Todo.wire
}

/** The server's refusal, word for word, so a local refusal reads the same. */
fun ownedMessage(name: String): String =
    "Assigned to $name. Only $name moves it; you can move it to Backlog, or from Backlog to Todo."

/** The tooltip of a disabled status. */
fun lockReason(name: String): String = "Assigned to $name"

/**
 * Why a drop on `status` is refused, as one calm line; null when it is allowed. Shown while dragging and in the toast.
 * The line names the one move still open from where the issue is: Todo from Backlog, Backlog from anywhere else.
 */
fun dropRefusal(r: Replica, issue: Issue, me: String, status: String): String? {
    if (mayMoveTo(r, issue, me, status)) return null
    val owner = lockOwner(r, issue, me) ?: return null
    val open = if (issue.status == IssueStatus.Backlog.wire) "Todo" else "Backlog"
    return "${lockReason(owner.name)} · $open only"
}
