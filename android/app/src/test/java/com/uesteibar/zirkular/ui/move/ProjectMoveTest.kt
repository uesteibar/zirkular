package com.uesteibar.zirkular.ui.move

import com.uesteibar.zirkular.api.LostAssignee
import com.uesteibar.zirkular.api.LostEpic
import com.uesteibar.zirkular.api.LostRequest
import com.uesteibar.zirkular.api.MoveLosses
import com.uesteibar.zirkular.api.MovePreview
import com.uesteibar.zirkular.api.MovedKey
import com.uesteibar.zirkular.replica.Events
import com.uesteibar.zirkular.replica.IssueLink
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.applyEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProjectMoveTest {
    private val e = Events()

    private fun member(id: String, kind: String, name: String) =
        e.ev("member.joined", """{"id":"$id","kind":"$kind","name":"$name","short":"$name","avatar":"orbit","email":null,"role":null}""")

    private val view: Replica = applyEvents(
        Replica.EMPTY,
        listOf(
            member("u1", "human", "Ana"),
            member("a1", "agent", "Scout"),
            e.ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""),
            e.ev("project.created", """{"id":"p2","key":"WEB","name":"Website"}"""),
            e.ev("project.created", """{"id":"p3","key":"ANA","name":"Personal","owner_id":"u1"}"""),
        ),
    )

    private val two = listOf(MovedKey("ZIR-31", "WEB-14", "Invite flow"), MovedKey("ZIR-32", "WEB-15", "Code entry screen"))

    private fun read(issues: List<MovedKey>, removed: MoveLosses = MoveLosses(), target: String = "p2") =
        moveFacts(view, MovePreview(issues, removed), source = "p1", target = target).map { it.text }

    @Test
    fun `the sheet names the sub-issues that go and the new keys, and says the old ones stop working`() {
        assertEquals(
            listOf(
                "2 sub-issues move with it",
                "ZIR-32 · Code entry screen",
                "ZIR-33 · Email",
                "New keys WEB-14 to WEB-16. Old keys stop working.",
            ),
            read(two + MovedKey("ZIR-33", "WEB-16", "Email")),
        )
    }

    @Test
    fun `the sheet says what each issue leaves behind`() {
        val removed = MoveLosses(
            epics = listOf(LostEpic("ZIR-31", "e1", "Launch"), LostEpic("ZIR-32", "e1", "Launch")),
            links = listOf(IssueLink("blocks", "ZIR-28", "ZIR-31"), IssueLink("relates", "ZIR-32", "ZIR-9")),
            assignees = listOf(LostAssignee("ZIR-31", "a1"), LostAssignee("ZIR-32", "a1")),
            requests = listOf(LostRequest("ZIR-32", "r1", "a1", "Which copy?")),
        )
        assertEquals(
            listOf(
                "1 sub-issue moves with it",
                "ZIR-32 · Code entry screen",
                "New keys WEB-14 and WEB-15. Old keys stop working.",
                "Leaves the epic Launch",
                "Removes blocked by ZIR-28, which stays in Zirkular",
                "Removes related to ZIR-9 from ZIR-32, which stays in Zirkular",
                "Scout cannot use Website and is removed from ZIR-31 and ZIR-32",
                "The request “Which copy?” to Scout on ZIR-32 is withdrawn",
            ),
            read(two, removed),
        )
    }

    @Test
    fun `a personal project that no agent can use is only the person's to see`() {
        assertEquals("Only you will see them.", read(two, target = "p3").last())
        assertEquals("New keys WEB-14 and WEB-15. Old keys stop working.", read(two).last())
    }

    @Test
    fun `the toast says where the issue went and how many went along`() {
        assertEquals("Moved to Website as WEB-14", movedToast("Website", "WEB-14", subIssues = 0))
        assertEquals("Moved to Website as WEB-14 · 1 sub-issue", movedToast("Website", "WEB-14", subIssues = 1))
        assertEquals("Moved to Website as WEB-14 · 3 sub-issues", movedToast("Website", "WEB-14", subIssues = 3))
    }

    @Test
    fun `a page opened before a move follows its issue, and back again with the Undo`() {
        val moved = listOf(KeyMove("ZIR-31", "WEB-14"), KeyMove("ZIR-32", "WEB-15"))
        val undone = moved + listOf(KeyMove("WEB-14", "ZIR-31"), KeyMove("WEB-15", "ZIR-32"))
        assertEquals("WEB-15", movedKey("ZIR-32", moved, since = 0))
        assertEquals("ZIR-32", movedKey("ZIR-32", undone, since = 0))
        assertEquals("ZIR-9", movedKey("ZIR-9", undone, since = 0))
        // Opened on the copy, between the move and its Undo.
        assertEquals("ZIR-31", movedKey("WEB-14", undone, since = 2))
    }

    @Test
    fun `an old key opened after the move is not redirected`() {
        val moved = listOf(KeyMove("ZIR-31", "WEB-14"))
        assertEquals("ZIR-31", movedKey("ZIR-31", moved, since = moved.size))
    }

    @Test
    fun `a page open during a move and its Undo stays on the issue, a page opened later keeps its key`() {
        val keys = KeyMoves()
        assertEquals("ZIR-31", keys.shown("entry-1", "ZIR-31"))

        keys.add(listOf(KeyMove("ZIR-31", "WEB-14")))
        assertEquals("WEB-14", keys.shown("entry-1", "ZIR-31"))
        assertEquals("ZIR-31", keys.shown("entry-2", "ZIR-31"))
        assertEquals("WEB-14", keys.shown("entry-3", "WEB-14"))

        keys.add(listOf(KeyMove("WEB-14", "ZIR-31")))
        assertEquals("ZIR-31", keys.shown("entry-1", "ZIR-31"))
        assertEquals("ZIR-31", keys.shown("entry-3", "WEB-14"))
    }

    private fun held(now: Long, vararg claims: Pair<String, String>): (String) -> String? {
        val events = listOf(e.issueCreated("ZIR-1"), e.issueCreated("ZIR-2"), e.issueCreated("ZIR-3")) +
            e.ev("issue.linked", """{"kind":"parent","from":"ZIR-3","to":"ZIR-2"}""", "ZIR-3") +
            claims.map { (key, member) -> e.ev("issue.claimed", """{"member":"$member","session":"s","expires_at":$CLAIM_END}""", key) }
        val replica = applyEvents(view, events)
        return { moveHold(replica, it, now) }
    }

    @Test
    fun `nothing holds back an issue nobody has claimed, or whose claim went stale`() {
        assertNull(held(CLAIM_END - 1)("ZIR-1"))
        assertNull(held(CLAIM_END, "ZIR-1" to "a1")("ZIR-1"))
    }

    @Test
    fun `a claim holds the issue back and names who has it`() {
        assertEquals("Scout is working on it", held(CLAIM_END - 1, "ZIR-1" to "a1")("ZIR-1"))
    }

    @Test
    fun `a claim on a sub-issue holds its parent, which would take it along`() {
        val hold = held(CLAIM_END - 1, "ZIR-3" to "a1")
        assertEquals("Scout is working on ZIR-3", hold("ZIR-2"))
        assertEquals("Scout is working on it", hold("ZIR-3"))
        assertNull(hold("ZIR-1"))
    }

    private companion object {
        const val CLAIM_END = 5_000L
    }
}
