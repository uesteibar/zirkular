package com.uesteibar.zirkular.replica

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DueDatesTest {
    private val today = LocalDate.of(2026, 12, 18)

    @Test
    fun `a due label is the short date, with the year only when it is not the current one`() {
        assertEquals("Dec 20", dueLabel("2026-12-20", today))
        assertEquals("Jan 5, 2027", dueLabel("2027-01-05", today))
        assertEquals("Dec 31, 2025", dueLabel("2025-12-31", today))
    }

    @Test
    fun `a day before today on an open issue is overdue, the day itself and later are not`() {
        assertTrue(isOverdue("2026-12-17", "todo", today))
        assertTrue(isOverdue("2026-12-17", "in_progress", today))
        assertFalse(isOverdue("2026-12-18", "todo", today))
        assertFalse(isOverdue("2026-12-19", "todo", today))
    }

    @Test
    fun `a closed issue or an issue with no date is never overdue`() {
        assertFalse(isOverdue("2020-01-01", "done", today))
        assertFalse(isOverdue("2020-01-01", "canceled", today))
        assertFalse(isOverdue(null, "todo", today))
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
