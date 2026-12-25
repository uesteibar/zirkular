package com.uesteibar.zirkular.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** y grows downwards, as on screen. The stack would end at 1300. */
class ZkToastLiftTest {
    @Test
    fun `the stack stays where it is while no bar reaches it`() {
        assertEquals(0f, toastLift(foot = 1300f, floors = emptyList(), gap = 20f))
        assertEquals(0f, toastLift(foot = 1300f, floors = listOf(1400f), gap = 20f))
    }

    @Test
    fun `it goes above the highest bar that does`() {
        assertEquals(57f, toastLift(foot = 1300f, floors = listOf(1500f, 1263f), gap = 20f))
    }
}
