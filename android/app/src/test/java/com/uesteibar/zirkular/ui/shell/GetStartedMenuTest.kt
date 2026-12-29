package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.ui.components.menuSlotLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GetStartedMenuTest {
    private fun steps(connected: Boolean) =
        listOf(GetStartedStep(Step.Connect, connected), GetStartedStep(Step.Project, false))

    @Test
    fun `the menu says Connect an agent once`() {
        assertFalse("the group's first step offers it", showsConnectRow(steps(connected = false)))
        assertTrue(showsConnectRow(steps(connected = true)))
        assertTrue(showsConnectRow(null))
    }

    @Test
    fun `the menu button's name says all its dot stands for`() {
        assertEquals("Menu", menuSlotLabel(newElsewhere = false, getStarted = false))
        assertEquals("Menu, new in another workspace", menuSlotLabel(newElsewhere = true, getStarted = false))
        assertEquals("Menu, steps to get started", menuSlotLabel(newElsewhere = false, getStarted = true))
        assertEquals("Menu, new in another workspace, steps to get started", menuSlotLabel(newElsewhere = true, getStarted = true))
        assertEquals("Menu, update to 0.15.0", menuSlotLabel(newElsewhere = false, getStarted = false, update = "0.15.0"))
    }
}
