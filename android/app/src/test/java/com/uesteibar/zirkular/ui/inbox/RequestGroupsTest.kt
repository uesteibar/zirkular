package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import com.uesteibar.zirkular.replica.Withdrawal
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of `web/src/views/requestGroups.test.ts` plus bundle/group model tests. */
class RequestGroupsTest {
    private val me = "me"
    private val defaultBlocks: JsonArray = Json.parseToJsonElement("""[{"type":"free_text","id":"free_text"}]""").jsonArray

    private fun req(
        id: String,
        issue: String,
        from: String = "tenex",
        to: String = me,
        state: String = AgentRequest.PENDING,
        createdAt: Long = 1L,
        blocks: JsonArray = defaultBlocks,
        answer: Answer? = null,
        withdrawal: Withdrawal? = null,
        app: JsonObject? = null,
    ) = AgentRequest(
        id = id,
        issueKey = issue,
        from = from,
        to = to,
        title = id,
        app = app,
        blocks = blocks,
        state = state,
        answer = answer,
        withdrawal = withdrawal,
        createdAt = createdAt,
    )

    private fun answered(id: String, issue: String, created: Long, at: Long) = req(
        id = id,
        issue = issue,
        state = AgentRequest.ANSWERED,
        createdAt = created,
        answer = Answer(words = "Yes", at = at, by = me),
    )

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    @Test
    fun askedSaysWhoTheRequestWasAddressedTo() {
        val names = mapOf("colleague" to "Fern")
        fun who(to: String) = askedWho(req("a", "ZIR-1", to = to), me) { names[it] }
        assertEquals("you", who(me))
        assertEquals("Fern", who("colleague"))
        assertEquals("someone else", who("gone"))
    }

    @Test
    fun keepsOnePendingRequestAsPlainRow() {
        val (pending, _) = groupInbox(listOf(req("a", "ZIR-1")), me)
        assertEquals(1, pending.size)
        assertTrue(pending[0] is InboxEntry.One)
        assertEquals("a", pending[0].id)
    }

    @Test
    fun groupsTwoOrMorePendingRequestsOnOneIssueInOrderAsked() {
        val (pending, _) = groupInbox(
            listOf(req("b", "ZIR-1", createdAt = 2), req("a", "ZIR-1", createdAt = 1)),
            me,
        )
        assertEquals(1, pending.size)
        val group = pending[0] as InboxEntry.Group
        assertEquals(groupId("ZIR-1"), group.id)
        assertEquals("ZIR-1", group.issueKey)
        assertEquals(listOf("a", "b"), group.requests.map { it.id })
    }

    @Test
    fun ignoresRequestsForOtherPeopleAndGroupsPerIssue() {
        val (pending, _) = groupInbox(
            listOf(
                req("a", "ZIR-1"),
                req("b", "ZIR-1", to = "someone"),
                req("c", "ZIR-2"),
                req("d", "ZIR-2"),
            ),
            me,
        )
        assertEquals(listOf("a", groupId("ZIR-2")), pending.map { it.id })
    }

    @Test
    fun keepsGroupTogetherAsMembersAreAnsweredDownToOnePending() {
        val rs = listOf(answered("a", "ZIR-1", 1, 10), req("b", "ZIR-1", createdAt = 2))
        val (pending, done) = groupInbox(rs, me)
        assertEquals(1, pending.size)
        val group = pending[0] as InboxEntry.Group
        assertEquals(listOf("a", "b"), group.requests.map { it.id })
        assertTrue(done.isEmpty())
    }

    @Test
    fun leavesOutRequestsAnsweredBeforeOldestPendingWasAsked() {
        val rs = listOf(
            answered("old", "ZIR-1", 1, 3),
            answered("a", "ZIR-1", 4, 10),
            req("b", "ZIR-1", createdAt = 5),
            req("c", "ZIR-1", createdAt = 6),
        )
        val (pending, done) = groupInbox(rs, me)
        assertEquals(listOf("a", "b", "c"), (pending[0] as InboxEntry.Group).requests.map { it.id })
        assertEquals(listOf("old"), done.map { it.id })
    }

