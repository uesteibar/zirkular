package com.uesteibar.zirkular.ui.lists

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.AgentActivity
import com.uesteibar.zirkular.replica.Claim
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.of
import com.uesteibar.zirkular.ui.issue.rel

private const val SOMEONE = "someone"

/** How [rel] says an age under a minute. */
private const val NOW_AGE = "now"

/** What the assignee avatar of a card or row shows besides who it is. The rule of `web/src/views/assigneeState.ts`. */
data class AssigneeState(
    /** Someone holds the issue: a ring. */
    val claimed: Boolean,
    /** The wire state of a turn that runs or of work that waits for a free slot: a badge. */
    val activity: String?,
    /** All of it in words, or null when there is neither ring nor badge. */
    val words: String?,
)

/** [reported] is what the agent was last heard to do; one that has run out or lost its ground counts for nothing. */
fun assigneeState(issue: Issue, reported: AgentActivity?, members: Map<String, Member>, now: Long): AssigneeState {
    val claim = activeClaim(issue, now)
    val activity = listOfNotNull(reported).of(issue, now)
    val words = if (claim == null && activity == null) null else words(issue, claim, activity, members, now)
    return AssigneeState(claim != null, activity?.state, words)
}

private fun words(issue: Issue, claim: Claim?, activity: AgentActivity?, members: Map<String, Member>, now: Long): String {
    val assignee = issue.assigneeId?.let { members[it] }
    val doing = activity?.let { listOf(doing(it, now), it.reason) }.orEmpty()
    val parts = listOf(assignee?.short) + doing + claimWords(issue, claim, members)
    return parts.filterNot { it.isNullOrEmpty() }.joinToString(" · ")
}

private fun doing(activity: AgentActivity, now: Long): String {
    val age = rel(activity.since, now)
    return when {
        !activity.working -> "queued $age"
        age == NOW_AGE -> "working now"
        else -> "working for $age"
    }
}

/** `claimed · zk-auto`; the holder is named when it is not the assignee. */
private fun claimWords(issue: Issue, claim: Claim?, members: Map<String, Member>): List<String?> {
    if (claim == null) return listOf("not claimed")
    if (claim.member == issue.assigneeId) return listOf("claimed", claim.label)
    val claimedBy = if (issue.assigneeId != null) "claimed by" else "Claimed by"
    return listOf("$claimedBy ${members[claim.member]?.short ?: SOMEONE}", claim.label)
}
