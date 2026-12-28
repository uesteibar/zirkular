package com.uesteibar.zirkular.ui.views

import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.FILTER_ME
import com.uesteibar.zirkular.replica.FILTER_NONE
import com.uesteibar.zirkular.replica.FilterField
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.ViewDisplay
import com.uesteibar.zirkular.replica.ViewDisplayPatch
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.replica.AGENT
import com.uesteibar.zirkular.replica.AgentAccess
import com.uesteibar.zirkular.replica.HUMAN
import com.uesteibar.zirkular.replica.newMember
import com.uesteibar.zirkular.replica.newProject
import com.uesteibar.zirkular.api.ViewPatch
import com.uesteibar.zirkular.ui.lists.ProjectLayout
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun isOf(field: FilterField, vararg values: String) = ViewFilter(field.wire, ViewFilter.IS, values.toList())
private fun isNotOf(field: FilterField, vararg values: String) = ViewFilter(field.wire, ViewFilter.IS_NOT, values.toList())

class ViewRulesTest {
    private val bugs = SavedView("v1", "p", "Bugs", listOf(isOf(FilterField.Label, "bug")), rank = "V")
    private val replica = Replica(
        projects = mapOf(
            "p" to newProject(),
            "closed" to newProject("closed", "CLO").copy(agentAccess = AgentAccess.SELECTED, agents = listOf("bot")),
        ),
        members = listOf(
            newMember("ana", HUMAN, "Ana"), newMember("bo", HUMAN, "Bo"), newMember("bot", AGENT, "Scout"),
            newMember("other", AGENT, "Forge"), newMember("left", HUMAN, "Lee", revoked = true),
        ).associateBy { it.id },
        epics = listOf(
            Epic("old", "p", "Old", createdAt = 1, archived = true),
            Epic("live", "p", "Live", createdAt = 2),
            Epic("far", "closed", "Far", createdAt = 3),
        ).associateBy { it.id },
        labels = listOf("bug", "ui"),
        views = mapOf("v1" to bugs),
    )

    // What you changed and have not saved.

    @Test
    fun `a change holds only what you touched, and the rest follows the server`() {
        val changes = ViewChanges()
        changes.show(bugs) { it.copy(layout = "board") }
        val renamed = bugs.copy(name = "Defects", filters = emptyList(), display = ViewDisplay(group = "epic"))
        assertEquals(renamed.copy(display = ViewDisplay(layout = "board", group = "epic")), changes.shown(renamed))
        assertTrue(changes.isChanged(renamed))
    }

    @Test
    fun `setting everything back by hand leaves no change`() {
        val changes = ViewChanges()
        changes.filter(bugs) { it.toggled(FilterField.Label, "ui") }
        changes.show(bugs) { it.copy(done = true) }
        assertTrue(changes.isChanged(bugs))
        changes.filter(bugs) { it.toggled(FilterField.Label, "ui") }
        assertTrue(changes.isChanged(bugs))
        changes.show(bugs) { it.copy(done = false) }
        assertFalse(changes.isChanged(bugs))
    }

    @Test
    fun `the order that filters and values were picked in is no change`() {
        val two = bugs.copy(filters = listOf(isOf(FilterField.Label, "bug", "ui"), isOf(FilterField.Epic, "live")))
        val changes = ViewChanges()
        changes.filter(two) { it.toggled(FilterField.Label, "bug") }
        changes.filter(two) { it.toggled(FilterField.Label, "bug") }
        assertFalse(changes.isChanged(two))
    }

    @Test
    fun `a change is gone for good once the server says the same`() {
        val changes = ViewChanges()
        changes.show(bugs) { it.copy(layout = "board") }
        changes.settle(mapOf("v1" to bugs.copy(display = ViewDisplay(layout = "board"))))
        assertFalse(changes.isChanged(bugs))
    }

    @Test
    fun `a refused save puts the change back under what you changed since`() {
        val changes = ViewChanges()
        changes.show(bugs) { it.copy(layout = "board", done = true) }
        val sent = changes.take(bugs)
        assertEquals(ViewPatch(display = ViewDisplayPatch(layout = "board", done = true)), sent.toPatch())
        assertFalse(changes.isChanged(bugs))

        changes.show(bugs) { it.copy(layout = "daily") }
        changes.putBack(bugs, sent)
        assertEquals(ViewDisplay(layout = "daily", done = true), changes.shown(bugs).display)
    }

    @Test
    fun `each view has its own change, and Reset drops one`() {
        val other = bugs.copy(id = "v2")
        val changes = ViewChanges()
        changes.show(bugs) { it.copy(done = true) }
        changes.show(other) { it.copy(done = true) }
        changes.reset("v1")
        assertFalse(changes.isChanged(bugs))
        assertTrue(changes.isChanged(other))
    }

    // Filters.