    @Test
    fun leavesOutOlderAnswerThatOnlyOverlappedAnotherAnsweredMember() {
        val rs = listOf(
            answered("y", "ZIR-1", 1, 6),
            answered("x", "ZIR-1", 5, 12),
            req("p", "ZIR-1", createdAt = 8),
            req("q", "ZIR-1", createdAt = 9),
        )
        val (pending, done) = groupInbox(rs, me)
        assertEquals(listOf("x", "p", "q"), (pending[0] as InboxEntry.Group).requests.map { it.id })
        assertEquals(listOf("y"), done.map { it.id })
    }

    @Test
    fun movesGroupToAnsweredOnceEveryMemberIsAnswered() {
        val rs = listOf(
            answered("a", "ZIR-1", 1, 10),
            answered("b", "ZIR-1", 2, 12),
            answered("z", "ZIR-3", 1, 5),
        )
        val (pending, done) = groupInbox(rs, me)
        assertTrue(pending.isEmpty())
        assertEquals(listOf(groupId("ZIR-1"), "z"), done.map { it.id })
        assertEquals(listOf("a", "b"), (done[0] as InboxEntry.Group).requests.map { it.id })
    }

    @Test
    fun keepsSequentialAnsweredRequestsSeparate() {
        val (_, done) = groupInbox(
            listOf(answered("a", "ZIR-1", 1, 10), answered("b", "ZIR-1", 11, 12)),
            me,
        )
        assertEquals(listOf("b", "a"), done.map { it.id })
    }

    /** Shared with the web's `requestGroups.test.ts`: both apps order the pending rows by the same cases. */
    @Test
    fun `pending rows keep the order of the shared cases`() {
        val cases = Json.parseToJsonElement(File("../parity/inbox-order.json").readText()).jsonObject.getValue("cases").jsonArray
        for (case in cases.map { it.jsonObject }) {
            val rs = case.getValue("requests").jsonArray.map { it.jsonObject }.map { r ->
                req(r.text("id"), r.text("issue_key"), createdAt = r.getValue("created_at").jsonPrimitive.content.toLong())
            }
            val (pending, _) = groupInbox(rs, me)
            val expected = case.getValue("order").jsonArray.map { it.jsonPrimitive.content }
            assertEquals(case.text("name"), expected, pending.map { it.id })
        }
    }

    @Test
    fun ordersPendingNewestAskFirstAndAnsweredNewestFirst() {
        val rs = listOf(
            req("newer", "ZIR-2", createdAt = 200),
            req("older", "ZIR-1", createdAt = 100),
            answered("doneOld", "ZIR-3", 10, 50),
            answered("doneNew", "ZIR-4", 20, 90),
        )
        val (pending, done) = groupInbox(rs, me)
        assertEquals(listOf("newer", "older"), pending.map { it.id })
        assertEquals(listOf("doneNew", "doneOld"), done.map { it.id })
    }

    @Test
    fun splitAnsweredSeparatesRecentFromOlder() {
        val now = 10L * 24 * 60 * 60 * 1000
        val hour = 60L * 60 * 1000
        val rs = listOf(
            answered("new", "ZIR-1", 1, now - hour),
            answered("edge", "ZIR-2", 1, now - 24 * hour),
            answered("old", "ZIR-3", 1, now - 25 * hour),
            answered("a", "ZIR-4", 1, now - 30 * hour),
            answered("b", "ZIR-4", 2, now - 2 * hour),
        )
        val (_, done) = groupInbox(rs, me)
        val (recent, older) = splitAnswered(done, now)
        assertEquals(listOf("new", groupId("ZIR-4")), recent.map { it.id })
        assertEquals(listOf("edge", "old"), older.map { it.id })
    }

    @Test
    fun olderGroupsGetDistinctIdAndRoundTripIssueKey() {
        val rs = listOf(
            answered("a", "ZIR-1", 1, 4),
            answered("b", "ZIR-1", 2, 5),
            req("c", "ZIR-1", createdAt = 8),
            req("d", "ZIR-1", createdAt = 9),
        )
        val (pending, done) = groupInbox(rs, me)
        assertEquals(listOf(groupId("ZIR-1")), pending.map { it.id })
        assertEquals(listOf(groupId("ZIR-1", "a")), done.map { it.id })
        assertEquals("ZIR-1", groupIssueKey(done[0].id))
        assertEquals("ZIR-15", groupIssueKey(groupId("ZIR-15")))
        assertNull(groupIssueKey("some-request-id"))
    }

