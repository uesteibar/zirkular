package com.uesteibar.zirkular.ui.daily

import com.uesteibar.zirkular.replica.FilterReading
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.api.Occurrence
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Recurrence
import com.uesteibar.zirkular.replica.RecurrenceTemplate
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.newProject
import com.uesteibar.zirkular.replica.newRecurrence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** The cases of web/src/views/daily/upcoming.test.ts and useOccurrences.test.ts. */
class DailyUpcomingTest {
    private val today = LocalDate.of(2026, 12, 21)
    private val tomorrow = today.plusDays(1)
    private val dayAfter = today.plusDays(2)
    private val nineTomorrow = at("2026-12-22", "09:00")
    private val fiveTomorrow = at("2026-12-22", "17:00")

    private fun at(day: String, time: String) = Instant.parse("${day}T$time:00Z").toEpochMilli()

    private fun recurrence(id: String, assigneeId: String? = ME, paused: Boolean = false, template: RecurrenceTemplate? = null) =
        newRecurrence(id, projectId = P1, title = "$id title", assigneeId = assigneeId, tz = "UTC", paused = paused)
            .let { if (template != null) it.copy(template = template) else it }

    private fun occurrence(recurrenceId: String, at: Long, queued: Boolean = false) =
        Occurrence(recurrenceId, P1, at, Instant.ofEpochMilli(at).toString().take(10), "as the server read it", ME, queued)

    private fun real(key: String, due: LocalDate, rank: String = "m", recurrenceId: String? = null, occurrenceAt: Long? = null, status: String = IssueStatus.Todo.wire) =
        Issue(
            key = key, projectId = P1, number = key.substringAfter('-').toLong(), title = key, status = status,
            assigneeId = ME, dueDate = due.toString(), rank = rank, creatorId = ME, createdAt = 0, updatedAt = 0,
            recurrenceId = recurrenceId, occurrenceAt = occurrenceAt,
        )

    private fun view(vararg recurrences: Recurrence, issues: List<Issue> = emptyList()) = Replica(
        projects = mapOf(P1 to newProject(P1), P2 to newProject(P2, key = "TWO")),
        recurrences = recurrences.associateBy { it.id },
        issues = issues.associateBy { it.key },
    )

    private val report = recurrence(
        "rec_report",
        template = RecurrenceTemplate(title = "Daily report", labels = listOf("ops"), assigneeId = ME, epicId = "e1", complexity = "mid"),
    )

    @Test
    fun `a future period shows as the issue it will become, the current template due on its day in Todo`() {
        val row = upcomingIssues(listOf(occurrence(report.id, nineTomorrow)), view(report)).single()
        val issue = row.issue
        assertTrue(isUpcoming(issue))
        assertEquals(
            listOf("Daily report", P1, tomorrow.toString(), IssueStatus.Todo.wire, ME, listOf("ops"), "e1", "mid", report.id, nineTomorrow),
            listOf(issue.title, issue.projectId, issue.dueDate, issue.status, issue.assigneeId, issue.labels, issue.epicId, issue.complexity, issue.recurrenceId, issue.occurrenceAt),
        )
        assertFalse(isUpcoming(real("ZIR-1", tomorrow)))
    }

    @Test
    fun `a queued period never shows, since the open copy stands for it`() {
        val queued = occurrence(report.id, at("2026-12-18", "09:00"), queued = true)
        assertEquals(emptyList<UpcomingIssue>(), upcomingIssues(listOf(queued), view(report)))
    }

    @Test
    fun `a period drops once its copy exists, so a fresh copy never shows twice`() {
        val copy = real("ZIR-9", tomorrow, recurrenceId = report.id, occurrenceAt = nineTomorrow)
        val rows = upcomingIssues(listOf(occurrence(report.id, nineTomorrow), occurrence(report.id, fiveTomorrow)), view(report, issues = listOf(copy)))
        assertEquals(listOf(fiveTomorrow), rows.map { it.issue.occurrenceAt })
    }

