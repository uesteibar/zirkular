package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.ui.issue.ISSUE_ROUTE_PATTERN
import com.uesteibar.zirkular.ui.recurring.RECURRING_ROUTE
import com.uesteibar.zirkular.ui.workspaces.WORKSPACE_SETTINGS_ROUTE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlacesTest {
    @Test
    fun `a page inside a place is under that place`() {
        assertEquals(Place.MyIssues, Place.under(Place.MyIssues.route))
        assertEquals(Place.Projects, Place.under("project/{id}"))
        assertEquals(Place.Projects, Place.under("project/{id}/epic/{epicId}"))
        assertEquals(Place.Projects, Place.under(RECURRING_ROUTE))
        assertEquals(Place.Members, Place.under("member/{id}"))
    }

    @Test
    fun `a page that opens from anywhere is under none`() {
        assertNull(Place.under(ISSUE_ROUTE_PATTERN))
        assertNull(Place.under("request/{id}"))
        assertNull(Place.under(WORKSPACE_SETTINGS_ROUTE))
        assertNull(Place.under(null))
    }
}
