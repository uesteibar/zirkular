package com.uesteibar.zirkular.ui.pickers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectAgentRowTest {
    @Test
    fun `the last row of an assignee list stays until a search rules it out`() {
        assertTrue(showsConnectAgentRow(""))
        assertTrue(showsConnectAgentRow("  "))
        assertTrue(showsConnectAgentRow(" connect"))
        assertTrue(showsConnectAgentRow("Agent"))
        assertFalse(showsConnectAgentRow("lark"))
    }
}