    @Test
    fun `the periods of a recurrence paused, deleted, or in a deleted project drop before the server answers again`() {
        val paused = recurrence("rec_paused", paused = true)
        val orphan = recurrence("rec_orphan").copy(projectId = "p_gone")
        val rows = upcomingIssues(
            listOf(occurrence(paused.id, nineTomorrow), occurrence("rec_deleted", nineTomorrow), occurrence(orphan.id, nineTomorrow)),
            view(paused, orphan),
        )
        assertEquals(emptyList<UpcomingIssue>(), rows)
    }

    @Test
    fun `they come first in their project, where the server puts a new copy, earlier periods first`() {
        val standup = recurrence("rec_standup")
        val plain = recurrence("rec_report")
        // The server lists periods by time; Daily must not depend on it.
        val upcoming = upcomingIssues(listOf(occurrence(plain.id, fiveTomorrow), occurrence(standup.id, nineTomorrow)), view(plain, standup)).map { it.issue }
        val ticket = real("ZIR-3", tomorrow, rank = "a")
        val day = dayOpenIssues(listOf(ticket) + upcoming, tomorrow, ZoneOffset.UTC, listOf(P1))
        assertEquals(listOf(standup.id, plain.id, ticket.key), day.map { it.recurrenceId ?: it.key })
        assertEquals(3, openWorkByDay(listOf(ticket) + upcoming, today, ZoneOffset.UTC)[tomorrow.toString()])
    }

    private val sweep = recurrence("rec_sweep").copy(text = "every 15 minutes", sentence = "Every 15 minutes")
    // Out of order on purpose: the fold must not depend on the order the server lists periods in.
    private val periods = listOf(
        occurrence(sweep.id, at("2026-12-22", "09:15")),
        occurrence(sweep.id, at("2026-12-22", "23:45")),
        occurrence(sweep.id, at("2026-12-22", "09:00")),
        occurrence(sweep.id, at("2026-12-23", "09:00")),
    )

    @Test
    fun `a recurrence with several periods on one day shows one row, its first period, standing for all of them`() {
        val rows = upcomingIssues(periods, view(sweep))
        assertEquals(
            listOf(Triple(tomorrow.toString(), at("2026-12-22", "09:00"), 3), Triple(dayAfter.toString(), at("2026-12-23", "09:00"), 1)),
            rows.map { Triple(it.issue.dueDate, it.issue.occurrenceAt, it.periods) },
        )
        assertEquals(1, openWorkByDay(rows.map { it.issue }, today, ZoneOffset.UTC)[tomorrow.toString()])
    }

    @Test
    fun `once one period has its copy, the row counts only those still to come`() {
        val copy = real("ZIR-9", tomorrow, recurrenceId = sweep.id, occurrenceAt = at("2026-12-22", "09:00"))
        val first = upcomingIssues(periods, view(sweep, issues = listOf(copy))).first()
        assertEquals(at("2026-12-22", "09:15") to 2, first.issue.occurrenceAt to first.periods)
    }

    @Test
    fun `its meta says how many periods the day has, and nothing for a single one`() {
        val (many, one) = upcomingIssues(periods, view(sweep))
        assertEquals("every 15 minutes · 3 today", upcomingNote(many, sweep.sentence, tomorrow))
        assertEquals("every 15 minutes · 3 that day", upcomingNote(many, sweep.sentence, today))
        assertNull(upcomingNote(one, sweep.sentence, today))
    }

    @Test
    fun `it reads aloud as an issue that repeats, with when its copy is made`() {
        val (many, one) = upcomingIssues(periods, view(sweep))
        assertEquals("rec_sweep title, repeats, created Wed 23 Dec at 09:00", upcomingLabel(one, "UTC"))
        assertEquals("rec_sweep title, repeats, 3 copies from 09:00 to 23:45", upcomingLabel(many, "UTC"))
    }

