package com.uesteibar.zirkular.ui.daily

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class DailyModelTest {
    private val today = LocalDate.of(2026, 12, 21) // Monday
    private val me = Member(id = "m-me", kind = "human", name = "Ada", short = "Ada", avatar = "AD", createdAt = 1)
    private val personal = Project(id = "p-me", key = "ME", name = "Personal", nextNumber = 10, createdAt = 300, ownerId = me.id)
    private val home = Project(id = "p-home", key = "HOME", name = "Home", nextNumber = 10, createdAt = 100)
    private val zir = Project(id = "p-zir", key = "ZIR", name = "Zirkular", nextNumber = 10, createdAt = 200)

    private fun issue(
        key: String,
        projectId: String = personal.id,
        status: IssueStatus = IssueStatus.Todo,
        dueDate: String? = null,
        rank: String = "M",
        dueAt: Long? = null,
    ) = Issue(
        key = key,
        projectId = projectId,
        number = key.substringAfter('-').toLong(),
        title = "Title $key",
        status = status.wire,
        dueDate = dueDate,
        dueAt = dueAt,
        rank = rank,
        creatorId = me.id,
        createdAt = 1000,
        updatedAt = 1000,
    )

    private val madrid = ZoneId.of("Europe/Madrid")
    private val newYork = ZoneId.of("America/New_York")

    /** Due at a moment, set in Madrid: the stored day is the one there. */
    private fun timed(key: String, utc: String, rank: String = "M", status: IssueStatus = IssueStatus.Todo): Issue {
        val at = Instant.parse(utc)
        return issue(key, status = status, dueDate = at.atZone(madrid).toLocalDate().toString(), rank = rank, dueAt = at.toEpochMilli())
    }

    private val replica = Replica(
        members = mapOf(me.id to me),
        projects = listOf(personal, home, zir).associateBy { it.id },
    )

    @Test
    fun `mondayOf and weekDays always start on Monday and span 7 consecutive days`() {
        val wed = LocalDate.of(2026, 12, 23)
        val sun = LocalDate.of(2026, 12, 27)
        val mon = LocalDate.of(2026, 12, 21)
        assertEquals(mon, mondayOf(mon))
        assertEquals(mon, mondayOf(wed))
        assertEquals(mon, mondayOf(sun))

        val days = weekDays(mon)
        assertEquals(7, days.size)
        assertEquals(DayOfWeek.MONDAY, days.first().dayOfWeek)
        assertEquals(DayOfWeek.SUNDAY, days.last().dayOfWeek)
        assertEquals(sun, days.last())
        assertEquals(LocalDate.of(2026, 12, 28), nextMondayAfter(today))
    }

    @Test
    fun `monthGridForWeek produces full Monday-first rows for 4, 5, and 6 row months`() {
        // February 2021 starts on Monday and has 28 days -> exactly 4 rows
        val feb2021 = monthGridForWeek(LocalDate.of(2021, 2, 1))
        assertEquals(2021, feb2021.year)
        assertEquals(2, feb2021.month)
        assertEquals(4, feb2021.rows)
        assertEquals(28, feb2021.days.size)
        assertEquals(0, feb2021.weekIndex)

        // December 2026: Dec 1 is Tuesday, Dec 31 is Thursday -> 5 rows (Nov 30..Jan 3)
        val dec2026 = monthGridForWeek(LocalDate.of(2026, 12, 21))
        assertEquals(2026, dec2026.year)
        assertEquals(12, dec2026.month)
        assertEquals(5, dec2026.rows)
        assertEquals(35, dec2026.days.size)
        assertEquals(LocalDate.of(2026, 11, 30), dec2026.startMonday)
        assertEquals(3, dec2026.weekIndex)
        assertEquals(21, dec2026.indexOf(LocalDate.of(2026, 12, 21)))
        assertEquals(-1, dec2026.indexOf(LocalDate.of(2027, 2, 1)))

        // November 2026: Nov 1 is Sunday, Nov 30 is Monday -> 6 rows (Oct 26..Dec 6)
        val nov2026 = monthGridForWeek(LocalDate.of(2026, 11, 9))
        assertEquals(2026, nov2026.year)
        assertEquals(11, nov2026.month)
        assertEquals(6, nov2026.rows)
        assertEquals(42, nov2026.days.size)
        assertEquals(LocalDate.of(2026, 10, 26), nov2026.startMonday)
        assertEquals(2, nov2026.weekIndex)
    }

    @Test
    fun `stepMonthWeek lands inside the adjacent month for every month of the year`() {
        var week = LocalDate.of(2026, 1, 5)
        for (expectedMonth in 2..12) {
            week = stepMonthWeek(week, 1)
            val g = monthGridForWeek(week)
            assertEquals(2026, g.year)
            assertEquals(expectedMonth, g.month)
            assertEquals(DayOfWeek.MONDAY, week.dayOfWeek)
        }
        val jan2027 = stepMonthWeek(week, 1)
        assertEquals(2027, monthGridForWeek(jan2027).year)
        assertEquals(1, monthGridForWeek(jan2027).month)

        val backToDec = stepMonthWeek(jan2027, -1)
        assertEquals(2026, monthGridForWeek(backToDec).year)
        assertEquals(12, monthGridForWeek(backToDec).month)
    }

    @Test
    fun `day membership shows Overdue on today only, excludes undated and canceled, and isolates Completed`() {
        val overdue1 = issue("ME-1", status = IssueStatus.Todo, dueDate = "2026-12-19", rank = "b")
        val overdue2 = issue("ME-2", status = IssueStatus.InProgress, dueDate = "2026-12-20", rank = "a")
        val overdueDone = issue("ME-3", status = IssueStatus.Done, dueDate = "2026-12-19")
        val overdueCanceled = issue("ME-4", status = IssueStatus.Canceled, dueDate = "2026-12-19")
        val todayOpen = issue("HOME-1", projectId = home.id, status = IssueStatus.Todo, dueDate = "2026-12-21", rank = "b")
        val todayPersonal = issue("ME-5", projectId = personal.id, status = IssueStatus.InProgress, dueDate = "2026-12-21", rank = "a")
        val todayDone = issue("HOME-2", projectId = home.id, status = IssueStatus.Done, dueDate = "2026-12-21")
        val todayCanceled = issue("ZIR-1", projectId = zir.id, status = IssueStatus.Canceled, dueDate = "2026-12-21")
        val tomorrowOpen = issue("ZIR-2", projectId = zir.id, status = IssueStatus.Todo, dueDate = "2026-12-22")
        val undated = issue("ME-6", status = IssueStatus.Todo, dueDate = null)
        val all = listOf(
            overdue1, overdue2, overdueDone, overdueCanceled,
            todayOpen, todayPersonal, todayDone, todayCanceled,
            tomorrowOpen, undated,
        )

        // Today with showDone = true, grouped by Project (personal first, then createdAt)
        val onToday = buildDailyDayContent(all, replica, me.id, today, today, DailyGrouping.Project, showDone = true, zone = madrid)
        assertEquals(listOf("ME-1", "ME-2"), onToday.overdue.map { it.key })
        assertEquals(listOf("Personal", "Home"), onToday.groups.map { it.label })
        assertEquals(listOf("ME-5"), onToday.groups[0].issues.map { it.key })
        assertEquals(listOf("HOME-1"), onToday.groups[1].issues.map { it.key })
        assertEquals(listOf("HOME-2"), onToday.completed.map { it.key })
        assertFalse(onToday.isEmptyOpen)

        // Today with showDone = false hides Completed
        val onTodayNoDone = buildDailyDayContent(all, replica, me.id, today, today, DailyGrouping.Project, showDone = false, zone = madrid)
        assertTrue(onTodayNoDone.completed.isEmpty())

        // Tomorrow never shows Overdue
        val tomorrow = today.plusDays(1)
        val onTomorrow = buildDailyDayContent(all, replica, me.id, tomorrow, today, DailyGrouping.Project, showDone = true, zone = madrid)
        assertTrue(onTomorrow.overdue.isEmpty())
        assertEquals(listOf("ZIR-2"), onTomorrow.groups.flatMap { it.issues }.map { it.key })
        assertTrue(onTomorrow.completed.isEmpty())

        // Past day shows its own Done (when showDone=true) and its own open issues, never Overdue header
        val dec19 = LocalDate.of(2026, 12, 19)
        val onDec19 = buildDailyDayContent(all, replica, me.id, dec19, today, DailyGrouping.None, showDone = true, zone = madrid)
        assertTrue(onDec19.overdue.isEmpty())
        assertEquals(listOf("ME-1"), onDec19.groups.single().issues.map { it.key })
        assertEquals(listOf("ME-3"), onDec19.completed.map { it.key })

        // Empty future day has no groups and isEmptyOpen = true
        val emptyDay = LocalDate.of(2026, 12, 25)
        val onEmpty = buildDailyDayContent(all, replica, me.id, emptyDay, today, DailyGrouping.Project, showDone = true, zone = madrid)
        assertTrue(onEmpty.isEmptyOpen)
        assertTrue(onEmpty.groups.isEmpty())
    }

    @Test
    fun `a day's open work counts its open issues, with overdue work on today and past days empty`() {
        val work = openWorkByDay(
            listOf(
                issue("ME-1", status = IssueStatus.Todo, dueDate = "2026-12-19"),
                issue("ME-2", status = IssueStatus.InProgress, dueDate = "2026-12-20"),
                issue("ME-3", status = IssueStatus.Todo, dueDate = "2026-12-21"),
                issue("ME-4", status = IssueStatus.InReview, dueDate = "2026-12-23"),
                issue("ME-5", status = IssueStatus.Backlog, dueDate = "2026-12-23"),
                issue("ME-6", status = IssueStatus.Done, dueDate = "2026-12-21"),
                issue("ME-7", status = IssueStatus.Canceled, dueDate = "2026-12-21"),
                issue("ME-8", status = IssueStatus.Done, dueDate = "2026-12-19"),
                issue("ME-9", status = IssueStatus.Canceled, dueDate = "2026-12-23"),
                issue("ME-10", status = IssueStatus.Todo, dueDate = null),
            ),
            today,
            madrid,
        )
        assertEquals(mapOf("2026-12-21" to 3, "2026-12-23" to 2), work)
    }

    @Test
    fun `a day's glass fills a tenth per open issue and stops at ten`() {
        assertEquals(0f, glassLevel(0), 0f)
        assertEquals(0.3f, glassLevel(3), 1e-6f)
        assertEquals(1f, glassLevel(10), 0f)
        assertEquals(1f, glassLevel(14), 0f)
    }

    @Test
    fun `grouping by Status follows LIST_ORDER and preserves manual rank inside each group`() {
        val iBacklog = issue("ME-1", status = IssueStatus.Backlog, dueDate = "2026-12-21", rank = "a")
        val iTodoB = issue("ME-2", status = IssueStatus.Todo, dueDate = "2026-12-21", rank = "b")
        val iTodoA = issue("ME-3", status = IssueStatus.Todo, dueDate = "2026-12-21", rank = "a")
        val iReview = issue("ME-4", status = IssueStatus.InReview, dueDate = "2026-12-21", rank = "z")
        val content = buildDailyDayContent(
            listOf(iBacklog, iTodoB, iTodoA, iReview),
            replica,
            me.id,
            today,
            today,
            DailyGrouping.Status,
            showDone = false,
            zone = madrid,
        )
        assertEquals(listOf("In review", "Todo", "Backlog"), content.groups.map { it.label })
        assertEquals(listOf("ME-3", "ME-2"), content.groups[1].issues.map { it.key })
    }

    @Test
    fun `rows of different projects that share a rank and a due date follow the project order, whatever the input order`() {
        val personalRow = issue("ME-1", projectId = personal.id, dueDate = "2026-12-21", rank = "m")
        val homeRow = issue("HOME-1", projectId = home.id, dueDate = "2026-12-21", rank = "m")
        val zirRow = issue("ZIR-1", projectId = zir.id, dueDate = "2026-12-21", rank = "m")
        val expected = listOf("ME-1", "HOME-1", "ZIR-1")
        for (input in shuffledProjects(personalRow, homeRow, zirRow)) {
            val none = buildDailyDayContent(input, replica, me.id, today, today, DailyGrouping.None, showDone = false, zone = madrid)
            assertEquals(expected, none.groups.single().issues.map { it.key })
            val byStatus = buildDailyDayContent(input, replica, me.id, today, today, DailyGrouping.Status, showDone = false, zone = madrid)
            assertEquals(expected, byStatus.groups.single().issues.map { it.key })
        }
    }

    @Test
    fun `overdue rows of different projects that share a rank and a due date follow the project order, whatever the input order`() {
        val personalRow = issue("ME-1", projectId = personal.id, dueDate = "2026-12-19", rank = "m")
        val homeRow = issue("HOME-1", projectId = home.id, dueDate = "2026-12-19", rank = "m")
        val zirRow = issue("ZIR-1", projectId = zir.id, dueDate = "2026-12-19", rank = "m")
        val expected = listOf("ME-1", "HOME-1", "ZIR-1")
        for (input in shuffledProjects(personalRow, homeRow, zirRow)) {
            val onToday = buildDailyDayContent(input, replica, me.id, today, today, DailyGrouping.Project, showDone = false, zone = madrid)
            assertEquals(expected, onToday.overdue.map { it.key })
        }
    }

    @Test
    fun `rows of one project that share a rank follow the key number, not its text`() {
        val ten = issue("ME-10", status = IssueStatus.Todo, dueDate = "2026-12-21", rank = "m")
        val two = issue("ME-2", status = IssueStatus.Todo, dueDate = "2026-12-21", rank = "m")
        for (input in listOf(listOf(ten, two), listOf(two, ten))) {
            val content = buildDailyDayContent(input, replica, me.id, today, today, DailyGrouping.None, showDone = false, zone = madrid)
            assertEquals(listOf("ME-2", "ME-10"), content.groups.single().issues.map { it.key })
        }
    }

    private fun shuffledProjects(personalRow: Issue, homeRow: Issue, zirRow: Issue) = listOf(
        listOf(zirRow, personalRow, homeRow),
        listOf(homeRow, zirRow, personalRow),
        listOf(personalRow, homeRow, zirRow),
    )

    @Test
    fun `grouping None adds a day header only when Overdue is also shown`() {
        val overdue = issue("ME-1", dueDate = "2026-12-19")
        val onDay = issue("ME-2", dueDate = "2026-12-21")
        val withOd = buildDailyDayContent(listOf(overdue, onDay), replica, me.id, today, today, DailyGrouping.None, false, zone = madrid)
        assertEquals("Today", withOd.groups.single().label)

        val withoutOd = buildDailyDayContent(listOf(onDay), replica, me.id, today, today, DailyGrouping.None, false, zone = madrid)
        assertNull(withoutOd.groups.single().label)
    }

    @Test
    fun `header labels, defaults, and reopen status follow the contract`() {
        assertEquals("Today", dailyHeaderTitle(today, today))
        assertEquals("Mon 21 Dec", dailyHeaderSubtitle(today, today))
        assertEquals("Tomorrow", dailyHeaderTitle(today.plusDays(1), today))
        assertEquals("Yesterday", dailyHeaderTitle(today.minusDays(1), today))
        assertEquals("Wed 23 Dec", dailyHeaderTitle(LocalDate.of(2026, 12, 23), today))
        assertNull(dailyHeaderSubtitle(LocalDate.of(2026, 12, 23), today))
        assertEquals("2027", dailyHeaderSubtitle(LocalDate.of(2027, 1, 4), today))

        assertEquals(DailyGrouping.Project, defaultDailyGrouping(singleProject = false))
        assertEquals(DailyGrouping.Status, defaultDailyGrouping(singleProject = true))
        assertEquals(listOf(DailyGrouping.Project, DailyGrouping.Status, DailyGrouping.None), availableDailyGroupings(false))
        assertEquals(listOf(DailyGrouping.Status, DailyGrouping.None), availableDailyGroupings(true))

        assertEquals("in_progress", reopenStatusFor("in_progress"))
        assertEquals("todo", reopenStatusFor(null))
        assertEquals("todo", reopenStatusFor("done"))
        assertEquals("todo", reopenStatusFor("canceled"))
    }

    @Test
    fun `issues with a time come first in their day, by moment, and a gap parts them from the rest`() {
        val plain = issue("ME-1", dueDate = "2026-12-21", rank = "a")
        val late = timed("ME-2", "2026-12-21T19:00:00Z", rank = "b")
        val early = timed("ME-3", "2026-12-21T14:00:00Z", rank = "z")
        val sameTime = timed("ME-4", "2026-12-21T14:00:00Z", rank = "c")
        for (zone in listOf(madrid, newYork)) {
            val group = buildDailyDayContent(listOf(plain, late, early, sameTime), replica, me.id, today, today, DailyGrouping.Project, showDone = false, zone = zone).groups.single()
            assertEquals("in $zone", listOf("ME-4", "ME-3", "ME-2", "ME-1"), group.issues.map { it.key })
            assertEquals(3, timeGapAt(group.issues))
        }
        assertNull("nothing to part", timeGapAt(listOf(early, late)))
        assertNull(timeGapAt(listOf(plain)))
    }

    @Test
    fun `an issue with a time stands on the reader's day, not on the day of the zone it was set in`() {
        val lateNight = timed("ME-1", "2026-12-21T01:30:00Z") // 02:30 in Madrid, still Dec 20 at 20:30 in New York
        val dec20 = LocalDate.of(2026, 12, 20)
        assertEquals(listOf(lateNight), dayOpenIssues(listOf(lateNight), today, madrid, emptyList()))
        assertEquals(emptyList<Issue>(), dayOpenIssues(listOf(lateNight), today, newYork, emptyList()))
        assertEquals(listOf(lateNight), dayOpenIssues(listOf(lateNight), dec20, newYork, emptyList()))
        assertEquals(mapOf("2026-12-20" to 1), openWorkByDay(listOf(lateNight), dec20, newYork))
    }

    @Test
    fun `a time that passed today stays in today's list, only an earlier day is overdue`() {
        val passed = timed("ME-1", "2026-12-21T00:15:00Z")
        val yesterday = timed("ME-2", "2026-12-20T14:00:00Z")
        val day = buildDailyDayContent(listOf(passed, yesterday), replica, me.id, today, today, DailyGrouping.None, showDone = false, zone = madrid)
        assertEquals(listOf("ME-2"), day.overdue.map { it.key })
        assertEquals(listOf("ME-1"), day.groups.single().issues.map { it.key })
    }

    @Test
    fun `the new issue's chip names a near day, with a time too`() {
        assertEquals("Due Today", newIssueDueChipLabel(Due("2026-12-21"), today))
        assertEquals("Due Today, 15:00", newIssueDueChipLabel(Due("2026-12-21", "15:00"), today))
        assertEquals("Due Tomorrow, 09:00", newIssueDueChipLabel(Due("2026-12-22", "09:00"), today))
        assertEquals("Due Dec 24, 15:00", newIssueDueChipLabel(Due("2026-12-24", "15:00"), today))
        assertEquals("Due Jan 5, 2027, 15:00", newIssueDueChipLabel(Due("2027-01-05", "15:00"), today))
        assertEquals("Due Tomorrow, 09:00", newIssueWordsDueLabel(Due("2026-12-22", "09:00"), today))
        assertEquals("Due Thu, Dec 24", newIssueWordsDueLabel(Due("2026-12-24"), today))
        assertEquals("Due Tue, Jan 5, 2027, 15:00", newIssueWordsDueLabel(Due("2027-01-05", "15:00"), today))
    }

    @Test
    fun `a row says its time, strong once it passed, and in Overdue the day too`() {
        val now = today.atTime(14, 20).atZone(madrid)
        assertEquals(DailyDue("15:00", late = false), dailyDue(timed("ME-1", "2026-12-21T14:00:00Z"), now))
        assertEquals(DailyDue("09:30", late = true), dailyDue(timed("ME-1", "2026-12-21T08:30:00Z"), now))
        assertEquals(DailyDue("09:30", late = false), dailyDue(timed("ME-1", "2026-12-21T08:30:00Z", status = IssueStatus.Done), now))
        assertEquals(DailyDue("Dec 20, 15:00", late = true), dailyDue(timed("ME-1", "2026-12-20T14:00:00Z"), now, withDay = true))
        assertEquals(DailyDue("Yesterday", late = true), dailyDue(issue("ME-1", dueDate = "2026-12-20"), now, withDay = true))
        assertEquals(DailyDue("Dec 18", late = true), dailyDue(issue("ME-1", dueDate = "2026-12-18"), now, withDay = true))
        assertNull("the page says the day already", dailyDue(issue("ME-1", dueDate = "2026-12-21"), now))
        assertNull(dailyDue(issue("ME-1"), now, withDay = true))
    }
}
