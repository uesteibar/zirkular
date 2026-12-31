package com.uesteibar.zirkular.replica

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What an agent does on an issue now, as whatever runs it reports (law 42). No event tells of it: the sync stream sends
 * the whole set, which lives beside the replica and is never saved with it.
 */
@Serializable
data class AgentActivity(
    @SerialName("project_id") val projectId: String,
    @SerialName("issue_key") val issueKey: String,
    /** Who reported it: the agent the issue was assigned to. */
    val member: String,
    val state: String,
    val reason: String? = null,
    val since: Long,
    @SerialName("expires_at") val expiresAt: Long,
) {
    /** A turn runs now. Otherwise work waits for a free slot. */
    val working: Boolean get() = state == WORKING

    companion object {
        const val WORKING = "working"
    }
}

@Serializable
internal data class AgentActivities(val activities: List<AgentActivity>)

/**
 * What the agent of [issue] does at [now], if anything. The end of an activity comes with no message, and a change made
 * here shows before the server knows of it: both count at once. Keys repeat between workspaces, and the set has them all.
 */
fun List<AgentActivity>.of(issue: Issue, now: Long): AgentActivity? =
    firstOrNull { it.issueKey == issue.key && it.projectId == issue.projectId }
        ?.takeIf { it.member == issue.assigneeId && it.expiresAt > now && !isFinished(issue.status) }
