package com.uesteibar.zirkular.ui.pickers

import com.uesteibar.zirkular.replica.Due
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class DuePickTest {
    private val now = ZonedDateTime.of(2026, 12, 22, 14, 20, 0, 0, ZoneId.of("Europe/Madrid"))
    private val written = mutableListOf<Due?>()
    private var closed = 0

    private fun picker(saved: Due?) = DuePick(saved, onPick = { written += it }, onDismiss = { closed++ })

    @Test fun withoutTouchingTheTimeOneTapOnADayWritesItAndKeepsTheTimeItHad() {
        picker(null).pickDay("2026-12-24")
        picker(Due("2026-12-24", "15:00")).pickDay("2026-12-28")

        assertEquals(listOf(Due("2026-12-24"), Due("2026-12-28", "15:00")), written)
        assertEquals(2, closed)
    }

    @Test fun onceTheTimeIsTouchedEveryChoiceWaitsForDone() {
        val pick = picker(null)
        pick.addTime(now)
        assertEquals("today, at the next full hour", Due("2026-12-22", "15:00"), pick.due)

        pick.pickDay("2026-12-24")
        pick.setTime("17:30")
        assertEquals(emptyList<Due?>(), written)

        pick.done()
        assertEquals(listOf(Due("2026-12-24", "17:30")), written)
        assertEquals(1, closed)
    }

    @Test fun aTimeIsAddedToTheDayItHasOrTheOneJustTyped() {
        val saved = picker(Due("2026-12-24"))
        saved.addTime(now)
        assertEquals(Due("2026-12-24", "09:00"), saved.due)

        val typed = picker(Due("2026-12-24"))
        typed.type("2026-12-28")
        typed.addTime(now)
        assertEquals(Due("2026-12-28", "09:00"), typed.due)
        assertEquals("the field is free for a time", "", typed.text)
    }

    @Test fun removingTheTimeKeepsTheDayAndWaitsForDone() {
        val pick = picker(Due("2026-12-24", "15:00"))
        pick.removeTime()
        assertEquals(Due("2026-12-24"), pick.due)
        assertTrue(pick.held)
        assertEquals("the ruler folds away where it was", "15:00", pick.rulerTime)

        pick.done()
        assertEquals(listOf(Due("2026-12-24")), written)
    }

    @Test fun aTypedTimeIsTakenAsItIsTypedAndTextThatIsNoTimeGivesTheOneFromBefore() {
        val pick = picker(Due("2026-12-24", "15:00"))
        val told = listOf("7", "7:4", "7:40", "99").map { pick.type(it); pick.due?.time }
        assertEquals(listOf("07:00", "15:00", "07:40", "15:00"), told)

        pick.type("7:40")
        pick.setTime("08:00")
        assertEquals("the ruler takes over from the text", "", pick.text)
        assertEquals(Due("2026-12-24", "08:00"), pick.due)
    }

    @Test fun textThatIsNoTimeIsRefusedAndTheCardStaysOpen() {
        val pick = picker(Due("2026-12-24", "15:00"))
        pick.type("99")
        assertFalse(pick.refused)
        pick.done()
        assertTrue(pick.refused)
        assertEquals(0, closed)

        pick.type("9")
        assertFalse(pick.refused)
        pick.done()
        assertEquals(listOf(Due("2026-12-24", "09:00")), written)
    }

    @Test fun aTapOutsideWritesOnlyATouchedTime() {
        picker(Due("2026-12-24", "15:00")).leave()
        assertEquals(emptyList<Due?>(), written)

        val touched = picker(Due("2026-12-24", "15:00"))
        touched.setTime("16:00")
        touched.leave()
        assertEquals(listOf(Due("2026-12-24", "16:00")), written)
        assertEquals(2, closed)
    }

    @Test fun withoutATimeTheFieldTakesADayAndEnterWritesIt() {
        val pick = picker(null)
        pick.type("2026-12-2")
        assertNull(pick.typedDay)
        pick.submit()
        assertEquals(0, closed)

        pick.type("2026-12-28")
        assertEquals("2026-12-28", pick.typedDay)
        pick.submit()
        assertEquals(listOf(Due("2026-12-28")), written)
    }
}
