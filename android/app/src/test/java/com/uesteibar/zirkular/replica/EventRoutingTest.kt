package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Workspace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventRoutingTest {
    private val home = Workspace(id = "w_home", slug = "home", name = "Home")
    private val work = Workspace(id = "w_work", slug = "work", name = "Work")
    private val place = Place(open = home, all = listOf(home, work), me = "m_ada", known = setOf("m_ada", "m_bea"))

    private var seq = 0L

    private fun ev(kind: String, workspace: String?, payload: String = "{}") =
        LogEvent(seq = ++seq, at = 1, actor = "m_bea", kind = kind, payload = json(payload), workspace = workspace)

    @Test
    fun `an event goes to the open workspace only when it happened there`() {
        val here = ev(Kind.LABEL_CREATED, "home", """{"name":"bug"}""")
        val there = ev(Kind.LABEL_CREATED, "work", """{"name":"ops"}""")

        val routed = route(listOf(here, there), place)

        assertEquals(listOf(here), routed.own)
        assertFalse(routed.reload)
        assertFalse(routed.accountChanged)
    }

    @Test
    fun `an event about an account belongs to every workspace, but a new account is nobody here yet`() {
        val renamed = ev(Kind.MEMBER_UPDATED, null, """{"id":"m_bea","name":{"from":"Bea","to":"Bee"}}""")
        val joined = ev(Kind.MEMBER_JOINED, null, """{"id":"m_new"}""")

        assertEquals(listOf(renamed), route(listOf(joined, renamed), place).own)
    }

    @Test
    fun `before the phone knows its workspaces every event is its own`() {
        val events = listOf(ev(Kind.LABEL_CREATED, "home"), ev(Kind.LABEL_CREATED, null), ev(Kind.MEMBER_JOINED, null))

        assertEquals(events, route(events, place.copy(open = null, all = emptyList())).own)
    }

    @Test
    fun `joining reloads the workspace only for the reader and for someone it does not know`() {
        fun added(member: String, workspace: String = "home") =
            route(listOf(ev(Kind.WORKSPACE_MEMBER_ADDED, workspace, """{"id":"w_$workspace","member":"$member","role":"member"}""")), place)

        assertTrue("the reader", added("m_ada").reload)
        assertTrue("a stranger", added("m_new").reload)
        assertFalse("someone who comes back", added("m_bea").reload)
        assertFalse("a stranger somewhere else", added("m_new", workspace = "work").reload)
    }

    @Test
    fun `a rename keeps the open workspace's events its own, before and after the new slug`() {
        val before = ev(Kind.LABEL_CREATED, "home", """{"name":"a"}""")
        val renamed = ev(Kind.WORKSPACE_UPDATED, "house", """{"id":"w_home","slug":{"from":"home","to":"house"}}""")
        val after = ev(Kind.LABEL_CREATED, "house", """{"name":"b"}""")

        val routed = route(listOf(before, renamed, after), place)

        assertEquals(listOf(before, renamed, after), routed.own)
        assertTrue(routed.accountChanged)
        assertFalse(routed.reload)
    }

    @Test
    fun `a new picture, of the open workspace or another, asks again what the member's workspaces are`() {
        for (slug in listOf("home", "work")) {
            val pictured = ev(Kind.WORKSPACE_UPDATED, slug, """{"id":"w_$slug","avatar_image":{"to":"data:image/png;base64,AAAA"}}""")

            assertTrue(slug, route(listOf(pictured), place).accountChanged)
        }
    }

    @Test
    fun `an event from a workspace the phone has not heard of asks again where the member is, and reloads`() {
        // The log is read with today's slugs, so a rename made while the phone was away shows first as a stranger.
        val routed = route(listOf(ev(Kind.LABEL_CREATED, "house", """{"name":"a"}""")), place)

        assertTrue(routed.accountChanged)
        assertTrue(routed.reload)
    }

    @Test
    fun `a workspace that is created, or that the reader is let into, is news about the account and reloads nothing`() {
        val created = ev(Kind.WORKSPACE_CREATED, "club", """{"id":"w_club","slug":"club","name":"Club"}""")
        val added = ev(Kind.WORKSPACE_MEMBER_ADDED, "club", """{"id":"w_club","member":"m_ada","role":"owner"}""")
        val project = ev(Kind.PROJECT_CREATED, "club", """{"id":"p_1","key":"ADA","name":"Personal","owner_id":"m_ada"}""")

        val routed = route(listOf(created, added, project), place)

        assertEquals(emptyList<LogEvent>(), routed.own)
        assertTrue(routed.accountChanged)
        assertFalse(routed.reload)
    }

    @Test
    fun `a project that leaves the open workspace is its own event, one that arrives reloads it`() {
        fun moved(from: String, to: String, workspace: String) =
            ev(Kind.PROJECT_TRANSFERRED, workspace, """{"id":"p_1","from":"$from","to":"$to"}""")

        val leaves = moved(from = "w_home", to = "w_work", workspace = "work")
        assertEquals(listOf(leaves), route(listOf(leaves), place).own)

        val arrives = moved(from = "w_work", to = "w_home", workspace = "home")
        assertTrue(route(listOf(arrives), place).reload)

        val elsewhere = moved(from = "w_work", to = "w_club", workspace = "work")
        assertEquals(Routed(own = emptyList(), place = place), route(listOf(elsewhere), place))
    }

    @Test
    fun `only what can change another workspace's count is a cue to read the counts again`() {
        val cues = listOf(
            ev(Kind.REQUEST_CREATED, "work"),
            ev(Kind.COMMENT_CREATED, "work"),
            ev(Kind.INBOX_MARKED, "work"),
            ev(Kind.WORKSPACE_DELETED, "work"),
            ev(Kind.WORKSPACE_MEMBER_ADDED, "home"),
            ev(Kind.PROJECT_TRANSFERRED, "home"),
            ev(Kind.ISSUE_MOVED, "work"),
        )
        for (cue in cues) assertTrue("${cue.kind} in ${cue.workspace}", isCountCue(cue, home))

        val others = listOf(ev(Kind.REQUEST_CREATED, "home"), ev(Kind.LABEL_CREATED, "work"), ev(Kind.ISSUE_RANKED, "work"))
        for (other in others) assertFalse("${other.kind} in ${other.workspace}", isCountCue(other, home))
    }
}
