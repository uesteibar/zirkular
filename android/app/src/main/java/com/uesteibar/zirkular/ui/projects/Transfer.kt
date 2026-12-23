package com.uesteibar.zirkular.ui.projects

import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.projectIssues

/** What a project loses on its way to a workspace where not everyone is. */
data class LeftBehind(
    /** Issues whose assignee is not there. */
    val assigned: Int,
    /** Open requests from or to someone who is not there. */
    val requests: Int,
)

/** [there] holds the ids of the target's members. */
fun leftBehind(view: Replica, projectId: String, there: Set<String>): LeftBehind {
    val issues = projectIssues(view, projectId)
    val keys = issues.mapTo(HashSet()) { it.key }
    return LeftBehind(
        assigned = issues.count { it.assigneeId != null && it.assigneeId !in there },
        requests = view.requests.values.count { it.state == AgentRequest.PENDING && it.issueKey in keys && (it.from !in there || it.to !in there) },
    )
}

fun transferWarning(lost: LeftBehind, target: String): List<String> = listOfNotNull(
    when (lost.assigned) {
        0 -> null
        1 -> "1 issue is assigned to someone who is not in $target; it will be unassigned."
        else -> "${lost.assigned} issues are assigned to people who are not in $target; they will be unassigned."
    },
    when (lost.requests) {
        0 -> null
        1 -> "1 open request from or to someone who is not there will be withdrawn."
        else -> "${lost.requests} open requests from or to people who are not there will be withdrawn."
    },
)

/** Where a project of [open] can go: the server lets only an owner of both workspaces take it. */
fun transferTargets(workspaces: List<Workspace>, open: Workspace?): List<Workspace> =
    if (open?.isOwned != true) emptyList() else workspaces.filter { it.isOwned && it.id != open.id }
