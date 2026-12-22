package com.uesteibar.zirkular.ui.issue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SCREEN = 2_400

class NearScreenTest {
    @Test
    fun `all that is on screen is drawn, wherever the page is scrolled`() {
        for (above in -5_000..20_000 step 100) {
            val drawn = drawnPart(above, SCREEN)
            assertTrue("$above: $drawn", above in drawn && above + SCREEN in drawn)
        }
    }

    @Test
    fun `what is drawn is a few screens and changes once for each screen scrolled`() {
        val parts = (0 until 5 * SCREEN).map { drawnPart(it, SCREEN) }.distinct()
        assertEquals(5, parts.size)
        assertTrue(parts.all { it.last - it.first < 3 * SCREEN })
    }
}