    @Test
    fun `a value goes on and off, and the last one takes the filter with it`() {
        val one = emptyList<ViewFilter>().toggled(FilterField.Label, "bug")
        assertEquals(listOf(isOf(FilterField.Label, "bug")), one)
        val not = one.withOp(FilterField.Label, isNot = true).toggled(FilterField.Label, "ui")
        assertEquals(listOf(isNotOf(FilterField.Label, "bug", "ui")), not)
        assertEquals(emptyList<ViewFilter>(), not.toggled(FilterField.Label, "BUG").toggled(FilterField.Label, "ui"))
        assertEquals(emptyList<ViewFilter>(), not.without(FilterField.Label.wire))
    }

    @Test
    fun `a chip says its filter in words`() {
        fun words(filter: ViewFilter) = "${opWords(filter)} ${valueWords(replica, filter)}"
        assertEquals("is Me", words(isOf(FilterField.Assignee, FILTER_ME)))
        assertEquals("is not No assignee", words(isNotOf(FilterField.Assignee, FILTER_NONE)))
        assertEquals("is any of Ana, Scout", words(isOf(FilterField.Assignee, "ana", "bot")))
        assertEquals("is none of 3 people", words(isNotOf(FilterField.Assignee, "ana", "bot", "bo")))
        assertEquals("is any of 3 labels", words(isOf(FilterField.Label, "a", "b", "c")))
        assertEquals("is Next 7 days", words(isOf(FilterField.Due, "next_7_days")))
        assertEquals("is In progress", words(isOf(FilterField.Status, "in_progress")))
    }

    @Test
    fun `what is gone keeps a name and can be unticked`() {
        fun words(filter: ViewFilter) = valueWords(replica, filter)
        assertEquals("Deleted epic", words(isOf(FilterField.Epic, "nope")))
        assertEquals("Someone who left", words(isOf(FilterField.Assignee, "left")))
        assertEquals("Someone who left", words(isOf(FilterField.Assignee, "nope")))
        assertEquals("legacy", words(isOf(FilterField.Label, "legacy")))

        val gone = filterChoices(replica, FilterField.Epic, "p", listOf(isOf(FilterField.Epic, "nope"))).last()
        assertEquals("Deleted epic" to true, gone.label to gone.checked)
        assertTrue(filterChoices(replica, FilterField.Epic, "p", emptyList()).none { it.label == "Deleted epic" })
    }

    @Test
    fun `the values of a field start with the ones that name no thing`() {
        fun labels(field: FilterField) = filterChoices(replica, field, "p", emptyList()).map { it.label }
        assertEquals(listOf("Me", "No assignee", "Ana", "Bo", "Scout", "Forge"), labels(FilterField.Assignee))
        assertEquals(listOf("No epic", "Live", "Old"), labels(FilterField.Epic))
        assertEquals(listOf("No label", "bug", "ui"), labels(FilterField.Label))
        assertEquals(listOf("Overdue", "Today", "Next 7 days", "No due date"), labels(FilterField.Due))
        assertEquals("No complexity", labels(FilterField.Complexity).last())
        assertEquals(listOf("whoever is looking"), filterChoices(replica, FilterField.Assignee, "p", emptyList()).mapNotNull { it.note })
        assertEquals(listOf("Old"), filterChoices(replica, FilterField.Epic, "p", emptyList()).filter { it.archived }.map { it.label })
    }

    @Test
    fun `typing in the first list searches the values of every field`() {
        fun found(query: String, projectId: String? = "p") =
            searchChoices(replica, projectId, emptyList(), query).map { it.field to it.label }
        assertEquals(listOf(FilterField.Epic to "Live"), found("live"))
        assertEquals(listOf(FilterField.Due to "Today"), found("today"))
        assertTrue(found("no ").containsAll(listOf(FilterField.Assignee to "No assignee", FilterField.Epic to "No epic")))
        assertTrue("all projects has no Epic filter", found("live", projectId = null).isEmpty())
    }

    // The form.

    @Test
    fun `the form of a view sends its name and what was changed in it`() {
        val change = ViewChange(display = ViewDisplayPatch(group = "epic"))
        val form = ViewForm.edit(bugs, change)
        assertEquals("Bugs", form.name)
        assertEquals(ViewPatch(display = ViewDisplayPatch(group = "epic")), form.patch(bugs))
        assertEquals("Defects", form.copy(name = " Defects ").patch(bugs).name)
        assertEquals(bugs.filters + isOf(FilterField.Epic, "live"), form.filtered(bugs) { it.toggled(FilterField.Epic, "live") }.patch(bugs).filters)
    }

    @Test
    fun `a new view keeps the filters and display on screen`() {
        val filters = listOf(isOf(FilterField.Assignee, FILTER_ME))
        val form = ViewForm.new(filters, ViewDisplay(layout = "board", subIssues = false))
        val shown = form.over(ViewForm.blank("p"))
        assertEquals(filters to ViewDisplay(layout = "board", subIssues = false), shown.filters to shown.display)
    }

    @Test
    fun `the form needs a name of at most 80 characters`() {
        val form = ViewForm.new(emptyList(), ViewDisplay())
        assertFalse(form.isReady)
        assertFalse(form.named("  ").isReady)
        assertTrue(form.named("Mine").isReady)
        assertEquals(80, form.named("x".repeat(90)).name.length)
    }

