package com.uesteibar.zirkular.ui.lists

import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.ui.views.DeviceSettings
import com.uesteibar.zirkular.ui.views.ViewSettings
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class ProjectPageTest {
    private val ui = ListsUiState()
    private val project = Project(id = "p1", key = "OPS", name = "Ops", nextNumber = 1, createdAt = 1)
    private val label = ViewFilter("label", "is", listOf("bug", "design"))
    private val due = ViewFilter("due", "is", listOf("today"))
    private val saved = SavedView(id = "v1", projectId = "p1", name = "Bugs", filters = listOf(label))

    private fun page(view: SavedView?, editing: Boolean = false) = ProjectPage(
        state = ReplicaState(),
        me = "m1",
        ui = ui,
        project = project,
        saved = view,
        views = listOf(saved),
        settings = if (view != null) ViewSettings(ui, view, ui.views.shown(view)) else DeviceSettings(ui, "p1"),
        editing = editing,
        everyIssue = emptyList(),
        issues = emptyList(),
        now = ZonedDateTime.of(2026, 12, 28, 9, 0, 0, 0, ZoneOffset.UTC),
    )

    @Test
    fun `Filter counts the filters of a view, not their values, while the view is changed`() {
        assertEquals(0, page(saved).filterCount)
        ui.views.show(saved) { it.copy(layout = "board") }
        assertEquals(1, page(saved).filterCount)
        ui.views.filter(saved) { it + due }
        assertEquals(2, page(saved).filterCount)
        assertEquals("the form has its own list of them", 0, page(saved, editing = true).filterCount)
    }

    @Test
    fun `Filter counts the filters of All issues while there are some`() {
        assertEquals(0, page(null).filterCount)
        ui.setFilters("p1", listOf(label, due))
        assertEquals(2, page(null).filterCount)
    }
}
