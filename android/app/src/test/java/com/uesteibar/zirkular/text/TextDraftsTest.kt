package com.uesteibar.zirkular.text

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.editor.SAVE_DELAY_MS
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text typed in a title or description: kept until the server has it, and sent only where it was typed. */
@OptIn(ExperimentalCoroutinesApi::class)
class TextDraftsTest {
    private val kept = mutableListOf<SavedDraft>()
    private val file = object : DraftFile {
        override fun load() = kept.toList()
        override fun save(drafts: List<SavedDraft>) {
            kept.clear()
            kept += drafts
        }
    }

    private class FakeServer : DraftServer {
        var online = true
        var refusal: String? = null
        var gone = false
        val texts = HashMap<Pair<String?, DraftKey>, String>()
        val writes = mutableListOf<Pair<Credentials, String>>()

        override suspend fun look(to: Credentials, key: DraftKey): Look = when {
            !online -> Look.Unreachable
            gone -> Look.Gone
            else -> Look.Found(texts[to.workspace to key] ?: "Old", "m_bo")
        }

        override suspend fun write(to: Credentials, key: DraftKey, text: String): WriteResult<*> {
            if (!online) return WriteResult.Refused("offline", offline = true)
            refusal?.let { return WriteResult.Refused("no", offline = false, code = it) }
            writes += to to text
            texts[to.workspace to key] = text
            return WriteResult.Ok(Unit, emptyList())
        }
    }

    private val server = FakeServer()
    private val notices = mutableListOf<String>()
    private var session: StoredSession? = StoredSession(
        server = SERVER,
        token = "token",
        member = member("m_me"),
        workspaces = listOf(Workspace("w_one", "one", "One", "owner"), Workspace("w_two", "two", "Two", "owner")),
        recent = listOf("one"),
    )

    private val here = ReplicaKey(SERVER, "m_me", "w_one")
    private val key = DraftKey(here, TextTarget.Issue, "ZK-1", TextPart.Description)

    private fun TestScope.drafts() = TextDrafts(file, server, { session }, backgroundScope) { notices += it }

    private fun TestScope.typeOffline(drafts: TextDrafts, text: String = "Mine") {
        server.online = false
        val entry = drafts.open(key, "Old")
        drafts.attach(entry) {}
        entry.field.focus()
        entry.field.type(text, text)
        advanceTimeBy(SAVE_DELAY_MS + 1)
        runCurrent()
        entry.field.blur()
        drafts.detach(entry)
        runCurrent()
    }

    private fun TestScope.goLive(drafts: TextDrafts, on: ReplicaKey = here) {
        server.online = true
        follow(drafts, on)
    }

    private fun TestScope.follow(drafts: TextDrafts, on: ReplicaKey) {
        val live = MutableStateFlow<ReplicaKey?>(on)
        backgroundScope.launch { drafts.follow(live) }
        runCurrent()
    }

    private fun member(id: String) = Member(id = id, kind = "human", name = id, short = id, avatar = "AE")

    @Test
    fun `text typed offline stays with the field after the page is left`() = runTest {
        val drafts = drafts()
        typeOffline(drafts)
        assertEquals("Mine", drafts.open(key, "Old").field.shown)
        assertEquals("Mine", kept.single().draft.text)
    }

    @Test
    fun `it is sent when the app is live again, with the page closed`() = runTest {
        val drafts = drafts()
        typeOffline(drafts)
        goLive(drafts)
        assertEquals(listOf("Mine"), server.writes.map { it.second })
        assertEquals("one", server.writes.single().first.workspace)
    }

    @Test
    fun `it outlives the app`() = runTest {
        typeOffline(drafts())
        val restarted = drafts()
        assertEquals("Mine", restarted.open(key, "Old").field.shown)
        goLive(restarted)
        assertEquals(listOf("Mine"), server.writes.map { it.second })
        assertTrue(kept.isEmpty())
    }

    @Test
    fun `it goes to the workspace it was typed in, whichever is open`() = runTest {
        typeOffline(drafts())
        session = session!!.copy(recent = listOf("two"))
        goLive(drafts(), on = here.copy(workspaceId = "w_two"))
        assertEquals("one", server.writes.single().first.workspace)
    }

    @Test
    fun `it is never sent as another member`() = runTest {
        typeOffline(drafts())
        session = session!!.copy(member = member("m_other"))
        goLive(drafts(), on = here.copy(memberId = "m_other"))
        assertTrue(server.writes.isEmpty())
    }

    @Test
    fun `it goes out even when someone changed the field, and the page then says so`() = runTest {
        val drafts = drafts()
        typeOffline(drafts)
        server.texts["one" to key] = "Theirs"
        goLive(drafts)
        assertEquals(listOf("Mine"), server.writes.map { it.second })
        val field = drafts.open(key, "Mine").field
        assertEquals("Mine", field.shown)
        assertEquals(Theirs("Theirs", "m_bo"), field.theirs)
    }

    @Test
    fun `text for an issue that is gone is kept and not sent again`() = runTest {
        val drafts = drafts()
        typeOffline(drafts)
        server.gone = true
        goLive(drafts)
        advanceTimeBy(RESEND_DELAY_MS * 3)
        runCurrent()
        assertEquals(1, notices.size)
        assertEquals(true, kept.single().draft.refused)
        assertTrue(server.writes.isEmpty())
        server.gone = false
        goLive(drafts())
        assertTrue(server.writes.isEmpty())
    }

    @Test
    fun `a send that does not reach the server is tried again while the app counts itself live`() = runTest {
        val drafts = drafts()
        typeOffline(drafts)
        follow(drafts, here)
        assertTrue(server.writes.isEmpty())
        server.online = true
        advanceTimeBy(RESEND_DELAY_MS + 1)
        runCurrent()
        assertEquals(listOf("Mine"), server.writes.map { it.second })
    }

    @Test
    fun `signing out removes the drafts, and nothing of them is written later`() = runTest {
        val drafts = drafts()
        typeOffline(drafts)
        drafts.clear()
        assertTrue(kept.isEmpty())
        goLive(drafts)
        assertTrue(server.writes.isEmpty())
        assertNull(drafts.open(key, "Old").field.unsaved)
    }

    private companion object {
        const val SERVER = "https://zk.example"
    }
}
