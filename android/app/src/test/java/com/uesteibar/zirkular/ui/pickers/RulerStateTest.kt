package com.uesteibar.zirkular.ui.pickers

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

private const val FRAME_NS = 16_000_000L
private const val LONG_ENOUGH = 200
private const val ROUNDING = 0.001f

class RulerStateTest {
    private val clock = BroadcastFrameClock()
    private val told = mutableListOf<String>()
    private var now = 0L

    private fun ruler(time: String, motion: Float = 1f) = RulerState(
        time,
        CoroutineScope(UnconfinedTestDispatcher(TestScope().testScheduler) + Job() + clock + Scale(motion)),
    ) { told += it }

    private class Scale(override val scaleFactor: Float) : MotionDurationScale

    private fun frames(count: Int = LONG_ENOUGH) = repeat(count) {
        now += FRAME_NS
        clock.sendFrame(now)
    }

    @Test fun underTheHandItTellsEachStepOnceAndStaysInsideTheDay() {
        val ruler = ruler("23:00")
        repeat(12) { ruler.dragBy(0.5f) }

        assertEquals(listOf("23:15", "23:30", "23:45"), told)
        assertEquals(95f, ruler.place, ROUNDING)
    }

    @Test fun thrownItCoastsTellsTheTimesOnItsWayAndRestsOnAStep() {
        val ruler = ruler("09:00")
        ruler.dragBy(0.3f)
        ruler.letGo(speed = 0.05f)
        frames(3)
        assertTrue("still on its way", ruler.moving)

        frames()
        assertEquals("12:00", told.last())
        assertEquals(48f, ruler.place, ROUNDING)
        assertEquals("never back", told.sorted(), told)
        assertTrue(told.size > 6)
    }

    @Test fun aTapTellsTheTimeAtOnceAndTheRulerFollows() {
        val ruler = ruler("09:00")
        ruler.sendBy(4.2f)
        assertEquals(listOf("10:00"), told)
        assertEquals(36f, ruler.place, ROUNDING)

        frames()
        assertEquals(40f, ruler.place, ROUNDING)
        ruler.sendBy(0.3f)
        assertEquals("a tap on the pin is no other time", listOf("10:00"), told)
    }

    @Test fun aTimeSetElsewhereMovesItWithoutTellingEvenBetweenTwoSteps() {
        val ruler = ruler("09:00")
        ruler.follow("07:40", seen = true)
        frames(2)
        assertTrue(ruler.moving)
        frames()
        assertEquals(30.667f, ruler.place, ROUNDING)

        ruler.follow("15:00", seen = false)
        assertEquals("closed, it is just there", 60f, ruler.place, ROUNDING)
        assertEquals(emptyList<String>(), told)
    }

    @Test fun aTimeItToldItselfDoesNotStopIt() {
        val ruler = ruler("09:00")
        ruler.letGo(speed = 0.05f)
        frames(4)
        ruler.follow(told.last(), seen = true)
        frames()

        assertEquals("rests where it was thrown", 48, ruler.place.roundToInt())
    }

    @Test fun aRulerWithALastStepCannotGoPastItByHandThrowOrTap() {
        val ruler = ruler("09:00")
        ruler.last = 40
        repeat(20) { ruler.dragBy(1f) }
        assertEquals("10:00", told.last())
        assertEquals(40f, ruler.place, ROUNDING)

        ruler.dragBy(-4f)
        ruler.letGo(speed = 0.1f)
        frames()
        assertEquals(40f, ruler.place, ROUNDING)

        ruler.dragBy(-4f)
        ruler.sendBy(12f)
        frames()
        assertEquals("10:00", told.last())
        assertEquals(40f, ruler.place, ROUNDING)
    }

    @Test fun withoutAnimationsItIsAtItsPlaceInOneFrame() {
        val ruler = ruler("09:00", motion = 0f)
        ruler.sendBy(8f)
        frames(1)
        assertEquals(44f, ruler.place, ROUNDING)
    }
}
