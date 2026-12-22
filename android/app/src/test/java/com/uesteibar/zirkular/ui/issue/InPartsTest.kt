package com.uesteibar.zirkular.ui.issue

import org.junit.Assert.assertEquals
import org.junit.Test

class InPartsTest {
    @Test
    fun `a long list comes a batch at a time and is whole from then on`() {
        assertEquals(45, nextBuilt(built = 30, total = 200))
        assertEquals(60, nextBuilt(built = 45, total = 200))
        assertEquals(WHOLE, nextBuilt(built = 195, total = 200))
        assertEquals(WHOLE, nextBuilt(built = WHOLE, total = 260))
    }

    @Test
    fun `a list that fits keeps room for what arrives live`() {
        assertEquals(45, nextBuilt(built = 30, total = 30))
        assertEquals(46, nextBuilt(built = 45, total = 31))
    }

    @Test
    fun `a history that loads after the page opened still comes in parts`() {
        val beforeItLoads = nextBuilt(built = 30, total = 1)

        assertEquals(30, beforeItLoads)
        assertEquals(45, nextBuilt(beforeItLoads, total = 200))
    }
}
