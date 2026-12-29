package com.uesteibar.zirkular.ui.views

import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.ViewDisplay
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.ui.daily.DailyGrouping
import com.uesteibar.zirkular.ui.lists.Grouping
import com.uesteibar.zirkular.ui.lists.ListsUiState
import com.uesteibar.zirkular.ui.lists.ProjectLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageSettingsTest {
    private val ui = ListsUiState()
    private val view = SavedView("v1", "p", "Board", display = ViewDisplay(layout = "board", group = "epic", dailyGroup = "none"))
    private val asksForDone = listOf(ViewFilter("status", ViewFilter.IS, listOf("done", "canceled")))

    private fun device() = DeviceSettings(ui, "p")
    private fun of(view: SavedView) = ViewSettings(ui, view, ui.views.shown(view))

    @Test
    fun `a view shows as it is saved, and changing it leaves the device's settings alone`() {
        assertEquals(
            Triple(ProjectLayout.Board, Grouping.Epic, DailyGrouping.None),
            of(view).display.run { Triple(layout, grouping, dailyGrouping) },
        )
        of(view).selectLayout(ProjectLayout.Daily)
        of(view).selectGrouping(Grouping.Assignee)
        of(view).toggleSubIssues()
        of(view).toggleCanceled()
        assertEquals(ViewDisplay("daily", "assignee", "none", done = false, canceled = true, subIssues = false), ui.views.shown(view).display)
        assertEquals(PageDisplay(), device().display)
    }

    @Test
    fun `changing All issues changes no view`() {
        device().selectLayout(ProjectLayout.Daily)
        device().selectGrouping(Grouping.Assignee)
        device().toggleDone()
        device().filter { asksForDone }
        assertFalse(ui.views.isChanged(view))
        assertEquals(asksForDone, device().filters)
        assertEquals(PageDisplay(ProjectLayout.Daily, Grouping.Assignee, showDone = true, canceledAsked = true, doneAsked = true), device().display)
    }

    @Test
    fun `a filter that asks for done or canceled issues shows them, whatever the switch says`() {
        for (page in listOf(device(), of(view))) {
            assertFalse(page.display.doneOpen || page.display.canceledOpen)
            page.filter { asksForDone }
        }
        for (page in listOf(device(), of(view))) {
            assertTrue(page.display.doneOpen && page.display.canceledOpen)
            assertFalse("the switches stay as they are", page.display.showDone || page.display.showCanceled)
        }
    }

    @Test
    fun `folding Done in a view is yours, not a change to the view`() {
        val open = view.copy(display = view.display.copy(done = true))
        of(open).foldDone()
        assertFalse(of(open).display.doneOpen)
        assertFalse(ui.views.isChanged(open))
        of(open).filter { asksForDone }
        assertTrue("a new filter that asks for them opens them again", of(open).display.doneOpen)
    }

    @Test
    fun `folding Done in All issues stays the switch it was`() {
        device().foldDone()
        assertTrue(device().display.showDone && device().display.doneOpen)
    }

    @Test
    fun `a new view takes what is on screen`() {
        device().selectLayout(ProjectLayout.Board)
        device().selectGrouping(Grouping.Epic)
        device().toggleSubIssues()
        assertEquals(ViewDisplay("board", "epic", "status", subIssues = false), device().display.toView())
    }
}
