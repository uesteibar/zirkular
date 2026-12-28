package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ViewPatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewWritesTest {
    private fun view(id: String, name: String, rank: String) =
        """{"id":"$id","project_id":"p1","name":"$name","filters":[],"display":{"layout":"list","group":"none","daily_group":"status","done":false,"canceled":false,"sub_issues":true},"rank":"$rank","maker_id":"$ME","created_at":5}"""

    private fun TestScope.open() = WriteHarness(
        this,
        listOf(
            logged(1, Kind.VIEW_CREATED, null, view("v1", "Mine", "F")),
            logged(2, Kind.VIEW_CREATED, null, view("v2", "Bugs", "V")),
            logged(3, Kind.VIEW_CREATED, null, view("v3", "Late", "k")),
        ),
    )

    private fun answer(body: String, vararg events: LogEvent) = """{"view":$body,${answerWith(*events).drop(1)}"""
    private fun WriteHarness.names() = projectViews(view, "p1").map { it.name }
    private fun body(sent: String) = sent.substringAfter(' ').substringAfter(' ')

    @Test
    fun `a new view is there when its write is answered`() = runTest {
        val h = open()
        val filters = listOf(ViewFilter("assignee", "is", listOf("me")))
        val made = h.start { createView("p1", "New", filters, ViewDisplay(layout = "board"), "key-1") }
        assertTrue(h.sent.single(), h.sent.single().startsWith("POST /api/projects/p1/views"))
        val sent = json(body(h.sent.single()))
        assertEquals(json("""{"name":"New","filters":[{"field":"assignee","op":"is","values":["me"]}],"display":{"layout":"board","group":"none","daily_group":"status","done":false,"canceled":false,"sub_issues":true}}"""), sent)

        h.answer(0, answer(view("v9", "New", "t"), logged(4, Kind.VIEW_CREATED, null, view("v9", "New", "t"))), code = 201)
        assertEquals("v9", (made.await() as WriteResult.Ok).value.id)
        assertEquals(listOf("Mine", "Bugs", "Late", "New"), h.names())
    }

    @Test
    fun `a change shows at once, sends only what changed and is taken back when refused`() = runTest {
        val h = open()
        val patch = ViewPatch(display = ViewDisplayPatch(layout = "board"))
        val out = h.start { updateView("v1", patch) }
        assertEquals("board", h.view.views.getValue("v1").display.layout)
        assertEquals(json("""{"display":{"layout":"board"}}"""), json(body(h.sent.single())))

        h.refuse(0, 400, "invalid", "No.")
        assertEquals("No.", (out.await() as WriteResult.Refused).message)
        assertEquals("list", h.view.views.getValue("v1").display.layout)
    }

    @Test
    fun `an accepted change stays until the log has it`() = runTest {
        val h = open()
        h.start { updateView("v1", ViewPatch(name = "Ours")) }
        h.answer(0, answer(view("v1", "Ours", "F")))
        h.later(A_MINUTE)
        assertEquals("Ours", h.view.views.getValue("v1").name)
        h.receive(logged(4, Kind.VIEW_UPDATED, null, """{"id":"v1","name":{"from":"Mine","to":"Ours"}}"""))
        assertEquals("Ours", h.view.views.getValue("v1").name)
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a view moves one place at once and names its neighbor`() = runTest {
        val h = open()
        h.start { moveView("v3", -1) }
        assertEquals(listOf("Mine", "Late", "Bugs"), h.names())
        assertEquals(json("""{"before":"v2"}"""), json(body(h.sent[0])))
        h.start { moveView("v1", 1) }
        assertEquals(listOf("Late", "Mine", "Bugs"), h.names())
        assertEquals(json("""{"after":"v3"}"""), json(body(h.sent[1])))
    }

    @Test
    fun `a copy lands right after the view it copies`() = runTest {
        val h = open()
        val copied = h.start { duplicateView("v1") }
        assertEquals("Mine copy", json(body(h.sent[0])).text("name"))
        val made = view("v9", "Mine copy", "t")
        h.answer(0, answer(made, logged(4, Kind.VIEW_CREATED, null, made)), code = 201)
        assertEquals("PATCH /api/views/v9", h.sent[1].split(' ', '?').take(2).joinToString(" "))
        assertEquals(json("""{"after":"v1"}"""), json(body(h.sent[1])))
        h.answer(1, answer(view("v9", "Mine copy", "N"), logged(5, Kind.VIEW_UPDATED, null, """{"id":"v9","rank":{"from":"t","to":"N"}}""")))
        assertEquals("v9", (copied.await() as WriteResult.Ok).value.id)
        assertEquals(listOf("Mine", "Mine copy", "Bugs", "Late"), h.names())
    }

    @Test
    fun `the name of a copy is cut to what a name may hold`() = runTest {
        val long = "x".repeat(79)
        val h = WriteHarness(this, listOf(logged(1, Kind.VIEW_CREATED, null, view("v1", long, "V"))))
        h.start { duplicateView("v1") }
        assertEquals(VIEW_NAME_MAX, json(body(h.sent[0])).text("name")!!.length)
    }

    @Test
    fun `a deleted view leaves at once and its Undo is a real restore`() = runTest {
        val h = open()
        h.start { deleteView("v2") }
        assertEquals(listOf("Mine", "Late"), h.names())
        h.answer(0, "", code = 204)
        h.start { restoreView("v2") }
        assertEquals(listOf("Mine", "Bugs", "Late"), h.names())
        runCurrent()
        assertTrue(h.sent[1], h.sent[1].startsWith("POST /api/views/v2/restore"))
        h.receive(logged(4, Kind.VIEW_DELETED, null, view("v2", "Bugs", "V")))
        h.answer(1, answer(view("v2", "Bugs", "V"), logged(5, Kind.VIEW_RESTORED, null, view("v2", "Bugs", "V"))), code = 201)
        assertEquals(listOf("Mine", "Bugs", "Late"), h.names())
    }

    @Test
    fun `a project deleted here comes back with its views`() = runTest {
        val h = open()
        h.start { deleteProject("p1") }
        assertEquals(emptyList<String>(), h.names())
        h.answer(0, "", code = 204)
        h.start { restoreProject("p1") }
        assertEquals(listOf("Mine", "Bugs", "Late"), h.names())
    }
}