    @Test
    fun withdrawnRequestsExcludedFromInboxAndBundlesButOpenableByDirectLink() {
        val withdrawn = req(
            "w", "ZIR-1",
            state = AgentRequest.WITHDRAWN,
            createdAt = 1,
            withdrawal = Withdrawal(reason = "No longer needed", at = 5, by = "tenex"),
        )
        val p = req("p", "ZIR-1", createdAt = 2)
        val q = req("q", "ZIR-1", createdAt = 3)
        val (pending1, done1) = groupInbox(listOf(withdrawn, p), me)
        assertEquals(listOf("p"), pending1.map { it.id })
        assertTrue(done1.isEmpty())

        val all = listOf(withdrawn, p, q)
        val (pending, done) = groupInbox(all, me)
        val byId = all.associateBy { it.id }
        assertEquals(InboxEntry.One("w", withdrawn), entryFor("w", pending + done, byId, me))
        assertEquals(pending[0], entryFor("q", pending + done, byId, me))
        assertNull(entryFor("w", emptyList(), mapOf("w" to withdrawn.copy(to = "other")), me))
        assertNull(entryFor("nope", emptyList(), byId, me))
    }

    @Test
    fun bundlesOfMatchesWebRules() {
        val rs = listOf(req("b", "ZIR-1", createdAt = 2), req("a", "ZIR-1", createdAt = 1), answered("old", "ZIR-1", 0, 0))
        assertEquals(listOf(listOf("a", "b")), bundlesOf(rs).map { b -> b.map { it.id } })
        assertTrue(bundlesOf(listOf(req("a", "ZIR-1"))).isEmpty())
        assertTrue(bundlesOf(listOf(req("a", "ZIR-1"), req("b", "ZIR-1", to = "ane"))).isEmpty())
        assertEquals(
            listOf(listOf("a", "b")),
            bundlesOf(listOf(req("a", "ZIR-1"), req("b", "ZIR-1", from = "forge", createdAt = 2))).map { b -> b.map { it.id } },
        )
        val w = req("w", "ZIR-1", state = AgentRequest.WITHDRAWN, createdAt = 2)
        assertTrue(bundlesOf(listOf(req("a", "ZIR-1"), w)).isEmpty())
        assertEquals(
            listOf(listOf("a", "b")),
            bundlesOf(listOf(req("a", "ZIR-1"), w, req("b", "ZIR-1", createdAt = 3))).map { b -> b.map { it.id } },
        )
        val twoBundles = listOf(
            answered("a", "ZIR-1", 1, 4),
            answered("b", "ZIR-1", 2, 5),
            answered("c", "ZIR-1", 10, 12),
            answered("d", "ZIR-1", 11, 13),
        )
        assertEquals(listOf(listOf("a", "b"), listOf("c", "d")), bundlesOf(twoBundles).map { b -> b.map { it.id } })
    }

    @Test
    fun pendingRequestsAreWhatEveryNumberOfPendingDecisionsCounts() {
        val rs = listOf(
            req("a", "ZIR-1"), req("b", "ZIR-1"), answered("old", "ZIR-1", 1, 2),
            req("c", "ZIR-2"), req("d", "ZIR-2", to = "ane"),
        )
        val waiting = pendingRequests(rs, me)
        val projectOf = { r: AgentRequest -> if (r.issueKey == "ZIR-1") "one" else "two" }
        assertEquals(3, pendingRequestCount(rs, me))
        assertEquals(listOf(OfferedProject("one", 2), OfferedProject("two", 1)), offeredProjects(listOf("one", "two"), waiting, projectOf))
        assertEquals(2, narrow(waiting, projectOf, setOf("two")).hidden)
    }

