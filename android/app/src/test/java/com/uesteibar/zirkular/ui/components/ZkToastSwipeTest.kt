package com.uesteibar.zirkular.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZkToastSwipeTest {

    @Test
    fun `distance past one third of the pill width dismisses in either direction`() {
        val width = 600f
        assertFalse(toastSwipeDismisses(199f, width, 0f))
        assertTrue(toastSwipeDismisses(200f, width, 0f))
        assertFalse(toastSwipeDismisses(-199f, width, 0f))
        assertTrue(toastSwipeDismisses(-200f, width, 0f))
    }

    @Test
    fun `a fling dismisses even below the distance threshold`() {
        assertFalse(toastSwipeDismisses(20f, 600f, 999f))
        assertTrue(toastSwipeDismisses(20f, 600f, 1_000f))
        assertTrue(toastSwipeDismisses(-20f, 600f, -1_000f))
        assertTrue(toastSwipeDismisses(0f, 0f, 1_500f))
    }

    @Test
    fun `unmeasured width does not dismiss a slow drag`() {
        assertFalse(toastSwipeDismisses(500f, 0f, 0f))
    }

    @Test
    fun `slide-out follows the offset, or the fling when it is a fling`() {
        assertEquals(1f, toastSwipeDirection(250f, 0f), 0f)
        assertEquals(-1f, toastSwipeDirection(-250f, 0f), 0f)
        assertEquals(-1f, toastSwipeDirection(40f, -1_200f), 0f)
        assertEquals(1f, toastSwipeDirection(-40f, 1_200f), 0f)
    }
}
