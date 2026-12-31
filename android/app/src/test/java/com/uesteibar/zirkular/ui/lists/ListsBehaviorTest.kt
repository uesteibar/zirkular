package com.uesteibar.zirkular.ui.lists

import com.uesteibar.zirkular.replica.withoutSubIssues
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.AgentActivity
import com.uesteibar.zirkular.replica.Claim
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.IssueLink
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.LanePatch
import com.uesteibar.zirkular.replica.Placement
import com.uesteibar.zirkular.replica.Progress
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.SetTo
import com.uesteibar.zirkular.replica.dropRefusal
import com.uesteibar.zirkular.replica.of
import com.uesteibar.zirkular.replica.ownedMessage
import com.uesteibar.zirkular.replica.planMove
import com.uesteibar.zirkular.ui.components.projectIconOf
import com.uesteibar.zirkular.ui.icons.ZkIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListsBehaviorTest {
    private val ada = Member(id = "m-ada", kind = "human", name = "Ada Stone", short = "Ada", avatar = "AS", createdAt = 100)
    private val bo = Member(id = "m-bo", kind = "human", name = "Bo Reyes", short = "Bo", avatar = "BR", createdAt = 200)
    private val bot = Member(id = "m-bot", kind = "agent", name = "Tenex", short = "Tenex", avatar = "star", createdAt = 50)

    private val sharedProject = Project(id = "p-zir", key = "ZIR", name = "Zirkular", nextNumber = 10, createdAt = 100, icon = "rocket")
    private val personalProject = Project(id = "p-own", key = "ADA", name = "Personal", nextNumber = 5, createdAt = 300, ownerId = ada.id, icon = "rocket")
    private val otherProject = Project(id = "p-ops", key = "OPS", name = "Ops", nextNumber = 4, createdAt = 200, icon = "unknown-future-icon")

    private val epicActive = Epic(id = "e-1", projectId = sharedProject.id, name = "Android", createdAt = 100, archived = false)
    private val epicArchived = Epic(id = "e-arch", projectId = sharedProject.id, name = "Legacy", createdAt = 50, archived = true)
    private val epicEmpty = Epic(id = "e-empty", projectId = sharedProject.id, name = "Empty", createdAt = 200, archived = false)

    private fun issue(
        key: String,
        projectId: String = sharedProject.id,
        status: IssueStatus = IssueStatus.Todo,
        rank: String = "M",
        epicId: String? = null,
        assigneeId: String? = null,
        labels: List<String> = emptyList(),
        claim: Claim? = null,
        dueDate: String? = null,
    ) = Issue(
        key = key,
        projectId = projectId,
        number = key.substringAfter('-').toLong(),
        epicId = epicId,
        title = "Issue $key",
        status = status.wire,
        assigneeId = assigneeId,
        dueDate = dueDate,
        labels = labels,
        rank = rank,
        creatorId = ada.id,
        createdAt = 1000,
        updatedAt = 1000,
        claim = claim,
    )

    private fun sampleReplica(vararg issues: Issue) = Replica(
        members = listOf(ada, bo, bot).associateBy { it.id },
        projects = listOf(sharedProject, personalProject, otherProject).associateBy { it.id },
        epics = listOf(epicActive, epicArchived, epicEmpty).associateBy { it.id },
        labels = listOf("android", "bug", "ux"),
        issues = issues.associateBy { it.key },
    )

    @Test
    fun whatAnAgentDoesShowsUntilItRunsOutAndNotOnceTheIssueIsClosedOrSomeoneElses() {
        val issue = issue("ZIR-1", status = IssueStatus.InProgress, assigneeId = bot.id)
        val working = AgentActivity(sharedProject.id, "ZIR-1", bot.id, AgentActivity.WORKING, since = 100, expiresAt = 200)
        val inAnotherWorkspace = working.copy(projectId = "p-other", state = "queued")
        val all = listOf(inAnotherWorkspace, working)

        assertEquals(working, all.of(issue, now = 199))
        assertNull(all.of(issue, now = 200))
        assertNull(all.of(issue.copy(status = IssueStatus.Done.wire), now = 150))
        assertNull(all.of(issue.copy(assigneeId = bo.id), now = 150))
        assertNull(all.of(issue("ZIR-2", assigneeId = bot.id), now = 150))
    }

    @Test
    fun subIssueProgressCountsDoneAndCanceledOutOfAllAndIsAbsentWithoutSubIssues() {
        val replica = sampleReplica(
            issue("ZIR-1"),
            issue("ZIR-2", status = IssueStatus.Done),
            issue("ZIR-3", status = IssueStatus.Canceled),
            issue("ZIR-4", status = IssueStatus.InProgress),
            issue("ZIR-5"),
        ).copy(links = listOf("ZIR-2", "ZIR-3", "ZIR-4").map { IssueLink(from = it, to = "ZIR-1", kind = LinkKind.PARENT) })

        val progress = IssueMarksIndex.build(replica, ada.id).subProgressByParent

        assertEquals(Progress(done = 2, total = 3), progress["ZIR-1"])
        assertNull(progress["ZIR-5"])
    }

    @Test
    fun anIssueIsBlockedOnlyWhileABlockerInTheReplicaIsNotDoneOrCanceled() {
        val blocked = issue("ZIR-1")
        val open = issue("ZIR-2")
        val done = issue("ZIR-3", status = IssueStatus.Done)
        val canceled = issue("ZIR-4", status = IssueStatus.Canceled)
        fun marked(vararg blockers: String): Boolean {
            val replica = sampleReplica(blocked, open, done, canceled)
                .copy(links = blockers.map { IssueLink(from = it, to = blocked.key, kind = LinkKind.BLOCKS) })
            return blocked.key in IssueMarksIndex.build(replica, ada.id).hasOpenBlockers
        }

        assertTrue(marked("ZIR-2"))
        assertTrue(marked("ZIR-3", "ZIR-2"))
        assertFalse(marked("ZIR-3"))
        assertFalse(marked("ZIR-4"))
        assertFalse(marked("ZIR-99"))
        assertFalse(marked())
    }

    @Test
    fun withoutSubIssuesDropsIssuesWithAParentLink() {
        val parent = issue("ZIR-1")
        val sub = issue("ZIR-2", assigneeId = ada.id)
        val plain = issue("ZIR-3", assigneeId = ada.id)
        val replica = sampleReplica(parent, sub, plain).copy(
            links = listOf(IssueLink(kind = LinkKind.PARENT, from = sub.key, to = parent.key)),
        )
        assertEquals(listOf("ZIR-1", "ZIR-3"), withoutSubIssues(listOf(parent, sub, plain), replica.links).map { it.key })
    }

    @Test
    fun showSubIssuesIsOnUntilToggled() {
        val persisted = mutableListOf<Boolean>()
        val state = ListsUiState(onPersistShowSubIssues = { persisted.add(it) })
        assertTrue(state.showSubIssues)
        state.toggleSubIssues()
        assertFalse(state.showSubIssues)
        assertEquals(listOf(false), persisted)
    }

    @Test
    fun savedShowSubIssuesHydratesUnlessTheSessionAlreadyToggledIt() {
        val untouched = ListsUiState()
        untouched.hydrateShowSubIssues(false)
        assertFalse(untouched.showSubIssues)

        val toggled = ListsUiState()
        toggled.toggleSubIssues()
        toggled.hydrateShowSubIssues(true)
        assertFalse("a late load does not undo this session's toggle", toggled.showSubIssues)
    }

    @Test
    fun timelineOrderDefaultsToNewestAndToggles() {
        val state = ListsUiState()
        assertTrue(state.timelineNewestFirst)
        state.toggleTimelineOrder()
        assertFalse(state.timelineNewestFirst)
        state.toggleTimelineOrder()
        assertTrue(state.timelineNewestFirst)
    }

    @Test
    fun eachPageOffersItsOwnGroupings() {
        val state = ListsUiState()
        state.selectGrouping(onAll = false, Grouping.Epic)
        assertEquals(Grouping.Epic, state.groupingFor(onAll = false))
        assertEquals(Grouping.Project, state.groupingFor(onAll = true))
        assertEquals(listOf(Grouping.Project, Grouping.None, Grouping.Assignee), availableGroupings(onAll = true))
    }

    @Test
    fun laneDefsForEpicAssigneeAndProjectMatchWebOrder() {
        val i1 = issue("ZIR-1", epicId = epicActive.id, assigneeId = bot.id)
        val i2 = issue("ZIR-2", epicId = epicArchived.id, assigneeId = ada.id)
        val i3 = issue("ZIR-3", epicId = null, assigneeId = null)
        val i4 = issue("ADA-1", projectId = personalProject.id, assigneeId = ada.id)
        val iCanceled = issue("OPS-1", projectId = otherProject.id, status = IssueStatus.Canceled)
        val r = sampleReplica(i1, i2, i3, i4, iCanceled)

        // Epic lanes: archived comes first by createdAt, active next, empty omitted, No epic last.
        val epicLanes = laneDefs(r, sharedProject.id, listOf(i1, i2, i3), Grouping.Epic, ada.id)
        assertEquals(listOf(epicArchived.id, epicActive.id, NO_LANE), epicLanes.map { it.id })
        assertEquals("Legacy (archived)", epicLanes[0].label)
        assertNull("archived epic refuses drops", epicLanes[0].set)
        assertEquals(LanePatch(epicId = SetTo(epicActive.id)), epicLanes[1].set)
        assertEquals(LanePatch(epicId = SetTo(null)), epicLanes[2].set)

        // Assignee lanes: humans first (createdAt order), then agents, then No assignee.
        val assigneeLanes = laneDefs(r, sharedProject.id, listOf(i1, i2, i3), Grouping.Assignee, ada.id)
        assertEquals(listOf(ada.id, bot.id, NO_LANE), assigneeLanes.map { it.id })

        // Project lanes: personal project first, canceled-only project hidden unless includeCanceled=true.
        val projectLanes = laneDefs(r, null, listOf(i1, i4, iCanceled), Grouping.Project, ada.id, includeCanceled = false)
        assertEquals(listOf(personalProject.id, sharedProject.id), projectLanes.map { it.id })
        val withCanceled = laneDefs(r, null, listOf(i1, i4, iCanceled), Grouping.Project, ada.id, includeCanceled = true)
        assertEquals(listOf(personalProject.id, sharedProject.id, otherProject.id), withCanceled.map { it.id })
    }

    @Test
    fun neighborsAtAndPlanMoveHandleReorderCrossColumnAndLanePatch() {
        val a = issue("ZIR-1", status = IssueStatus.Todo, rank = "B", epicId = epicActive.id)
        val b = issue("ZIR-2", status = IssueStatus.Todo, rank = "F", epicId = epicActive.id)
        val c = issue("ZIR-3", status = IssueStatus.Todo, rank = "N", epicId = null)
        val other = issue("OPS-1", projectId = otherProject.id, status = IssueStatus.Todo, rank = "D")
        val r = sampleReplica(a, b, c, other)

        // Skipping ineligible cross-project neighbors
        val at = neighborsAt(listOf("ZIR-1", "OPS-1", "ZIR-2"), index = 1) { r.issues[it]?.projectId == sharedProject.id }
        assertEquals(Placement(before = "ZIR-2", after = "ZIR-1"), at)

        // Move ZIR-3 above ZIR-2 in same column and into epicActive lane
        val lane = Lane(id = epicActive.id, label = "Android", set = LanePatch(epicId = SetTo(epicActive.id)), match = { it.epicId == epicActive.id })
        val drop = dropOnto(lane, IssueStatus.Todo.wire, Placement(before = "ZIR-2", after = "ZIR-1"))
        val plan = planMove(r, "ZIR-3", drop)
        assertNotNull(plan)
        assertNull("same status omits status in move body", plan!!.move?.status)
        assertEquals("ZIR-2", plan.move?.before)
        assertEquals("ZIR-1", plan.move?.after)
        assertEquals(LanePatch(epicId = SetTo(epicActive.id)), plan.patch)
        val rank = plan.rank!!
        assertTrue(rank > a.rank && rank < b.rank)
    }

    @Test
    fun ownershipRuleLocksAgentIssueToBacklogOnly() {
        val agentIssue = issue("ZIR-9", status = IssueStatus.InProgress, assigneeId = bot.id)
        val r = sampleReplica(agentIssue)

        assertNull("same status allowed", dropRefusal(r, agentIssue, ada.id, IssueStatus.InProgress.wire))
        assertNull("Backlog allowed", dropRefusal(r, agentIssue, ada.id, IssueStatus.Backlog.wire))
        assertEquals("Assigned to Tenex · Backlog only", dropRefusal(r, agentIssue, ada.id, IssueStatus.InReview.wire))
        assertEquals(
            "Assigned to Tenex. Only Tenex moves it; you can move it to Backlog, or from Backlog to Todo.",
            ownedMessage(bot.name),
        )
    }

    @Test
    fun ownershipRuleOpensTodoFromBacklogOnly() {
        val agentIssue = issue("ZIR-9", status = IssueStatus.Backlog, assigneeId = bot.id)
        val r = sampleReplica(agentIssue)

        assertNull("Todo allowed from Backlog", dropRefusal(r, agentIssue, ada.id, IssueStatus.Todo.wire))
        assertEquals("Assigned to Tenex · Todo only", dropRefusal(r, agentIssue, ada.id, IssueStatus.InProgress.wire))
    }

    @Test
    fun claimsActiveVsStale() {
        val now = 10_000L
        val fresh = issue("ZIR-1", claim = Claim(member = bot.id, session = "s1", expiresAt = 20_000L, renewedAt = 9_000L))
        val exactExpiry = issue("ZIR-2", claim = Claim(member = bot.id, session = "s2", expiresAt = 10_000L, renewedAt = 5_000L))
        val expired = issue("ZIR-3", claim = Claim(member = bot.id, session = "s3", expiresAt = 9_999L, renewedAt = 5_000L))

        assertNotNull(activeClaim(fresh, now))
        assertNull("claim expiring at now is stale", activeClaim(exactExpiry, now))
        assertNull("claim past expiry is stale", activeClaim(expired, now))
    }

    @Test
    fun projectIconResolvesPersonalSharedAndFallback() {
        assertEquals(ZkIcons.Lock, projectIconOf(personalProject))
        assertEquals(ZkIcons.Rocket, projectIconOf(sharedProject))
        assertEquals(ZkIcons.Box, projectIconOf(otherProject))
        assertEquals(ZkIcons.Box, projectIconOf(null))
    }

    @Test
    fun groupedListFollowsListOrderCollapsesDoneAndHidesCanceled() {
        val now = 2_000_000_000L
        val todo = issue("ZIR-1", status = IssueStatus.Todo, rank = "B")
        val review = issue("ZIR-2", status = IssueStatus.InReview, rank = "A")
        val done = issue("ZIR-3", status = IssueStatus.Done, rank = "A").copy(updatedAt = now - 60_000L)
        val canceled = issue("ZIR-4", status = IssueStatus.Canceled, rank = "A")

        // Default: Done collapsed (shows header + 24h count, no row), Canceled hidden with footer
        val collapsed = buildGroupedListItems(
            issues = listOf(todo, review, done, canceled),
            doneOpen = false,
            canceledOpen = false,
            nowMs = now,
        )
        val headers = collapsed.filterIsInstance<GroupedListItem.StatusHeader>()
        assertEquals(listOf(IssueStatus.InReview.wire, IssueStatus.Todo.wire, IssueStatus.Done.wire), headers.map { it.status })
        assertFalse(headers.last().open)
        assertEquals(1, headers.last().recentDoneCount)
        assertEquals(listOf("ZIR-2", "ZIR-1"), collapsed.filterIsInstance<GroupedListItem.IssueRow>().map { it.issue.key })
        val footer = collapsed.filterIsInstance<GroupedListItem.ShowCanceledFooter>().single()
        assertEquals(1, footer.count)

        // Expanded: Done & Canceled rows both visible, footer gone
        val expanded = buildGroupedListItems(
            issues = listOf(todo, review, done, canceled),
            doneOpen = true,
            canceledOpen = true,
            nowMs = now,
        )
        assertEquals(listOf("ZIR-2", "ZIR-1", "ZIR-3", "ZIR-4"), expanded.filterIsInstance<GroupedListItem.IssueRow>().map { it.issue.key })
        assertTrue(expanded.filterIsInstance<GroupedListItem.ShowCanceledFooter>().isEmpty())
    }

    @Test
    fun aGroupedListHasALaneForEachWithItsDividersAndAClosedOneKeepsItsRows() {
        val issues = listOf(
            issue("ZIR-1", status = IssueStatus.Todo, rank = "A").copy(epicId = "e1"),
            issue("ZIR-2", status = IssueStatus.InReview, rank = "B").copy(epicId = "e1"),
            issue("ZIR-3", status = IssueStatus.Todo, rank = "C").copy(epicId = "e2"),
            issue("ZIR-4", status = IssueStatus.Canceled, rank = "D").copy(epicId = "e2"),
        )
        val lanes = listOf("e1", "e2").map { id -> Lane(id, id, match = { it.epicId == id }) }
        fun keys(closed: String?) = buildGroupedListItems(
            issues, doneOpen = false, canceledOpen = false, nowMs = 0L, lanes = lanes, grouping = Grouping.Epic, isLaneClosed = { it == closed },
        ).map { it.itemKey }

        val e1 = listOf("lane:e1", "hdr:e1:in_review", "issue:e1:ZIR-2", "div:e1:todo", "hdr:e1:todo", "issue:e1:ZIR-1")
        val e2 = listOf("div:lane:e2", "lane:e2", "hdr:e2:todo", "issue:e2:ZIR-3")
        assertEquals(e1 + e2 + "footer:canceled", keys(closed = null))
        assertEquals(listOf("lane:e1") + e2 + "footer:canceled", keys(closed = "e1"))
        assertEquals(emptyList<GroupedListItem>(), buildGroupedListItems(emptyList(), doneOpen = true, canceledOpen = true, nowMs = 0L, lanes = lanes))
    }

    @Test
    fun canceledIssuesAFilterAsksForCannotBePutAway() {
        val canceled = listOf(issue("ZIR-4", status = IssueStatus.Canceled, rank = "A"))
        fun header(canceledCloses: Boolean) =
            buildGroupedListItems(canceled, doneOpen = false, canceledOpen = true, nowMs = 0L, canceledCloses = canceledCloses)
                .filterIsInstance<GroupedListItem.StatusHeader>().single()
        assertTrue(header(canceledCloses = true).collapsible)
        assertFalse(header(canceledCloses = false).collapsible)
    }
}
