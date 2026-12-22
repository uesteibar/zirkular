package com.uesteibar.zirkular.ui.issue

import org.junit.Assert.assertTrue
import org.junit.Test

private const val SCREEN = 2_400

class NearScreenTest {
    @Test
    fun `all that is on screen is drawn, wherever the page is scrolled and however little of it shows`() {
        for (screen in listOf(1, 100, SCREEN)) for (above in -5_000..20_000 step 100) {
            val drawn = drawnPart(above, screen)
            assertTrue("$above of $screen: $drawn", above in drawn && above + screen in drawn)
        }
    }

    @Test
    fun `a scroll brings in a part of a screen at a time, so no frame draws a whole one`() {
        val parts = (0 until 5 * SCREEN).map { drawnPart(it, SCREEN) }.distinct()
        assertTrue(parts.zipWithNext().all { (a, b) -> b.last - a.last < SCREEN / 3 })
        assertTrue(parts.size <= 5 * 4)
        assertTrue(parts.all { it.last - it.first < 2 * SCREEN })
    }
}
