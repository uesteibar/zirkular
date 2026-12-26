@file:OptIn(ExperimentalCoroutinesApi::class)

package com.uesteibar.zirkular.ui.components

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

private const val UPRIGHT = 411
private const val SIDEWAYS = 914

private fun up(width: Int) = KeyboardRoom(shown = true, width)
private fun gone(width: Int) = KeyboardRoom(shown = false, width)

class KeyboardClosedTest {
    /** When the keyboard counts as closed, in ms, over [seen]: what the screen shows, each from its time on. */
    private fun closings(vararg seen: Pair<Long, KeyboardRoom>): List<Long> {
        val times = mutableListOf<Long>()
        runTest {
            flow {
                seen.forEach { (at, room) ->
                    delay(at - currentTime)
                    emit(room)
                }
            }.onKeyboardClosed { times += currentTime }
        }
        return times
    }

    @Test
    fun `the keyboard closes at once when somebody closes it`() {
        assertEquals(listOf(100L), closings(0L to gone(UPRIGHT), 50L to up(UPRIGHT), 100L to gone(UPRIGHT)))
    }

    @Test
    fun `a turn of the phone hides the keyboard for a moment, and that closes nothing`() {
        val turned = arrayOf(0L to up(UPRIGHT), 100L to up(SIDEWAYS), 175L to gone(SIDEWAYS), 300L to up(SIDEWAYS))
        assertEquals(emptyList<Long>(), closings(*turned))
        assertEquals(listOf(5000L), closings(*turned, 5000L to gone(SIDEWAYS)))
        assertEquals(emptyList<Long>(), closings(*turned, 400L to up(UPRIGHT), 475L to gone(UPRIGHT), 600L to up(UPRIGHT)))
    }

    @Test
    fun `a keyboard that a turn hides for good is closed`() {
        assertEquals(listOf(175L + BACK_AFTER_TURN_MS), closings(0L to up(UPRIGHT), 100L to up(SIDEWAYS), 175L to gone(SIDEWAYS)))
    }
}
