package com.uesteibar.zirkular.ui.lists

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.AgentActivity
import com.uesteibar.zirkular.replica.Claim
import com.uesteibar.zirkular.replica.Issue
import org.junit.Assert.assertEquals
import org.junit.Test

private const val MINUTE = 60_000L
private const val NOW = 10 * MINUTE

/** The rule of `web/src/views/assigneeState.test.ts`: which of ring and badge shows, and the words. */
class AssigneeStateTest {
    private val tenex = Member(id = "tenex", kind = "agent", name = "Tenex", short = "Tenex", avatar = "star", createdAt = 1)
    private val ane = Member(id = "ane", kind = "human", name = "Ane", short = "Ane", avatar = "AN", createdAt = 2)
    private val members = listOf(tenex, ane).associateBy { it.id }

    private val claim = Claim(member = "tenex", session = "s1", label = "zk-auto", expiresAt = 20 * MINUTE, renewedAt = 0)
    private val working = AgentActivity("p1", "APP-1", "tenex", AgentActivity.WORKING, since = 6 * MINUTE, expiresAt = 20 * MINUTE)
    private val queued = working.copy(state = QUEUED, since = 9 * MINUTE, reason = "Agent limit: 3 sessions at once")

    private val issue = Issue(
        key = "APP-1", projectId = "p1", number = 1, title = "Paint", status = "in_progress", assigneeId = "tenex",
        rank = "M", creatorId = "ane", createdAt = 1, updatedAt = 1,
    )

    private fun of(issue: Issue, activity: AgentActivity? = null) = assigneeState(issue, activity, members, NOW)

    @Test
    fun theRingAndTheBadgeAreIndependentAndEachOfTheSixIsSaidInWords() {
        val queuedWords = "Tenex · queued 1m · Agent limit: 3 sessions at once"
        val cases = listOf(
            Triple(null, null, AssigneeState(claimed = false, activity = null, words = null)),
            Triple(null, queued, AssigneeState(false, QUEUED, "$queuedWords · not claimed")),
            Triple(null, working, AssigneeState(false, AgentActivity.WORKING, "Tenex · working for 4m · not claimed")),
            Triple(claim, null, AssigneeState(true, null, "Tenex · claimed · zk-auto")),
            Triple(claim, queued, AssigneeState(true, QUEUED, "$queuedWords · claimed · zk-auto")),
            Triple(claim, working, AssigneeState(true, AgentActivity.WORKING, "Tenex · working for 4m · claimed · zk-auto")),
        )
        cases.forEach { (held, activity, expected) -> assertEquals(expected, of(issue.copy(claim = held), activity)) }
    }

    @Test
    fun aClaimThatHasRunOutShowsNothing() {
        val stale = issue.copy(claim = claim.copy(expiresAt = NOW))
        assertEquals(AssigneeState(false, null, null), of(stale))
        assertEquals("Tenex · working for 4m · not claimed", of(stale, working).words)
    }

    @Test
    fun anActivityThatHasRunOutShowsNothing() {
        val expired = working.copy(expiresAt = NOW)
        assertEquals(AssigneeState(false, null, null), of(issue, expired))
        assertEquals(AssigneeState(true, null, "Tenex · claimed · zk-auto"), of(issue.copy(claim = claim), expired))
    }

    @Test
    fun whatBeganUnderAMinuteAgoIsNow() {
        assertEquals("Tenex · working now · not claimed", of(issue, working.copy(since = NOW)).words)
        assertEquals("Tenex · queued now · not claimed", of(issue, queued.copy(since = NOW, reason = null)).words)
    }

    @Test
    fun aHolderWhoIsNotTheAssigneeIsNamed() {
        val held = claim.copy(member = "ane", label = null)
        assertEquals("Tenex · claimed by Ane", of(issue.copy(claim = held)).words)
        assertEquals("Claimed by Ane", of(issue.copy(claim = held, assigneeId = null)).words)
        assertEquals("Tenex · claimed by someone", of(issue.copy(claim = held.copy(member = "gone"))).words)
    }

    @Test
    fun aPersonGetsTheRingForAClaimAndNoBadge() {
        val held = issue.copy(assigneeId = "ane", claim = claim.copy(member = "ane", label = null))
        assertEquals(AssigneeState(true, null, "Ane · claimed"), of(held, working))
    }

    private companion object {
        const val QUEUED = "queued"
    }
}
