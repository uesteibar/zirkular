package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.IssuePatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** The cases of web/src/ui/dueDate.test.ts. */
class DueDatesTest {
    private val now = ZonedDateTime.parse("2026-12-18T15:30:00+01:00[Europe/Madrid]")
    private val today = now.toLocalDate()
    private val madrid = ZoneId.of("Europe/Madrid")
    private val newYork = ZoneId.of("America/New_York")

    private fun moment(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun onDay(day: String?, status: String = "todo") =
        Issue("ZIR-1", projectId = "p1", number = 1, title = "One", status = status, dueDate = day, rank = "a0", creatorId = "u1", createdAt = 1, updatedAt = 1)

    /** Set in Madrid for Dec 24 at 15:00, and for Dec 24 at 02:30: still Dec 23 in New York. */
    private val afternoon = onDay("2026-12-24").copy(dueTime = "15:00", dueTz = madrid.id, dueAt = moment("2026-12-24T14:00:00Z"))
    private val lateNight = onDay("2026-12-24").copy(dueTime = "02:30", dueTz = madrid.id, dueAt = moment("2026-12-24T01:30:00Z"))

    @Test
    fun `a due time reads as the local day and clock of the reader`() {
        assertEquals(Due("2026-12-24", "15:00"), dueOf(afternoon, madrid))
        assertEquals(Due("2026-12-24", "02:30"), dueOf(lateNight, madrid))
        assertEquals(Due("2026-12-24", "09:00"), dueOf(afternoon, newYork))
        assertEquals(Due("2026-12-23", "20:30"), dueOf(lateNight, newYork))
    }

    @Test
    fun `a day with no time is the same day everywhere`() {
        for (zone in listOf(madrid, newYork)) {
            assertEquals(Due("2026-12-24"), dueOf(onDay("2026-12-24"), zone))
            assertNull(dueOf(onDay(null), zone))
        }
    }

    @Test
    fun `a due label is the short date, with the year only when it is not the current one`() {
        assertEquals("Dec 20", dueLabel("2026-12-20", today))
        assertEquals("Jan 5, 2027", dueLabel("2027-01-05", today))
        assertEquals("Dec 31, 2025", dueLabel("2025-12-31", today))
    }

    @Test
    fun `a due label ends with the time when there is one`() {
        assertEquals("Dec 24, 15:00", dueLabel(Due("2026-12-24", "15:00"), today))
        assertEquals("Jan 5, 2027, 15:00", dueLabel(Due("2027-01-05", "15:00"), today))
        assertEquals("Dec 24", dueLabel(Due("2026-12-24"), today))
    }

    @Test
    fun `a day before today on an open issue is overdue, the day itself and later are not`() {
        assertTrue(isOverdue(onDay("2026-12-17"), now))
        assertTrue(isOverdue(onDay("2026-12-17", "in_progress"), now))
        assertFalse(isOverdue(onDay("2026-12-18"), now))
        assertFalse(isOverdue(onDay("2026-12-19"), now))
    }

    @Test
    fun `with a time an issue is overdue from that moment on, in every zone`() {
        for (zone in listOf(madrid, newYork)) {
            val at = Instant.ofEpochMilli(afternoon.dueAt!!).atZone(zone)
            assertFalse(isOverdue(afternoon, at.minusNanos(1_000_000)))
            assertTrue(isOverdue(afternoon, at))
        }
    }

    @Test
    fun `a closed issue or an issue with no date is never overdue`() {
        assertFalse(isOverdue(onDay("2020-01-01", "done"), now))
        assertFalse(isOverdue(onDay("2020-01-01", "canceled"), now))
        assertFalse(isOverdue(afternoon.copy(status = "done"), now.plusYears(1)))
        assertFalse(isOverdue(onDay(null), now))
    }

    @Test
    fun `a time is written with its day and the zone of the device, all three together`() {
        for (zone in listOf(madrid, newYork)) {
            val all = IssuePatch(dueDate = SetTo("2026-12-24"), dueTime = SetTo("15:00"), dueTz = SetTo(zone.id))
            assertEquals(all, dueWrite(Due("2026-12-24", "15:00"), hadTime = false, zone))
            assertEquals(all, dueWrite(Due("2026-12-24", "15:00"), hadTime = true, zone))
        }
    }

    @Test
    fun `the time is taken off only an issue that has one, and everything goes with the day`() {
        assertEquals(IssuePatch(dueDate = SetTo("2026-12-24"), dueTime = SetTo(null)), dueWrite(Due("2026-12-24"), hadTime = true, madrid))
        assertEquals(IssuePatch(dueDate = SetTo("2026-12-24")), dueWrite(Due("2026-12-24"), hadTime = false, madrid))
        assertEquals(IssuePatch(dueDate = SetTo(null)), dueWrite(null, hadTime = true, madrid))
    }

    @Test
    fun `putting a due date back restores the time in the zone it was set in`() {
        assertEquals(IssuePatch(dueDate = SetTo("2026-12-24"), dueTime = SetTo("15:00"), dueTz = SetTo(madrid.id)), dueRestore(afternoon, hasTime = false))
        assertEquals("a day with no time takes the new time off", IssuePatch(dueDate = SetTo("2026-12-24"), dueTime = SetTo(null)), dueRestore(onDay("2026-12-24"), hasTime = true))
        assertEquals(IssuePatch(dueDate = SetTo(null)), dueRestore(onDay(null), hasTime = true))
    }

    @Test
    fun `a local day and time is one moment, a skipped time moves forward and a repeated one is the first`() {
        assertEquals(moment("2026-12-24T14:00:00Z"), localMoment("2026-12-24", "15:00", madrid))
        assertEquals(moment("2026-12-24T20:00:00Z"), localMoment("2026-12-24", "15:00", newYork))
        assertEquals(moment("2027-03-28T01:30:00Z"), localMoment("2027-03-28", "02:30", madrid))
        assertEquals(moment("2026-10-25T00:30:00Z"), localMoment("2026-10-25", "02:30", madrid))
    }

    @Test
    fun `a month is laid out in Monday-first weeks padded with nulls`() {
        val weeks = monthGrid(2026, 12) // December 2026 starts on a Tuesday
        assertEquals(listOf(null, "2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04", "2026-12-05", "2026-12-06"), weeks.first())
        assertTrue(weeks.all { it.size == 7 })
        assertEquals(31, weeks.flatten().filterNotNull().size)
    }

    @Test
    fun `a leap February has 29 days`() {
        assertEquals(29, monthGrid(2028, 2).flatten().filterNotNull().size)
        assertEquals(28, monthGrid(2027, 2).flatten().filterNotNull().size)
    }

    @Test
    fun `the picker opens on the due date, else on today`() {
        assertEquals(2027 to 3, openOn("2027-03-09", today))
        assertEquals(2026 to 12, openOn(null, today))
    }
}
