package com.uesteibar.zirkular.ui.drafts

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Overlay
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.ui.inbox.BlockValue
import com.uesteibar.zirkular.ui.inbox.DecisionDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private val ADA = ReplicaKey("https://zk.test", "ada", "acme")

/** Every part an answer can have, and more than saved instance state could hold. */
private val HALF_WRITTEN = DecisionDraft(
    values = mapOf(
        "plan" to BlockValue.Choice("beta"),
        "channels" to BlockValue.Multi(listOf("mail", "blog")),
        "budget" to BlockValue.Number(1100.0),
        "band" to BlockValue.Range(10.0, 20.0),
        "pick" to BlockValue.Variants("v2"),
        "why" to BlockValue.FreeText("Support tickets in the first week ".repeat(4_000)),
        "ok" to BlockValue.Approval(false, "not yet"),
        "mail" to BlockValue.Draft(true, "edited", true, "note"),
    ),
    words = "Beta first, but tell sales before",
)

private fun request(id: String, state: String) =
    AgentRequest(id = id, issueKey = "ACME-1", from = "bot", to = "ada", title = id, state = state, createdAt = 1)

/**
 * The replica of [owner] with [requests] as the server told them, [caughtUp] or still on its way. A write of
 * this phone not yet confirmed shows [shown] in their place.
 */
private fun replica(
    vararg requests: AgentRequest,
    shown: List<AgentRequest> = emptyList(),
    owner: ReplicaKey = ADA,
    caughtUp: Boolean = true,
): ReplicaState {
    val told = Replica.EMPTY.copy(requests = requests.associateBy { it.id })
    return ReplicaState(
        key = owner,
        base = told,
        view = told.copy(requests = told.requests + shown.associateBy { it.id }),
        overlays = shown.mapIndexed { i, _ -> Overlay(i.toLong(), emptyList()) },
        connection = if (caughtUp) ConnectionState.Live else ConnectionState.Offline,
        settled = caughtUp,
    )
}

class AnswerDraftsTest {
    private val disk = MapDisk()

    /** A new store each time: what it finds is what is on the disk, as after the app was swiped away. */
    private fun answers(owner: ReplicaKey = ADA, store: DraftStore = DraftStore(disk)) = AnswerDrafts(store, owner)

    @Test
    fun `an answer is on disk as it changes, and comes back after the app is gone`() {
        val typing = answers()
        typing["r1"] = HALF_WRITTEN.copy(words = "Beta")
        typing["r1"] = HALF_WRITTEN

        assertEquals(HALF_WRITTEN, answers()["r1"])
    }

    @Test
    fun `it leaves the disk once the server has it, unless a newer one took its place`() {
        val sending = answers()
        sending["r1"] = HALF_WRITTEN
        sending.answerTaken("r1", HALF_WRITTEN)
        assertNull(answers()["r1"])

        sending["r2"] = HALF_WRITTEN
        sending["r2"] = HALF_WRITTEN.copy(words = "typed since")
        sending.answerTaken("r2", HALF_WRITTEN)
        assertEquals("typed since", answers()["r2"]?.words)
    }

    @Test
    fun `a sign-out empties the disk, and a send that ends later writes nothing back`() {
        val store = DraftStore(disk)
        val before = answers(store = store)
        before["r1"] = HALF_WRITTEN
        store.clear()

        before["r1"] = HALF_WRITTEN.copy(words = "too late")
        before.answerTaken("r1", HALF_WRITTEN)
        assertEquals(emptyMap<String, String>(), disk.entries)
    }

    @Test
    fun `no other workspace, member or server sees it`() {
        answers()["r1"] = HALF_WRITTEN

        listOf(ADA.copy(workspaceId = "umbrella"), ADA.copy(memberId = "lin"), ADA.copy(server = "https://other.test"))
            .forEach { assertNull(answers(it)["r1"]) }
        assertEquals(HALF_WRITTEN, answers()["r1"])
    }

    @Test
    fun `it stays until the request is known answered or withdrawn, here or elsewhere`() {
        val shown = answers()
        listOf("r1", "r2", "r3", "r4").forEach { shown[it] = HALF_WRITTEN }

        // Cold start or offline: the requests are not in yet, so nothing is known of them.
        shown.settle(replica(caughtUp = false))
        // Another workspace's replica says nothing of this one's requests.
        shown.settle(replica(owner = ADA.copy(workspaceId = "umbrella")))
        assertEquals(HALF_WRITTEN, answers()["r1"])

        shown.settle(
            replica(
                request("r1", AgentRequest.ANSWERED),
                request("r2", AgentRequest.WITHDRAWN),
                request("r3", AgentRequest.PENDING),
            ),
        )
        val after = answers()
        assertNull(after["r1"])
        assertNull(after["r2"])
        assertEquals(HALF_WRITTEN, after["r3"])
        assertNull(shown["r1"])
        // Not in the replica at all: it may only not be here yet, so the answer stays.
        assertEquals(HALF_WRITTEN, after["r4"])
    }

    @Test
    fun `an answer stays while this phone's own write still shows the request pending, or answered`() {
        val shown = answers()
        shown["reopened"] = HALF_WRITTEN
        shown["sending"] = HALF_WRITTEN

        shown.settle(
            replica(
                request("reopened", AgentRequest.ANSWERED),
                request("sending", AgentRequest.PENDING),
                // Reopened here and typed in since, while the server has not said so yet.
                shown = listOf(request("reopened", AgentRequest.PENDING), request("sending", AgentRequest.ANSWERED)),
            ),
        )
        assertEquals(HALF_WRITTEN, answers()["reopened"])
        assertEquals(HALF_WRITTEN, answers()["sending"])
    }

    @Test
    fun `a replacement sent before its reopen is confirmed stays until both writes are over`() {
        val shown = answers()
        shown["r1"] = HALF_WRITTEN

        // The server still has the first answer; the screen shows the replacement, on its way after the reopen.
        shown.settle(replica(request("r1", AgentRequest.ANSWERED), shown = listOf(request("r1", AgentRequest.ANSWERED))))
        assertEquals(HALF_WRITTEN, answers()["r1"])

        // The replacement failed and the reopen went through: the request waits, with the answer in it.
        shown.settle(replica(request("r1", AgentRequest.PENDING)))
        assertEquals(HALF_WRITTEN, answers()["r1"])
    }

    @Test
    fun `an answer that cannot be read is left out, not the app`() {
        answers()["r1"] = HALF_WRITTEN
        answers()["r2"] = HALF_WRITTEN
        val r1 = disk.entries.keys.first { "answer:r1" in it }
        disk.entries[r1] = """{"values":{"plan":{"type":"an older shape"}}}"""

        val again = answers()
        assertNull(again["r1"])
        assertEquals(HALF_WRITTEN, again["r2"])
        assertNull(disk.entries[r1])
    }
}