    @Test
    fun `each page narrows them as it narrows real issues`() {
        val anas = recurrence("rec_ana", assigneeId = ANA)
        val elsewhere = recurrence("rec_two").copy(projectId = P2)
        val rows = upcomingIssues(
            listOf(occurrence(report.id, nineTomorrow), occurrence(anas.id, nineTomorrow), occurrence(elsewhere.id, nineTomorrow)),
            view(report, anas, elsewhere),
        ).map { it.issue }
        val reading = FilterReading(ME, nineTomorrow.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneOffset.UTC) })
        fun ids(page: DailyPage, vararg filters: ViewFilter) =
            upcomingOnPage(rows, page).filter { reading.passes(it, filters.toList()) }.map { it.recurrenceId }

        assertEquals(listOf(report.id, elsewhere.id), ids(DailyPage.Mine(ME)))
        assertEquals(listOf(report.id, anas.id), ids(DailyPage.Project(P1)))
        assertEquals(listOf(report.id), ids(DailyPage.Project(P1), ViewFilter("epic", "is", listOf("e1"))))
        assertEquals(listOf(report.id, anas.id, elsewhere.id), ids(DailyPage.All))
        assertEquals(listOf(anas.id), ids(DailyPage.All, ViewFilter("assignee", "is", listOf(ANA))))
        assertEquals(listOf(report.id), ids(DailyPage.All, ViewFilter("label", "is", listOf("ops"))))
    }

    @Test
    fun `the strip's days from today are asked, and the selected day's week too when the strip was paged away from it`() {
        val december = DayRange(LocalDate.of(2026, 11, 30), LocalDate.of(2027, 1, 3))
        assertEquals(december, shownRange(LocalDate.of(2026, 12, 21)))
        val restOfDecember = DayRange(today, LocalDate.of(2027, 1, 3))
        assertEquals(listOf(restOfDecember), rangesToAsk(december, today, today))
        assertEquals(
            listOf(restOfDecember, DayRange(LocalDate.of(2027, 2, 15), LocalDate.of(2027, 2, 21))),
            rangesToAsk(december, LocalDate.of(2027, 2, 17), today),
        )
        val november = shownRange(LocalDate.of(2026, 11, 9))
        assertEquals(emptyList<DayRange>(), rangesToAsk(november, LocalDate.of(2026, 11, 11), today))
    }

    @Test
    fun `the periods are asked again when a recurrence changes or a copy is made or closes, not on other edits`() {
        val copy = real("ZIR-9", tomorrow, recurrenceId = report.id, occurrenceAt = nineTomorrow)
        val base = view(report, issues = listOf(copy, real("ZIR-1", today)))
        val stamp = occurrencesStamp(base)

        fun Replica.withIssue(issue: Issue) = copy(issues = issues + (issue.key to issue))
        assertEquals(stamp, occurrencesStamp(base.withIssue(copy.copy(status = IssueStatus.InProgress.wire, title = "renamed"))))
        assertEquals(stamp, occurrencesStamp(base.withIssue(real("ZIR-1", today, status = IssueStatus.Done.wire))))
        assertNotEquals(stamp, occurrencesStamp(base.withIssue(copy.copy(status = IssueStatus.Done.wire))))
        assertNotEquals(stamp, occurrencesStamp(base.withIssue(real("ZIR-10", tomorrow, recurrenceId = report.id, occurrenceAt = fiveTomorrow))))
        assertNotEquals(stamp, occurrencesStamp(base.copy(recurrences = mapOf(report.id to report.copy(paused = true)))))
        assertNotEquals(stamp, occurrencesStamp(base.copy(recurrences = mapOf(report.id to report.copy(updatedAt = 5000)))))
    }

    @Test
    fun `answers of overlapping ranges show each period once`() {
        val one = occurrence(report.id, nineTomorrow)
        assertEquals(listOf(one), distinctPeriods(listOf(one, one.copy(title = "again"))))
    }

    companion object {
        const val ME = "m_me"
        const val ANA = "m_ana"
        const val P1 = "p1"
        const val P2 = "p2"
    }
}
