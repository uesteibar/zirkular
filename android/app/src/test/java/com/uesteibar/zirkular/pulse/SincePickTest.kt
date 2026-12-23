package com.uesteibar.zirkular.pulse

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SincePickTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private fun wall(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private val now = wall("2026-12-23T10:12")
    private val picked = mutableListOf<String>()
    private var closed = 0
    private val pick = SincePick(onPick = { picked += it }, onDismiss = { closed++ })

    @Test fun `opening it from the row is a change, which a tap outside applies`() {
        pick.open(from = wall("2026-12-22T10:12"), now = now, zone = zone)
        assertEquals(wall("2026-12-22T10:00"), pick.at)

        pick.leave()
        assertEquals(listOf("${wall("2026-12-22T10:00")}"), picked)
        assertEquals(1, closed)
    }

    @Test fun `a moment already picked is applied only after a change`() {
        pick.show(wall("2026-12-22T07:15"))
        pick.leave()
        assertEquals(emptyList<String>(), picked)

        pick.pickDay(LocalDate.parse("2026-12-19"), now, zone)
        pick.leave()
        assertEquals(listOf("${wall("2026-12-19T07:15")}"), picked)
    }

    @Test fun `done applies what is shown`() {
        pick.show(wall("2026-12-22T07:15"))
        pick.done()
        assertEquals(listOf("${wall("2026-12-22T07:15")}"), picked)
        assertEquals(1, closed)
    }

    @Test fun `the ruler sets the time of the shown day, never after now`() {
        pick.show(wall("2026-12-22T07:15"))
        pick.setTime("18:30", now, zone)
        assertEquals(wall("2026-12-22T18:30"), pick.at)

        pick.pickDay(LocalDate.parse("2026-12-23"), now, zone)
        pick.setTime("18:30", now, zone)
        assertEquals(wall("2026-12-23T10:00"), pick.at)
    }

    @Test fun `with nothing shown a tap outside only closes`() {
        pick.leave()
        assertEquals(emptyList<String>(), picked)
        assertEquals(1, closed)
        assertNull(pick.at)
    }
}
