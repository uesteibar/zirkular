package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.Claim
import com.uesteibar.zirkular.replica.Due
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR
private const val NOW = 10 * DAY

private val NAMES = ChangeNames(
    member = { "Member $it" },
    epic = { if (it == "e1") "Onboarding" else null },
    request = { if (it == "r1") "Ship it?" else null },
    due = { "due:${it.day}" },
)

class IssueTextTest {
    @Test
    fun agesAreCompactAndRoundDownExceptMinutes() {
        assertEquals("now", rel(NOW - 59_000, NOW))
        assertEquals("5m", rel(NOW - 5 * MINUTE, NOW))
        assertEquals("3h", rel(NOW - 3 * HOUR - 50 * MINUTE, NOW))
        assertEquals("2d", rel(NOW - 2 * DAY, NOW))
        assertEquals("1w", rel(NOW - 7 * DAY, NOW))
        assertEquals("now", rel(NOW + HOUR, NOW))
        assertEquals("just now", relLong(NOW, NOW))
        assertEquals("12m ago", relLong(NOW - 12 * MINUTE, NOW))
    }

    @Test
    fun aClaimPastItsExpiryIsStale() {
        val claim = Claim("a1", "s1", label = "PM chat", expiresAt = NOW, renewedAt = NOW - 12 * MINUTE)
        assertTrue(isStale(claim, NOW))
        assertFalse(isStale(claim.copy(expiresAt = NOW + 1), NOW))
    }

    @Test
    fun pullRequestsAreLabelledByTheirHost() {
        assertEquals("o/r #12", describePullRequest("https://github.com/o/r/pull/12").label)
        assertEquals("gitlab.com · proj !7", describePullRequest("https://gitlab.com/group/sub/proj/-/merge_requests/7").label)
        assertEquals("git.example.org · r !3", describePullRequest("https://git.example.org/o/r/pulls/3").label)
        assertEquals("example.com/x/y", describePullRequest("https://example.com/x/y").label)
    }

    @Test
    fun aChangeReadsAsTheWebWordsIt() {
        fun say(change: Change, actor: String = "u1") = changeSentence(change, actor, NAMES)
        assertEquals("created the issue", say(Change.Created))
        assertEquals("assigned it to themself", say(Change.Assign("u1")))
        assertEquals("assigned it to Member u2", say(Change.Assign("u2")))
        assertEquals("removed the assignee", say(Change.Assign(null)))
        assertEquals("moved it from Todo to In progress", say(Change.Status("todo", "in_progress")))
        assertEquals("set the epic to Onboarding", say(Change.Epic("e1")))
        assertEquals("removed the epic", say(Change.Epic(null)))
        assertEquals("set the due date to due:2026-12-20", say(Change.DueDate(null, Due("2026-12-20"))))
        assertEquals("changed the due date from due:2026-12-01 to due:2026-12-20", say(Change.DueDate(Due("2026-12-01"), Due("2026-12-20"))))
        assertEquals("removed the due date", say(Change.DueDate(Due("2026-12-01"), null)))
        assertEquals("set complexity to Mid", say(Change.Complexity(null, "mid")))
        assertEquals("removed complexity", say(Change.Complexity("deep", null)))
        assertEquals("added the label Bug", say(Change.Label("Bug", removed = false)))
        assertEquals("linked PR o/r #1", say(Change.Pr("https://github.com/o/r/pull/1", removed = false)))
        assertEquals("renamed it from “Old”", say(Change.Title("Old")))
        assertEquals("claimed this ·${NBSP}PM chat", say(Change.Claimed("s", "PM chat")))
        assertEquals("attached shot.png", say(Change.File("f1", "shot.png", FileHow.Added)))
        assertEquals("took back the answer to “Ship it?”", say(Change.Reopened("r1")))
        assertEquals("took back the answer", say(Change.Reopened("r9")))
    }

    @Test
    fun aDateAndWhatFollowsADotStayOnOneLine() {
        val dated = ChangeNames(member = { it }, epic = { null }, request = { null }, due = { "Apr 2, 2031" })
        assertEquals("set the due date to Apr${NBSP}2,${NBSP}2031", changeSentence(Change.DueDate(null, Due("2031-04-02")), "u1", dated))
        assertEquals(
            "changed the due date from Apr${NBSP}2,${NBSP}2031 to Apr${NBSP}2,${NBSP}2031",
            changeSentence(Change.DueDate(Due("2031-04-02"), Due("2031-04-02")), "u1", dated),
        )
        assertEquals(
            "linked PR gitlab.com ·${NBSP}proj !7",
            changeSentence(Change.Pr("https://gitlab.com/group/sub/proj/-/merge_requests/7", removed = false), "u1", dated),
        )
    }

