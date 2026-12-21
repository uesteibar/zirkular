package com.uesteibar.zirkular.ui.inbox

import org.junit.Assert.assertEquals
import org.junit.Test

class RangeSliderTest {
    // A 100..1000 track on a 50 step, 1000 px wide with 50 px of padding each side: 1 px = 1 unit.
    private val width = 1000f
    private val pad = 50f
    private val min = 100.0
    private val max = 1000.0
    private val step = 50.0

    @Test
    fun theValueUnderTheFingerFollowsTheTrackAndStaysInsideIt() {
        assertEquals(100.0, sliderValueAt(50f, width, pad, min, max), 1e-9)
        assertEquals(550.0, sliderValueAt(500f, width, pad, min, max), 1e-9)
        assertEquals(1000.0, sliderValueAt(950f, width, pad, min, max), 1e-9)
        assertEquals(100.0, sliderValueAt(-30f, width, pad, min, max), 1e-9)
        assertEquals(1000.0, sliderValueAt(1200f, width, pad, min, max), 1e-9)
    }

    @Test
    fun aTouchTakesTheNearerHandleAndStackedHandlesGoTheWayOfTheFinger() {
        assertEquals(RangeHandle.Lo, nearestHandle(250.0, lo = 300.0, hi = 800.0))
        assertEquals(RangeHandle.Hi, nearestHandle(700.0, lo = 300.0, hi = 800.0))
        assertEquals(RangeHandle.Hi, nearestHandle(600.0, lo = 500.0, hi = 500.0))
        assertEquals(RangeHandle.Lo, nearestHandle(400.0, lo = 500.0, hi = 500.0))
        assertEquals(RangeHandle.Lo, nearestHandle(500.0, lo = 500.0, hi = 500.0))
    }

    @Test
    fun aMovedHandleSnapsToTheStepAndNeverCrossesTheOther() {
        assertEquals(650.0 to 800.0, moveHandle(RangeHandle.Lo, 640.0, 300.0, 800.0, min, max, step))
        assertEquals(800.0 to 800.0, moveHandle(RangeHandle.Lo, 930.0, 300.0, 800.0, min, max, step))
        assertEquals(300.0 to 450.0, moveHandle(RangeHandle.Hi, 460.0, 300.0, 800.0, min, max, step))
        assertEquals(300.0 to 300.0, moveHandle(RangeHandle.Hi, 120.0, 300.0, 800.0, min, max, step))
        assertEquals(100.0 to 800.0, moveHandle(RangeHandle.Lo, 20.0, 300.0, 800.0, min, max, step))
        assertEquals(300.0 to 1000.0, moveHandle(RangeHandle.Hi, 2000.0, 300.0, 800.0, min, max, step))
    }
}