    @Test
    fun answerSummaryAndNoteAndAskers() {
        val choiceBlocks = Json.parseToJsonElement(
            """[{"type":"choice","id":"pick","options":[{"id":"1","label":"A"},{"id":"2","label":"Only the sidebar"}]}]""",
        ).jsonArray
        val choiceReq = req(
            "a", "ZIR-1",
            state = AgentRequest.ANSWERED,
            blocks = choiceBlocks,
            answer = Answer(
                values = Json.parseToJsonElement("""{"pick":{"type":"choice","option":"2","label":"Only the sidebar"}}""").jsonObject,
                at = 1, by = me,
            ),
        )
        assertEquals("Only the sidebar", answerSummary(choiceReq))

        val approvalBlocks = Json.parseToJsonElement("""[{"type":"approval","id":"approval"}]""").jsonArray
        val approvedWithNote = req(
            "b", "ZIR-1",
            state = AgentRequest.ANSWERED,
            blocks = approvalBlocks,
            answer = Answer(
                values = Json.parseToJsonElement("""{"approval":{"type":"approval","approved":true,"note":"Go, watch logs\nlater"}}""").jsonObject,
                at = 1, by = me,
            ),
        )
        assertEquals("Approved", answerSummary(approvedWithNote))
        assertEquals("Go, watch logs", answerNote(approvedWithNote))

        val elsewhere = req(
            "c", "ZIR-1",
            state = AgentRequest.ANSWERED,
            blocks = approvalBlocks,
            answer = Answer(
                values = Json.parseToJsonElement("""{"approval":{"type":"approval","approved":true}}""").jsonObject,
                via = Answer.VIA_ELSEWHERE,
                where = "Unai said yes in chat",
                at = 1, by = "tenex",
            ),
        )
        assertEquals("Unai said yes in chat", answerNote(elsewhere))
        assertEquals(listOf("x", "y"), askers(listOf(req("a", "ZIR-1", from = "x"), req("b", "ZIR-1", from = "y"), req("c", "ZIR-1", from = "x"))))
    }

    @Test
    fun bundleNextOpenAndRecommendedPicks() {
        val loneChoiceRec = Json.parseToJsonElement(
            """[{"type":"choice","id":"c","options":[{"id":"1","label":"First"},{"id":"2","label":"Second","recommended":true}]}]""",
        ).jsonArray
        val r1 = req("r1", "ZIR-1", createdAt = 1, blocks = loneChoiceRec)
        val r2 = answered("r2", "ZIR-1", 2, 10)
        val r3 = req("r3", "ZIR-1", createdAt = 3)
        val rs = listOf(r1, r2, r3)

        assertEquals("r3", nextOpenId(rs, "r1"))
        assertEquals("r1", nextOpenId(rs, "r3"))
        assertNull(nextOpenId(listOf(r1, r2), "r1"))

        val picks = recommendedPicks(rs)
        assertEquals(1, picks.size)
        assertEquals("r1", picks[0].request.id)
        assertEquals("2", picks[0].optionId)
        assertEquals("Second", picks[0].label)
    }

    @Test
    fun waitingBannersGroupsBundlesAndSingles() {
        val rs = listOf(answered("a", "ZIR-1", 1, 5), req("b", "ZIR-1", createdAt = 2), req("c", "ZIR-1", createdAt = 3))
        val banners = waitingBanners(rs, me)
        assertEquals(1, banners.size)
        assertEquals(listOf("b", "c"), banners[0].waiting.map { it.id })
        assertEquals("b", banners[0].answer)
    }

    @Test
    fun aLinkToARequestSyncHasNotDeliveredWaitsForIt() {
        val here = listOf(req("r1", "ZIR-1"))
        for (all in listOf(emptyList(), here)) {
            assertEquals(LinkedRequest.Awaited, linkedRequest("r9", all.associateBy { it.id }, me, caughtUp = false))
            assertEquals(LinkedRequest.Missing, linkedRequest("r9", all.associateBy { it.id }, me, caughtUp = true))
        }
        val found = linkedRequest("r1", here.associateBy { it.id }, me, caughtUp = false)
        assertEquals(LinkedRequest.Found(InboxEntry.One("r1", here[0])), found)
    }
}
