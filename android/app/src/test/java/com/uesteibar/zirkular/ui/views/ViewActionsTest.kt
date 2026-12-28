package com.uesteibar.zirkular.ui.views

import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.replica.WriteHarness
import com.uesteibar.zirkular.replica.logged
import com.uesteibar.zirkular.replica.projectViews
import com.uesteibar.zirkular.ui.components.ZkToastState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val BUGS =
    """{"id":"v1","project_id":"p1","name":"Bugs","filters":[],"display":{"layout":"list","group":"none","daily_group":"status","done":false,"canceled":false,"sub_issues":true},"rank":"V","maker_id":"m_ada","created_at":5}"""

@OptIn(ExperimentalCoroutinesApi::class)
class ViewActionsTest {
    private class Page(scope: TestScope) {
        val h = WriteHarness(scope, listOf(logged(1, Kind.VIEW_CREATED, null, BUGS)))
        val toasts = ZkToastState(scope.backgroundScope) { 0 }
        val changes = ViewChanges()
        val actions = ViewActions(h.store, h.writes, toasts, scope.backgroundScope, changes)
        val view get() = h.view.views.getValue("v1")
        val said get() = toasts.toasts.map { it.message }
    }

    private val answer = """{"view":${BUGS.replace("\"list\"", "\"board\"")},"events":[]}"""

    @Test
    fun `Save shows as saved at once and says for whom`() = runTest {
        val page = Page(this)
        page.changes.show(page.view) { it.copy(layout = "board") }
        page.actions.save(page.view)
        runCurrent()
        assertFalse(page.changes.isChanged(page.view))
        assertEquals("board", page.view.display.layout)
        page.h.http.sent.single().answer(answer)
        runCurrent()
        assertEquals(1, page.said.size)
        assertTrue(page.said.single(), page.said.single().startsWith("View saved for everyone in "))
    }

    @Test
    fun `a refused save brings the change back and says why`() = runTest {
        val page = Page(this)
        page.changes.show(page.view) { it.copy(layout = "board") }
        page.actions.save(page.view)
        runCurrent()
        page.h.http.sent.single().refuse(400, "invalid", "No such label")
        runCurrent()
        assertEquals("list", page.view.display.layout)
        assertEquals("board", page.changes.shown(page.view).display.layout)
        assertEquals(listOf("No such label"), page.said)
    }

    @Test
    fun `a change that came back stays while the page follows the views, also when saved and refused were never drawn`() = runTest {
        val page = Page(this)
        page.changes.show(page.view) { it.copy(layout = "board") }
        page.actions.save(page.view)
        runCurrent()
        val follow = backgroundScope.launch { page.changes.follow(page.h.store.state.map { it.view.views }) }
        page.h.http.sent.single().refuse(400, "invalid", "No such label")
        runCurrent()
        assertEquals("board", page.changes.shown(page.view).display.layout)

        page.changes.reset("v1")
        page.changes.filter(page.view) { listOf(ViewFilter("due", "is", listOf("today"))) }
        page.actions.save(page.view)
        runCurrent()
        page.h.http.sent[1].answer(answer)
        runCurrent()
        assertFalse(page.changes.isChanged(page.view))
        follow.cancel()
    }

    @Test
    fun `the form saves the name with the change that was open, and leaves once the server has it`() = runTest {
        val page = Page(this)
        page.changes.filter(page.view) { listOf(ViewFilter("due", "is", listOf("today"))) }
        val steps = mutableListOf<String>()
        page.actions.saveForm(page.view, ViewForm.edit(page.view, page.changes.of(page.view)).named("Now"), { steps += "saved" }, { steps += it })
        runCurrent()
        assertEquals("""{"name":"Now","filters":[{"field":"due","op":"is","values":["today"]}]}""", page.h.http.sent.single().body)
        assertEquals(emptyList<String>(), steps)
        page.h.http.sent.single().answer(answer)
        runCurrent()
        assertEquals(listOf("saved"), steps)
        assertTrue(page.said.single(), page.said.single().startsWith("View saved for everyone in "))
    }

    @Test
    fun `a form that is refused is told why, and the change it opened with stays`() = runTest {
        val page = Page(this)
        page.changes.show(page.view) { it.copy(layout = "board") }
        val steps = mutableListOf<String>()
        page.actions.saveForm(page.view, ViewForm.edit(page.view, page.changes.of(page.view)).named("Now"), { steps += "saved" }, { steps += it })
        runCurrent()
        page.changes.settle(page.h.view.views)
        page.h.http.sent.single().refuse(400, "invalid", "No such label")
        runCurrent()
        assertEquals(listOf("No such label"), steps)
        assertEquals("Bugs", page.view.name)
        assertEquals("board", page.changes.shown(page.view).display.layout)
        assertEquals(emptyList<String>(), page.said)
    }

    @Test
    fun `a form with nothing touched sends nothing and leaves`() = runTest {
        val page = Page(this)
        val steps = mutableListOf<String>()
        page.actions.saveForm(page.view, ViewForm.edit(page.view, ViewChange()), { steps += "saved" }, { steps += it })
        runCurrent()
        assertTrue(page.h.http.sent.isEmpty())
        assertEquals(listOf("saved"), steps)
    }

    @Test
    fun `Delete offers an Undo that restores the view and opens it again`() = runTest {
        val page = Page(this)
        val steps = mutableListOf<String>()
        page.actions.delete(page.view, onLeave = { steps += "left" }, onBack = { steps += "opened ${it.id}" })
        runCurrent()
        assertEquals(emptyList<String>(), projectViews(page.h.view, "p1").map { it.id })
        assertEquals(listOf("View deleted. Its issues stay"), page.said)
        page.h.http.sent.single().answer("", code = 204)
        runCurrent()

        page.toasts.press(page.toasts.toasts.single().id)
        runCurrent()
        assertEquals("POST", page.h.http.sent[1].method)
        assertEquals(listOf("v1"), projectViews(page.h.view, "p1").map { it.id })
        assertEquals(listOf("left", "opened v1"), steps)
    }

    @Test
    fun `a refused delete takes its Undo away`() = runTest {
        val page = Page(this)
        page.actions.delete(page.view, onLeave = {}, onBack = {})
        runCurrent()
        page.h.http.sent.single().refuse(403, "forbidden", "Not yours")
        runCurrent()
        assertEquals(listOf("v1"), projectViews(page.h.view, "p1").map { it.id })
        assertTrue("Not yours" in page.said)
        assertTrue(page.toasts.toasts.none { it.actionLabel != null && it.phase == com.uesteibar.zirkular.ui.components.ZkToastPhase.Shown })
    }
}
