package com.uesteibar.zirkular.ui.push

import org.junit.Assert.assertEquals
import org.junit.Test

class ClockTest {
    @Test
    fun `the server's HH_MM and the picker's hour and minute go both ways`() {
        assertEquals(7 to 5, parseClock("07:05"))
        assertEquals("07:05", formatClock(7, 5))
        assertEquals("22:00", formatClock(parseClock("22:00").first, parseClock("22:00").second))
    }
}