    @Test
    fun `an open form comes back after the process died, a closed one does not`() {
        val form = ViewForm.edit(bugs, ViewChange()).named("Half typ").filtered(bugs) { it.toggled(FilterField.Label, "ui") }
        assertEquals(form, restoredForm(savedForm(form)!!))
        assertNull(savedForm(null))
        assertNull(restoredForm("not a form of this version"))
    }

    // A new issue on the page.

    private fun starts(vararg filters: ViewFilter, project: String = "p") =
        filledBy(filters.toList(), replica, project, me = "ana", today = LocalDate.of(2026, 12, 28))

    @Test
    fun `a new issue starts with each filter that names one thing`() {
        assertEquals(
            FilledPicks("in_progress", "ana", "live", "bug", "2026-12-28", "deep"),
            starts(
                isOf(FilterField.Status, "in_progress"), isOf(FilterField.Assignee, FILTER_ME), isOf(FilterField.Epic, "live"),
                isOf(FilterField.Label, "BUG"), isOf(FilterField.Due, "today"), isOf(FilterField.Complexity, "deep"),
            ),
        )
    }

    @Test
    fun `none, several, is not, closed and gone give a new issue nothing`() {
        val nothing = FilledPicks()
        for (filter in listOf(
            isOf(FilterField.Status, "done"), isOf(FilterField.Status, "canceled"), isOf(FilterField.Status, "todo", "backlog"),
            isNotOf(FilterField.Status, "todo"), isOf(FilterField.Assignee, FILTER_NONE), isOf(FilterField.Assignee, "left"),
            isOf(FilterField.Assignee, "nope"), isOf(FilterField.Epic, "old"), isOf(FilterField.Epic, "nope"), isOf(FilterField.Epic, "far"),
            isOf(FilterField.Epic, FILTER_NONE), isOf(FilterField.Label, "legacy"), isOf(FilterField.Label, FILTER_NONE),
            isOf(FilterField.Due, "overdue"), isOf(FilterField.Due, "next_7_days"), isOf(FilterField.Due, FILTER_NONE),
            isOf(FilterField.Complexity, FILTER_NONE),
        )) {
            assertEquals(filter.toString(), nothing, starts(filter))
        }
        assertEquals("an agent the project does not let in", nothing, starts(isOf(FilterField.Assignee, "other"), project = "closed"))
        assertEquals("bot", starts(isOf(FilterField.Assignee, "bot"), project = "closed").assignee)
    }

    // The menu, links and what is gone.

    @Test
    fun `a view moves only where there is somewhere to go`() {
        fun moves(at: Int, of: Int) = viewMenu(at, of).filter { it == ViewMenuAction.MoveLeft || it == ViewMenuAction.MoveRight }
        assertEquals(emptyList<ViewMenuAction>(), moves(0, 1))
        assertEquals(listOf(ViewMenuAction.MoveRight), moves(0, 2))
        assertEquals(listOf(ViewMenuAction.MoveLeft, ViewMenuAction.MoveRight), moves(1, 3))
        assertEquals(ViewMenuAction.Delete, viewMenu(1, 3).last())
    }

    @Test
    fun `the link of a view is its web address`() {
        assertEquals("https://zk.test/acme/project/p/view/v1", viewLink("https://zk.test/", "acme", bugs))
    }

    @Test
    fun `an unknown view waits until the app has caught up, then it was deleted`() {
        assertEquals(PageOf.Waiting, pageOf(Replica(), "p", "v1", caughtUp = false))
        assertEquals(PageOf.ProjectGone, pageOf(Replica(), "p", "v1", caughtUp = true))
        assertEquals(PageOf.Waiting, pageOf(replica, "p", "v9", caughtUp = false))
        assertEquals(PageOf.ViewGone, pageOf(replica, "p", "v9", caughtUp = true))
        assertEquals("a view of another project", PageOf.ViewGone, pageOf(replica, "closed", "v1", caughtUp = true))
        assertEquals(PageOf.Shown(bugs), pageOf(replica, "p", "v1", caughtUp = false))
        assertEquals(PageOf.Shown(null), pageOf(replica, "p", null, caughtUp = false))
    }

    @Test
    fun `an epic's address waits for the app to catch up before it says not found`() {
        assertEquals(EpicAt.Waiting, epicAt(replica, "p", "nope", caughtUp = false))
        assertEquals(EpicAt.NotFound, epicAt(replica, "p", "nope", caughtUp = true))
        assertEquals(EpicAt.NotFound, epicAt(replica, "p", "far", caughtUp = true))
        assertEquals("an archived one opens too", EpicAt.Found, epicAt(replica, "p", "old", caughtUp = false))
    }

    @Test
    fun `an unknown layout from a newer server shows as a list`() {
        assertEquals(ProjectLayout.List, layoutOf(ViewDisplay(layout = "timeline")))
        assertEquals(ProjectLayout.Daily, layoutOf(ViewDisplay(layout = "daily")))
    }
}
