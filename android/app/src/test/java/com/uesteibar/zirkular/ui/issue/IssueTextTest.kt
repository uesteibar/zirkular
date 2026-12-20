package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.Claim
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
    due = { "due:$it" },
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
    fun aClaimPastItsExpiryIsStaleAndTheSummaryNamesWhoWhichChatAndHowFresh() {
        val claim = Claim("a1", "s1", label = "PM chat", expiresAt = NOW, renewedAt = NOW - 12 * MINUTE)
        assertTrue(isStale(claim, NOW))
        assertFalse(isStale(claim.copy(expiresAt = NOW + 1), NOW))
        assertEquals("Tenex · PM chat · renewed 12m ago", claimSummary(claim, "Tenex", NOW))
        assertEquals("someone · renewed 12m ago", claimSummary(claim.copy(label = null), null, NOW))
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
        assertEquals("set the due date to due:2026-12-20", say(Change.Due(null, "2026-12-20")))
        assertEquals("changed the due date from due:2026-12-01 to due:2026-12-20", say(Change.Due("2026-12-01", "2026-12-20")))
        assertEquals("removed the due date", say(Change.Due("2026-12-01", null)))
        assertEquals("set complexity to Mid", say(Change.Complexity(null, "mid")))
        assertEquals("removed complexity", say(Change.Complexity("deep", null)))
        assertEquals("added the label Bug", say(Change.Label("Bug", removed = false)))
        assertEquals("linked PR o/r #1", say(Change.Pr("https://github.com/o/r/pull/1", removed = false)))
        assertEquals("renamed it from “Old”", say(Change.Title("Old")))
        assertEquals("claimed this · PM chat", say(Change.Claimed("s", "PM chat")))
        assertEquals("attached shot.png", say(Change.File("f1", "shot.png", FileHow.Added)))
        assertEquals("took back the answer to “Ship it?”", say(Change.Reopened("r1")))
        assertEquals("took back the answer", say(Change.Reopened("r9")))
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
}
