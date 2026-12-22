package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.Events
import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.Mention
import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityTest {
    private val e = Events()

    private fun lines(history: List<LogEvent>, viewed: String? = null, held: Set<String> = emptySet()): List<Change> =
        activityItems(history, viewed, held).mapNotNull { (it as? ActivityItem.Line)?.change }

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
    fun `comments, requests, pauses and restores keep their order among the lines`() {
        val created = e.ev(Kind.ISSUE_CREATED, "{}", issueKey = "ZIR-1")
        val paused = e.ev(Kind.ISSUE_PAUSED, "{}", issueKey = "ZIR-1")
        val comment = e.ev(Kind.COMMENT_CREATED, """{"id":"c1","body":"hi"}""", issueKey = "ZIR-1")
        val request = e.ev(Kind.REQUEST_CREATED, """{"id":"r1"}""", issueKey = "ZIR-1")
        val reopened = e.ev(Kind.REQUEST_REOPENED, """{"id":"r1"}""", issueKey = "ZIR-1")
        val items = activityItems(listOf(created, paused, comment, request, reopened), null, emptySet())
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
        val oldest = timeline(activityItems(listOf(one, two), null, emptySet()), listOf(mention), newestFirst = false)
        assertEquals(listOf(TimelineItem.Item(ActivityItem.Line(one, Change.Created)), TimelineItem.Mentioned(mention), TimelineItem.Item(ActivityItem.Line(two, Change.Paused))), oldest)
        val newest = timeline(activityItems(listOf(one, two), null, emptySet()), listOf(mention), newestFirst = true)
        assertEquals(oldest.reversed(), newest)
    }
}
