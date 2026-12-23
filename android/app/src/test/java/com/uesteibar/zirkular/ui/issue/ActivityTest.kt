package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Events
import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.Mention
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ActivityTest {
    private val e = Events()
    private val newYork = ZoneId.of("America/New_York")

    private fun lines(history: List<LogEvent>, viewed: String? = null, held: Set<String> = emptySet()): List<Change> =
        activityItems(history, viewed, held, zone = newYork).mapNotNull { (it as? ActivityItem.Line)?.change }

    private fun updated(payload: String, actor: String = "u1", at: Long? = null): LogEvent =
        e.ev(Kind.ISSUE_UPDATED, payload, issueKey = "ZIR-1", actor = actor).let { if (at != null) it.copy(at = at) else it }

    @Test
    fun `one update that changes several fields tells each in its own line`() {
        val ev = updated(
            """{"status":{"from":"todo","to":"done"},"assignee":{"from":null,"to":"a1"},"labels":{"from":["x","y"],"to":["y","z"]}}""",
        )
        assertEquals(
            listOf(
                Change.Status("todo", "done"),
                Change.Assign("a1"),
                Change.Label("z", removed = false),
                Change.Label("x", removed = true),
            ),
            lines(listOf(ev)),
        )
    }

    @Test
    fun `a due time is told once, in the local day and time of the reader`() {
        val at = Instant.parse("2026-12-24T01:30:00Z").toEpochMilli() // Dec 24, 02:30 in Madrid; Dec 23, 20:30 here
        val here = Due("2026-12-23", "20:30")
        val day = Due("2026-12-24")
        fun told(payload: String) = lines(listOf(updated(payload)))
        assertEquals(
            listOf(Change.DueDate(null, here)),
            told("""{"due_date":{"from":null,"to":"2026-12-24"},"due_time":{"from":null,"to":"02:30"},"due_tz":{"from":null,"to":"Europe/Madrid"},"due_at":{"from":null,"to":$at}}"""),
        )
        assertEquals(
            listOf(Change.DueDate(here, null)),
            told("""{"due_date":{"from":"2026-12-24","to":null},"due_time":{"from":"02:30","to":null},"due_tz":{"from":"Europe/Madrid","to":null},"due_at":{"from":$at,"to":null}}"""),
        )
        assertEquals(
            "the time alone",
            listOf(Change.DueDate(here, Due("2026-12-23", "21:30"))),
            told("""{"due_time":{"from":"02:30","to":"03:30"},"due_at":{"from":$at,"to":${at + 3_600_000}}}"""),
        )
        assertEquals(
            "a time put on a day that stays, which the event does not carry",
            listOf(Change.DueDate(day, here)),
            told("""{"due_time":{"from":null,"to":"02:30"},"due_tz":{"from":null,"to":"Europe/Madrid"},"due_at":{"from":null,"to":$at}}"""),
        )
        assertEquals(
            "and taken off it",
            listOf(Change.DueDate(here, day)),
            told("""{"due_time":{"from":"02:30","to":null},"due_tz":{"from":"Europe/Madrid","to":null},"due_at":{"from":$at,"to":null}}"""),
        )
        assertEquals("a day alone", listOf(Change.DueDate(null, day)), told("""{"due_date":{"from":null,"to":"2026-12-24"}}"""))
        assertEquals(
            "the same moment written in another zone says nothing",
            emptyList<Change>(),
            told("""{"due_date":{"from":"2026-12-24","to":"2026-12-23"},"due_time":{"from":"02:30","to":"20:30"},"due_tz":{"from":"Europe/Madrid","to":"America/New_York"}}"""),
        )
    }

    @Test
    fun `a day kept in a zone this device does not know is told as the reader's day`() {
        val at = Instant.parse("2026-12-24T01:30:00Z").toEpochMilli()
        assertEquals(
            listOf(Change.DueDate(Due("2026-12-23"), Due("2026-12-23", "20:30"))),
            lines(listOf(updated("""{"due_time":{"from":null,"to":"02:30"},"due_tz":{"from":null,"to":"Mars/Olympus"},"due_at":{"from":null,"to":$at}}"""))),
        )
    }

    @Test
    fun `saves of one text field by one member within ten minutes read as one edit`() {
        val a = updated("""{"description":{"from":"a","to":"b"}}""", at = 1_000)
        val b = updated("""{"description":{"from":"b","to":"c"}}""", at = 1_000 + 9 * 60_000)
        val c = updated("""{"description":{"from":"c","to":"d"}}""", at = 1_000 + 25 * 60_000)
        assertEquals(listOf(Change.Description("a", "c"), Change.Description("c", "d")), lines(listOf(a, b, c)))
    }

    @Test
    fun `text saves by different members stay apart`() {
        val a = updated("""{"title":{"from":"a","to":"b"}}""", actor = "u1", at = 1_000)
        val b = updated("""{"title":{"from":"b","to":"c"}}""", actor = "u2", at = 2_000)
        assertEquals(listOf(Change.Title("a"), Change.Title("b")), lines(listOf(a, b)))
    }

    @Test
    fun `a renewal of a claim by the same session is not news, a new session, a release and a reclaim are`() {
        val first = e.ev(Kind.ISSUE_CLAIMED, """{"member":"a1","session":"s1","label":"fix"}""", issueKey = "ZIR-1")
        val renewed = e.ev(Kind.ISSUE_CLAIMED, """{"member":"a1","session":"s1","label":"fix"}""", issueKey = "ZIR-1")
        val other = e.ev(Kind.ISSUE_CLAIMED, """{"member":"a1","session":"s2"}""", issueKey = "ZIR-1")
        val released = e.ev(Kind.ISSUE_RELEASED, """{"member":"a1"}""", issueKey = "ZIR-1")
        val again = e.ev(Kind.ISSUE_CLAIMED, """{"member":"a1","session":"s2"}""", issueKey = "ZIR-1")
        assertEquals(
            listOf(Change.Claimed("s1", "fix"), Change.Claimed("s2", null), Change.Released, Change.Claimed("s2", null)),
            lines(listOf(first, renewed, other, released, again)),
        )
    }

    @Test
    fun `a link written from the other issue is worded from this one`() {
        val outgoing = e.ev(Kind.ISSUE_LINKED, """{"kind":"blocks","from":"ZIR-1","to":"ZIR-2"}""", issueKey = "ZIR-1")
        val incoming = e.ev(Kind.ISSUE_LINKED, """{"kind":"blocks","from":"ZIR-3","to":"ZIR-1"}""", issueKey = "ZIR-3")
        val gone = e.ev(Kind.ISSUE_UNLINKED, """{"kind":"relates","from":"ZIR-1","to":"ZIR-2"}""", issueKey = "ZIR-1")
        assertEquals(
            listOf(
                Change.Link("blocks", "ZIR-2", removed = false, incoming = false),
                Change.Link("blocks", "ZIR-3", removed = false, incoming = true),
                Change.Link("relates", "ZIR-2", removed = true, incoming = false),
            ),
            lines(listOf(outgoing, incoming, gone), viewed = "ZIR-1"),
        )
    }

    @Test
    fun `a file attached in a comment or held for one is not told twice, a removal always is`() {
        val inComment = e.ev(Kind.FILE_ADDED, """{"id":"f1","name":"a.png"}""", issueKey = "ZIR-1")
        val held = e.ev(Kind.FILE_ADDED, """{"id":"f2","name":"b.png"}""", issueKey = "ZIR-1")
        val alone = e.ev(Kind.FILE_ADDED, """{"id":"f3","name":"c.png"}""", issueKey = "ZIR-1")
        val removed = e.ev(Kind.FILE_REMOVED, """{"id":"f1","name":"a.png"}""", issueKey = "ZIR-1")
        val comment = e.ev(Kind.COMMENT_CREATED, """{"id":"c1","body":"x","attachments":["f1"]}""", issueKey = "ZIR-1")
        assertEquals(
            listOf(Change.File("f3", "c.png", FileHow.Added), Change.File("f1", "a.png", FileHow.Removed)),
            lines(listOf(inComment, held, alone, removed, comment), held = setOf("f2")),
        )
    }

    @Test
    fun `a moved issue says where it came from, and the Undo of a move does not read as a delete taken back`() {
        val moved = e.ev(Kind.ISSUE_MOVED, """{"from":"WEB-2","root":"WEB-2"}""", issueKey = "ZIR-1")
        assertEquals(listOf(Change.Moved("WEB-2")), lines(listOf(moved)))

        val movedAway = e.ev(Kind.ISSUE_DELETED, """{"key":"ZIR-1","moved":true}""", issueKey = "ZIR-1")
        val back = e.ev(Kind.ISSUE_RESTORED, "{}", issueKey = "ZIR-1")
        assertEquals(listOf(Change.MoveUndone), lines(listOf(movedAway, back)))

        val deleted = e.ev(Kind.ISSUE_DELETED, """{"key":"ZIR-1"}""", issueKey = "ZIR-1")
        val restored = e.ev(Kind.ISSUE_RESTORED, "{}", issueKey = "ZIR-1")
        assertEquals(listOf(Change.MoveUndone, Change.Restored), lines(listOf(movedAway, back, deleted, restored)))
    }

    @Test
    fun `the creation of a recurring copy is told apart, as nobody made it by hand`() {
        val byHand = e.ev(Kind.ISSUE_CREATED, "{}", issueKey = "ZIR-1")
        val copy = e.ev(Kind.ISSUE_CREATED, """{"recurrence_id":"rc1"}""", issueKey = "ZIR-1")
        assertEquals(listOf(Change.Created, Change.CreatedByRecurrence), lines(listOf(byHand, copy)))
    }

    @Test
    fun `comments, requests, pauses and restores keep their order among the lines`() {
        val created = e.ev(Kind.ISSUE_CREATED, "{}", issueKey = "ZIR-1")
        val paused = e.ev(Kind.ISSUE_PAUSED, "{}", issueKey = "ZIR-1")
        val comment = e.ev(Kind.COMMENT_CREATED, """{"id":"c1","body":"hi"}""", issueKey = "ZIR-1")
        val request = e.ev(Kind.REQUEST_CREATED, """{"id":"r1"}""", issueKey = "ZIR-1")
        val reopened = e.ev(Kind.REQUEST_REOPENED, """{"id":"r1"}""", issueKey = "ZIR-1")
        val items = activityItems(listOf(created, paused, comment, request, reopened), null, emptySet(), zone = newYork)
        assertEquals(
            listOf(
                ActivityItem.Line(created, Change.Created),
                ActivityItem.Line(paused, Change.Paused),
                ActivityItem.Comment(comment, "c1"),
                ActivityItem.Request(request, "r1"),
                ActivityItem.Line(reopened, Change.Reopened("r1")),
            ),
            items,
        )
    }

    @Test
    fun `a mention is placed at the time it was written, and newest first reverses everything`() {
        val one = e.ev(Kind.ISSUE_CREATED, "{}", issueKey = "ZIR-1") // at 1001
        val two = e.ev(Kind.ISSUE_PAUSED, "{}", issueKey = "ZIR-1") // at 1002
        val mention = Mention(from = "ZIR-9", to = "ZIR-1", commentId = null, actor = "u1", at = 1_001)
        val oldest = timeline(activityItems(listOf(one, two), null, emptySet(), zone = newYork), listOf(mention), newestFirst = false)
        assertEquals(listOf(TimelineItem.Item(ActivityItem.Line(one, Change.Created)), TimelineItem.Mentioned(mention), TimelineItem.Item(ActivityItem.Line(two, Change.Paused))), oldest)
        val newest = timeline(activityItems(listOf(one, two), null, emptySet(), zone = newYork), listOf(mention), newestFirst = true)
        assertEquals(oldest.reversed(), newest)
    }

    // Bundles: the cases of the web's `activity.test.ts`.

    private fun asks(id: String, at: Long, to: String = "u1", state: String = AgentRequest.PENDING, answeredAt: Long? = null) = AgentRequest(
        id = id,
        issueKey = "ZIR-1",
        from = "a1",
        to = to,
        title = id,
        state = if (answeredAt == null) state else AgentRequest.ANSWERED,
        answer = answeredAt?.let { Answer(words = "Yes", at = it, by = to) },
        createdAt = at,
    )

    private fun asked(r: AgentRequest) =
        e.ev(Kind.REQUEST_CREATED, """{"id":"${r.id}"}""", issueKey = "ZIR-1", actor = r.from).copy(at = r.createdAt)

    private fun said(at: Long) =
        e.ev(Kind.COMMENT_CREATED, """{"id":"c$at","body":""}""", issueKey = "ZIR-1").copy(at = at)

    /** A bundle as the list of its requests, a request as its id, the rest as what they are. */
    private fun shape(known: List<AgentRequest>, history: List<LogEvent> = known.map(::asked)): List<Any> =
        activityItems(history, "ZIR-1", emptySet(), known.associateBy { it.id }, newYork).map {
            when (it) {
                is ActivityItem.Bundle -> it.requestIds
                is ActivityItem.Request -> it.requestId
                is ActivityItem.Comment -> "comment"
                is ActivityItem.Line -> it.change
            }
        }

    @Test
    fun `requests open together are one item, at the place of the first one asked`() {
        val rs = listOf(asks("a", 10), asks("b", 20), asks("c", 30))
        assertEquals(
            listOf("comment", listOf("a", "b", "c"), "comment"),
            shape(rs, listOf(said(5)) + rs.map(::asked) + said(40)),
        )
    }

    @Test
    fun `a request asked alone, for someone else or not known stays a request`() {
        assertEquals(listOf("a"), shape(listOf(asks("a", 10))))
        assertEquals(listOf("a", "b"), shape(listOf(asks("a", 10), asks("b", 20, to = "u2"))))
        val two = listOf(asks("a", 10), asks("b", 20))
        assertEquals(listOf("a", "b"), shape(two.take(1), two.map(::asked)))
        assertEquals(listOf("a", "b"), shape(emptyList(), two.map(::asked)))
    }

    @Test
    fun `the rows of a bundle are oldest first, whatever the order of the events`() {
        val rs = listOf(asks("a", 10), asks("b", 20))
        assertEquals(listOf(listOf("a", "b")), shape(rs, rs.reversed().map(::asked)))
    }

    @Test
    fun `a withdrawn request leaves the bundle and stays where it was asked`() {
        val withdrawn = asks("b", 20, state = AgentRequest.WITHDRAWN)
        assertEquals(listOf(listOf("a", "c"), "b"), shape(listOf(asks("a", 10), withdrawn, asks("c", 30))))
        assertEquals(listOf("a", "b"), shape(listOf(asks("a", 10), withdrawn)))
    }

    @Test
    fun `an answered bundle stays together, and a request answered before the next was asked does not join it`() {
        assertEquals(listOf(listOf("a", "b")), shape(listOf(asks("a", 10, answeredAt = 50), asks("b", 20, answeredAt = 60))))
        assertEquals(listOf("a", "b"), shape(listOf(asks("a", 10, answeredAt = 15), asks("b", 20))))
    }

    @Test
    fun `an answer taken back reshapes the bundle from the data`() {
        val before = listOf(asks("a", 10, answeredAt = 20), asks("b", 15, answeredAt = 50), asks("c", 30, answeredAt = 60))
        assertEquals(listOf(listOf("a", "b", "c")), shape(before))
        val reopened = e.ev(Kind.REQUEST_REOPENED, """{"id":"c"}""", issueKey = "ZIR-1").copy(at = 70)
        assertEquals(
            listOf("a", listOf("b", "c"), Change.Reopened("c")),
            shape(before.take(2) + asks("c", 30), before.map(::asked) + reopened),
        )
    }

    @Test
    fun `a bundle takes the time of its first request among the mentions`() {
        val rs = listOf(asks("a", 10), asks("b", 20))
        val mention = Mention(from = "ZIR-3", to = "ZIR-1", commentId = null, actor = "u1", at = 15)
        val placed = timeline(activityItems(rs.map(::asked), "ZIR-1", emptySet(), rs.associateBy { it.id }, newYork), listOf(mention), newestFirst = false)
        assertEquals(2, placed.size)
        assertEquals(listOf("a", "b"), ((placed[0] as TimelineItem.Item).item as ActivityItem.Bundle).requestIds)
        assertEquals(TimelineItem.Mentioned(mention), placed[1])
    }
}
