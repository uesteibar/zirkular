package com.uesteibar.zirkular.ui.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetUpNavTest {
    @Test
    fun `the board on the screen opens on Done`() {
        assertEquals("p1", doneBoardId(project = "p1", onPage = false, current = "p1", under = null))
    }

    @Test
    fun `the page of the steps over the board opens that board on Done`() {
        assertEquals("p1", doneBoardId(project = "p1", onPage = true, current = null, under = "p1"))
    }

    @Test
    fun `another project's board is left as it is, on the screen or under the page`() {
        assertNull(doneBoardId(project = "p1", onPage = false, current = "p2", under = null))
        assertNull(doneBoardId(project = "p1", onPage = true, current = null, under = "p2"))
    }

    @Test
    fun `another screen is left as it is, even over the board`() {
        assertNull(doneBoardId(project = "p1", onPage = false, current = null, under = "p1"))
    }
}
