package com.uesteibar.zirkular.widget

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.IssueLink
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.daily.DoneToggle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TodayWidgetModelTest {
    private val today = LocalDate.of(2026, 12, 21)
    private val me = Member(id = "m-me", kind = "human", name = "Ada", short = "Ada", avatar = "AD", createdAt = 1)
    private val bob = Member(id = "m-bob", kind = "human", name = "Bob", short = "Bob", avatar = "BO", createdAt = 1)
    private val personal = Project(id = "p-me", key = "ME", name = "Personal", nextNumber = 10, createdAt = 300, ownerId = me.id)
    private val zir = Project(id = "p-zir", key = "ZIR", name = "Zirkular", nextNumber = 10, createdAt = 200)

    private fun issue(
        key: String,
        projectId: String = zir.id,
        status: IssueStatus = IssueStatus.Todo,
        dueDate: String? = today.toString(),
        rank: String = "M",
        assigneeId: String? = me.id,
        recurrenceId: String? = null,
    ) = Issue(
        key = key,
        projectId = projectId,
        number = key.substringAfter('-').toLong(),
        title = "Title $key",
        status = status.wire,
        assigneeId = assigneeId,
        dueDate = dueDate,
        rank = rank,
        creatorId = me.id,
        createdAt = 1000,
        updatedAt = 1000,
        recurrenceId = recurrenceId,
    )

    private fun replica(vararg issues: Issue, links: List<IssueLink> = emptyList()) = Replica(
        members = listOf(me, bob).associateBy { it.id },
        projects = listOf(personal, zir).associateBy { it.id },
        issues = issues.associateBy { it.key },
        links = links,
    )

    private fun shape(content: TodayWidgetContent): List<String> = content.items.map { item ->
        when (item) {
            is TodayWidgetItem.Header -> "# ${item.label} ${item.count}"
            is TodayWidgetItem.Row -> listOfNotNull(item.issue.key, item.dueLabel, "checked".takeIf { item.checked }).joinToString(" ")
        }
    }

    @Test
    fun `my open issues due today and overdue, grouped like Daily, personal first`() {
        val view = replica(
            issue("ZIR-1", dueDate = "2026-12-20", rank = "B"),
            issue("ZIR-2", dueDate = "2026-12-15", rank = "A"),
            issue("ZIR-3", rank = "B"),
            issue("ZIR-4", rank = "A"),
            issue("ME-5", projectId = personal.id, status = IssueStatus.InProgress),
            issue("ME-6", projectId = personal.id, status = IssueStatus.Waiting, rank = "N"),
            issue("ZIR-7", status = IssueStatus.Done),
            issue("ZIR-8", status = IssueStatus.Canceled),
            issue("ZIR-9", dueDate = null),
            issue("ZIR-10", assigneeId = bob.id),
        )

        val content = todayWidgetContent(view, me.id, today, checks = emptyMap(), nowMs = 0)

        assertEquals(
            listOf(
                "# Overdue 2", "ZIR-2 Dec 15", "ZIR-1 Yesterday",
                "# Personal 2", "ME-5", "ME-6",
                "# Zirkular 2", "ZIR-4", "ZIR-3",
            ),
            shape(content),
        )
        assertTrue((content.items[0] as TodayWidgetItem.Header).strong)
        assertEquals(personal.id, (content.items[3] as TodayWidgetItem.Header).projectId)
    }

    @Test
    fun `a checked row keeps its place, checked, until its window ends`() {
        val open = issue("ZIR-1", status = IssueStatus.InProgress)
        val tap = tapCheck(replica(open, issue("ZIR-2")), me.id, open.key, checks = emptyMap(), nowMs = 1_000)!!
        assertEquals(DoneToggle.Send(IssueStatus.Done.wire), tap.toggle)

        val afterWrite = replica(open.copy(status = IssueStatus.Done.wire, rank = "Z"), issue("ZIR-2"))
        val during = todayWidgetContent(afterWrite, me.id, today, tap.checks, nowMs = 1_000 + CHECK_WINDOW_MS - 1)
        assertEquals(listOf("# Zirkular 2", "ZIR-1 checked", "ZIR-2"), shape(during))

        val after = todayWidgetContent(afterWrite, me.id, today, tap.checks, nowMs = 1_000 + CHECK_WINDOW_MS)
        assertEquals(listOf("# Zirkular 1", "ZIR-2"), shape(after))
    }

    @Test
    fun `a second tap inside the window takes the check back to the status it had`() {
        val open = issue("ZIR-1", status = IssueStatus.InProgress)
        val first = tapCheck(replica(open), me.id, open.key, checks = emptyMap(), nowMs = 1_000)!!
        val done = replica(open.copy(status = IssueStatus.Done.wire))

        val second = tapCheck(done, me.id, open.key, first.checks, nowMs = 2_000)!!

        assertEquals(DoneToggle.Send(IssueStatus.InProgress.wire), second.toggle)
        assertEquals(emptyMap<String, WidgetCheck>(), second.checks)
    }

    @Test
    fun `a check that needs a sheet first opens the issue in the app`() {
        val parent = issue("ZIR-1")
        val child = issue("ZIR-2", dueDate = null)
        val view = replica(parent, child, links = listOf(IssueLink(LinkKind.PARENT, child.key, parent.key)))

        val row = todayWidgetContent(view, me.id, today, checks = emptyMap(), nowMs = 0).items
            .filterIsInstance<TodayWidgetItem.Row>().single()

        assertEquals(CheckAction.OpenIssue, row.check)
    }

    @Test
    fun `a copy a recurrence already made is a repeating row`() {
        val copy = issue("ZIR-1", recurrenceId = "rec_1")
        val plain = issue("ZIR-2")

        val rows = todayWidgetContent(replica(copy, plain), me.id, today, checks = emptyMap(), nowMs = 0)
            .items.filterIsInstance<TodayWidgetItem.Row>().associateBy { it.issue.key }

        assertTrue(rows.getValue(copy.key).recurring)
        assertFalse(rows.getValue(plain.key).recurring)
    }
}
