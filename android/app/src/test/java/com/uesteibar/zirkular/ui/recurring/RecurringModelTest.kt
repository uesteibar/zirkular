package com.uesteibar.zirkular.ui.recurring

import com.uesteibar.zirkular.api.Occurrence
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.newIssue
import com.uesteibar.zirkular.replica.newRecurrence
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** The cases of web/src/views/recurring/state.test.ts and upcoming.test.ts. */
class RecurringModelTest {
    private val today = LocalDate.of(2026, 12, 21)
    private val tue9Madrid = Instant.parse("2026-12-22T08:00:00Z").toEpochMilli()
    private val progress = Progress(nextAt = tue9Madrid, queued = 0, ended = false)

    @Test
    fun `a row says when the next copy comes, on its day in the rule's zone`() {
        assertEquals(RecurringState(RecurringState.Kind.Next, "Next Tue 22 Dec"), recurringState(false, "Europe/Madrid", progress, today))
        val kiritimati = progress.copy(nextAt = Instant.parse("2026-12-22T11:00:00Z").toEpochMilli())
        assertEquals("Next Wed 23 Dec", recurringState(false, "Pacific/Kiritimati", kiritimati, today)?.text)
    }

    @Test
    fun `a row counts the periods waiting for the open copy to close`() {
        assertEquals(RecurringState(RecurringState.Kind.Queued, "2 queued"), recurringState(false, "Europe/Madrid", progress.copy(queued = 2), today))
    }

    @Test
    fun `Paused wins over anything else, and Ended shows once no period is left`() {
        assertEquals(RecurringState(RecurringState.Kind.Paused, "Paused"), recurringState(true, "Europe/Madrid", progress.copy(queued = 2), today))
        assertEquals(RecurringState(RecurringState.Kind.Ended, "Ended"), recurringState(false, "Europe/Madrid", Progress(null, 0, true), today))
    }

    @Test
    fun `Paused shows without the server, and nothing else until the server has answered`() {
        assertEquals("Paused", recurringState(true, "Europe/Madrid", null, today)?.text)
        assertNull(recurringState(false, "Europe/Madrid", null, today))
    }

    private fun occurrence(id: String, day: String, queued: Boolean = false) =
        Occurrence(id, "p1", Instant.parse("${day}T08:00:00Z").toEpochMilli(), day, "Water the plants", null, queued)

    @Test
    fun `Upcoming lists every queued period, then the next five`() {
        val list = listOf(
            occurrence("rec1", "2026-12-18", queued = true),
            occurrence("rec1", "2026-12-19", queued = true),
            occurrence("other", "2026-12-22"),
        ) + (22..29).map { occurrence("rec1", "2026-12-$it") }
        val shown = upcomingOf(list, "rec1")
        assertEquals(listOf("2026-12-18", "2026-12-19", "2026-12-22", "2026-12-23", "2026-12-24", "2026-12-25", "2026-12-26"), shown.map { it.day })
    }

    @Test
    fun `Upcoming reads a window at a time from the first queued period until five are found`() = runTest {
        val asked = mutableListOf<Pair<String, String>>()
        val rec = newRecurrence("rec1", projectId = "p1", tz = "Europe/Madrid")
        val shown = loadUpcoming(rec, Progress(nextAt = Instant.parse("2026-12-18T08:00:00Z").toEpochMilli(), queued = 1, ended = false), today) { from, to ->
            asked += from.toString() to to.toString()
            when (from.toString()) {
                "2026-12-18" -> listOf(occurrence("rec1", "2026-12-18", queued = true), occurrence("rec1", "2027-01-04"))
                else -> (5..12).map { occurrence("rec1", "2027-02-%02d".format(it)) }
            }
        }
        assertEquals(listOf("2026-12-18" to "2027-02-18", "2027-02-19" to "2027-04-22"), asked)
        assertEquals(listOf("2026-12-18", "2027-01-04", "2027-02-05", "2027-02-06", "2027-02-07", "2027-02-08"), shown.map { it.day })
    }

    @Test
    fun `a rule with few periods shows what a year holds, and a long queue starts at most a window back`() = runTest {
        val asked = mutableListOf<String>()
        val rec = newRecurrence("rec1", projectId = "p1", tz = "UTC")
        val shown = loadUpcoming(rec, Progress(nextAt = Instant.parse("2026-01-01T08:00:00Z").toEpochMilli(), queued = 40, ended = false), today) { from, _ ->
            asked += from.toString()
            emptyList()
        }
        assertEquals(6, asked.size)
        assertEquals("2026-10-20", asked.first())
        assertEquals(emptyList<Occurrence>(), shown)
    }

    @Test
    fun `the server's read is asked again when the recurrence changes or a copy is made or moves`() {
        val rec = newRecurrence("rec1")
        val copy = newIssue("ZIR-1").copy(recurrenceId = "rec1", occurrenceAt = 1)
        val base = Replica(recurrences = mapOf("rec1" to rec), issues = mapOf(copy.key to copy, "ZIR-2" to newIssue("ZIR-2", number = 2)))
        val stamp = readsStamp(base, setOf("rec1"))
        assertEquals(stamp, readsStamp(base.copy(issues = base.issues + ("ZIR-2" to newIssue("ZIR-2", status = IssueStatus.Done.wire))), setOf("rec1")))
        assertNotEquals(stamp, readsStamp(base.copy(issues = base.issues + (copy.key to copy.copy(status = IssueStatus.Done.wire))), setOf("rec1")))
        assertNotEquals(stamp, readsStamp(base.copy(recurrences = mapOf("rec1" to rec.copy(updatedAt = 5000))), setOf("rec1")))
    }

    @Test
    fun `an upcoming period is tagged Queued, or by how far away its day is`() {
        assertEquals("Queued", upcomingTag(occurrence("rec1", "2026-12-18", queued = true), today))
        assertEquals("Today", upcomingTag(occurrence("rec1", "2026-12-21"), today))
        assertEquals("Tomorrow", upcomingTag(occurrence("rec1", "2026-12-22"), today))
        assertEquals("In 3 days", upcomingTag(occurrence("rec1", "2026-12-24"), today))
    }

    @Test
    fun `creating a recurring issue says when its first copy comes, when the preview knew`() {
        assertEquals("Recurring issue created · first copy Tue 22 Dec", recurringCreatedMessage("2026-12-22", today))
        assertEquals("Recurring issue created · first copy Fri 1 Jan 2027", recurringCreatedMessage("2027-01-01", today))
        assertEquals("Recurring issue created", recurringCreatedMessage(null, today))
    }
}
