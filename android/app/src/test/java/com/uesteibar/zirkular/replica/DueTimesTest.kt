package com.uesteibar.zirkular.replica

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

/** The cases of web/src/ui/dueTime.test.ts. */
class DueTimesTest {
    @Test
    fun `a typed time is read the ways people write it`() {
        val typed = mapOf(
            "15" to "15:00", "7" to "07:00", "1530" to "15:30", "930" to "09:30", "15:30" to "15:30", "07:40" to "07:40",
            "3pm" to "15:00", "3:30 pm" to "15:30", " 3:30 PM " to "15:30", "12am" to "00:00", "12pm" to "12:00",
            "noon" to "12:00", "midnight" to "00:00",
        )
        assertEquals(typed, typed.mapValues { (text, _) -> parseTime(text) })
    }

    @Test
    fun `what is no time of day is refused`() {
        for (text in listOf("", "24", "99", "15:60", "13pm", "0am", "15:3", "soon", "-3", "153045")) assertNull(text, parseTime(text))
    }

    @Test
    fun `a new time starts at the next full hour of today, and at nine on another day`() {
        fun at(clock: String) = ZonedDateTime.parse("2026-12-22T$clock:00+01:00[Europe/Madrid]")
        assertEquals("12:00", startTime("2026-12-22", at("11:40")))
        assertEquals("09:00", startTime("2026-12-24", at("11:40")))
        assertEquals("late in the evening it stays inside today", "23:00", startTime("2026-12-22", at("23:20")))
    }

    @Test
    fun `a quarter goes to the next one on the clock, an hour keeps the minutes, and both stay inside the day`() {
        val moves = mapOf(
            ("07:40" to 15) to "07:45", ("07:40" to -15) to "07:30", ("07:45" to 15) to "08:00",
            ("07:40" to 60) to "08:40", ("07:40" to -60) to "06:40",
            ("23:45" to 15) to "23:45", ("23:50" to 60) to "23:50", ("00:10" to -15) to "00:00", ("00:30" to -60) to "00:00",
        )
        assertEquals(moves, moves.mapValues { (move, _) -> laterBy(move.first, move.second) })
    }

    @Test
    fun `a time between two steps has a place between them, and a place reads as its nearest step`() {
        assertEquals(31f, stepOf("07:45"), 0f)
        assertEquals(30.667f, stepOf("07:40"), 0.001f)
        assertEquals("07:30", stepAt(30.4f))
        assertEquals("07:45", stepAt(30.6f))
    }

    /** The place of a fling after each of its frames, until it rests. */
    private fun run(from: Float, speed: Float, frameMs: Int = 16): List<Float> {
        val at = fling(from, speed)
        val places = mutableListOf(from)
        for (ms in frameMs until 5_000 step frameMs) {
            val spot = at(ms.toFloat())
            places += spot.place
            if (spot.resting) return places
        }
        throw AssertionError("never rests")
    }

    @Test
    fun `a fling coasts the way it was thrown and rests on a step`() {
        val places = run(46.3f, 0.05f)
        assertEquals(places.last().toInt().toFloat(), places.last(), 0f)
        assertTrue(places.last() > 48f)
        assertEquals(places.sorted(), places)
    }

    @Test
    fun `a ruler let go still goes to the nearest step`() {
        assertEquals(46f, run(46.3f, 0f).last(), 0f)
        assertEquals(47f, run(46.6f, 0f).last(), 0f)
    }

    @Test
    fun `a fling rests on the same step whatever the frame rate of the screen`() {
        assertEquals(run(20f, 0.1f, 8).last(), run(20f, 0.1f, 33).last(), 0f)
    }

    @Test
    fun `a fling stops at both ends of the day, and none is faster than full speed`() {
        assertEquals(95f, run(90f, FULL_SPEED).last(), 0f)
        assertEquals(0f, run(4f, -FULL_SPEED).last(), 0f)
        assertEquals(run(10f, FULL_SPEED).last(), run(10f, FULL_SPEED * 9).last(), 0f)
    }

    @Test
    fun `a glide never passes its place and rests on it, between two steps too`() {
        val to = stepOf("07:40")
        val at = glide(46f, to)
        val places = listOf(0f, 16f, 50f, 120f, 300f, 900f).map { at(it).place }
        assertEquals(46f, places.first(), 0f)
        assertEquals(places.sortedDescending(), places)
        assertEquals(Spot(to, resting = true), at(900f))
    }
}