    @Test
    fun aLinkIsWordedFromTheSideItWasWrittenOn() {
        fun say(kind: String, removed: Boolean, incoming: Boolean) =
            changeSentence(Change.Link(kind, "ZIR-2", removed, incoming), "u1", NAMES)
        assertEquals("marked it as blocking ZIR-2", say("blocks", removed = false, incoming = false))
        assertEquals("marked it as blocked by ZIR-2", say("blocks", removed = false, incoming = true))
        assertEquals("marked ZIR-2 as a duplicate of this", say("duplicate_of", removed = false, incoming = true))
        assertEquals("removed the duplicate mark from ZIR-2", say("duplicate_of", removed = true, incoming = true))
        assertEquals("made it a sub-issue of ZIR-2", say("parent", removed = false, incoming = false))
        assertEquals("added sub-issue ZIR-2", say("parent", removed = false, incoming = true))
    }

    @Test
    fun theNewValueOfAChangeStandsOutAndWhatCanBeOpenedIsMarked() {
        fun parts(change: Change, actor: String = "u1") = changeParts(change, actor, NAMES)
        assertEquals(
            listOf(Part.Quiet("moved it from "), Part.Status("todo", isNew = false), Part.Quiet(" to "), Part.Status("in_progress", isNew = true)),
            parts(Change.Status("todo", "in_progress")),
        )
        assertEquals(listOf(Part.Quiet("assigned it to "), Part.Person("u2", "Member u2")), parts(Change.Assign("u2")))
        assertEquals(listOf(Part.Quiet("set the epic to "), Part.Value("Onboarding")), parts(Change.Epic("e1")))
        assertEquals(
            listOf(Part.Quiet("changed the due date from due:2026-12-01 to "), Part.Value("due:2026-12-20")),
            parts(Change.DueDate(Due("2026-12-01"), Due("2026-12-20"))),
        )
        assertEquals(listOf(Part.Quiet("changed complexity from Mid to "), Part.Value("Deep")), parts(Change.Complexity("mid", "deep")))
        assertEquals(listOf(Part.Quiet("removed the label "), Part.Label("Bug")), parts(Change.Label("Bug", removed = true)))
        assertEquals(
            listOf(Part.Quiet("linked PR "), Part.Url("https://github.com/o/r/pull/1", "o/r #1")),
            parts(Change.Pr("https://github.com/o/r/pull/1", removed = false)),
        )
        assertEquals(listOf(Part.Quiet("edited the "), Part.Edit("description")), parts(Change.Description("a", "b")))
        // The old key leads nowhere now, so it is a value and not an issue to open.
        assertEquals(listOf(Part.Quiet("moved this from "), Part.Value("WEB-2")), parts(Change.Moved("WEB-2")))
        assertEquals(listOf(Part.Quiet("undid the move")), parts(Change.MoveUndone))
        assertEquals(
            listOf(Part.Quiet("marked "), Part.Issue("ZIR-2"), Part.Quiet(" as a duplicate of this")),
            parts(Change.Link("duplicate_of", "ZIR-2", removed = false, incoming = true)),
        )
    }

    @Test
    fun aMentionNamesTheIssueItIsInByItsTitleWhenThatIsKnown() {
        fun say(title: String?) = mentionParts("ZIR-2", title).joinToString("") { it.text }
        assertEquals("mentioned this in ZIR-2 Search by label", say("Search by label"))
        assertEquals("mentioned this in ZIR-2", say(null))
    }

    @Test
    fun `a line starts with who did it, except for a recurring copy, which nobody made`() {
        assertEquals(Part.Actor("u1", NAMES.member("u1")), lineParts(Change.Created, "u1", NAMES).first())
        assertEquals(Part.Person("u1", NAMES.member("u1")), lineParts(Change.Paused, "u1", NAMES).first())
        assertEquals(listOf<Part>(Part.Quiet("Created by a recurrence")), lineParts(Change.CreatedByRecurrence, "u1", NAMES))
    }

}
