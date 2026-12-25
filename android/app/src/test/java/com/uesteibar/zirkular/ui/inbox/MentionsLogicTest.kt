package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.InboxMark
import com.uesteibar.zirkular.api.InboxNotice
import com.uesteibar.zirkular.api.InboxRow
import com.uesteibar.zirkular.api.MarkedInbox
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaBackend
import com.uesteibar.zirkular.replica.ReplicaCache
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.Snapshot
import com.uesteibar.zirkular.replica.StreamItem
import com.uesteibar.zirkular.replica.SyncStream
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class MentionsLogicTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun row(
        key: String,
        seq: Long,
        at: Long = seq * 1000L,
        unread: Boolean = true,
        readThrough: Long = if (unread) 0L else seq,
        archivedThrough: Long = 0L,
        kind: String = NoticeKind.MENTION,
        commentId: String? = "c-$seq",
        count: Int = 1,
    ): InboxRow {
        val notice = InboxNotice(seq = seq, at = at, actor = "bo", kind = kind, commentId = commentId)
        return InboxRow(
            issueKey = key,
            latest = notice,
            text = "@{ada} please check",
            count = count,
            unread = unread,
            readThrough = readThrough,
            archivedThrough = archivedThrough,
            notifications = listOf(notice),
        )
    }

    @Test
    fun rowsOrderingMarksApplyAndUndoRestore() {
        val r1 = row("ZIR-1", seq = 10, unread = true)
        val r2 = row("ZIR-2", seq = 20, unread = false)
        val r3 = row("ZIR-3", seq = 15, unread = true)

        val sorted = byNewest(listOf(r1, r2, r3))
        assertEquals(listOf("ZIR-2", "ZIR-3", "ZIR-1"), sorted.map { it.issueKey })
        assertEquals(2, unreadCount(sorted))
        assertEquals("ZIR-3", nextAfterArchive(sorted, "ZIR-2"))
        assertEquals("ZIR-3", nextAfterArchive(sorted, "ZIR-1"))

        // Bulk targets
        assertEquals(listOf("ZIR-3", "ZIR-1"), bulkTargets(sorted, BulkAction.ReadAll).map { it.issueKey })
        assertEquals(listOf("ZIR-2"), bulkTargets(sorted, BulkAction.ArchiveRead).map { it.issueKey })
        assertEquals(3, bulkTargets(sorted, BulkAction.ArchiveAll).size)

        // Archive ZIR-3 then undo with previousMark + had
        val afterArchive = applyMarks(sorted, listOf(archiveMark(r3)))
        assertEquals(listOf("ZIR-2", "ZIR-1"), afterArchive.map { it.issueKey })
        val afterUndo = applyMarks(afterArchive, listOf(previousMark(r3)), had = sorted)
        assertEquals(listOf("ZIR-2", "ZIR-3", "ZIR-1"), afterUndo.map { it.issueKey })
        assertTrue(afterUndo.first { it.issueKey == "ZIR-3" }.unread)

        // Mark unread on ZIR-2
        val afterUnread = applyMarks(sorted, listOf(unreadMark(r2)))
        assertTrue(afterUnread.first { it.issueKey == "ZIR-2" }.unread)
    }

    @Test
    fun splitMentionsByAgeAndPlainText() {
        val now = 10L * 24 * 60 * 60 * 1000
        val hour = 60L * 60 * 1000
        val rToday = row("ZIR-1", seq = 20, at = now - 2 * hour)
        val rOld = row("ZIR-2", seq = 10, at = now - 30 * hour)
        val (today, earlier) = splitMentionsByAge(listOf(rOld, rToday), now)
        assertEquals(listOf("ZIR-1"), today.map { it.issueKey })
        assertEquals(listOf("ZIR-2"), earlier.map { it.issueKey })

        val replica = Replica(
            members = mapOf("ada" to Member(id = "ada", kind = "human", name = "Ada Stone", short = "Ada", avatar = "AS")),
        )
        assertEquals("@Ada please check this link", mentionPlainText("**@{ada}** please check [this link](https://example.com)", replica))
    }

    @Test
    fun aTableReadsAsTheWordsOfItsCells() {
        val body = "Projects:\n| Key | Owner |\n|:--|--:|\n| `ADA` | Ada |\n| x \\| y |  |"
        assertEquals("Projects: Key Owner ADA Ada x | y", mentionPlainText(body, Replica()))
    }

    @Test
    fun touchesInboxFiltersRelevantEvents() {
        val mention = LogEvent(
            seq = 1, at = 1, actor = "bo", kind = Kind.COMMENT_CREATED, issueKey = "ZIR-1",
            payload = Json.parseToJsonElement("""{"mentions":["ada"]}""").jsonObject,
        )
        val selfComment = mention.copy(actor = "ada")
        val reply = LogEvent(
            seq = 2, at = 2, actor = "bo", kind = Kind.COMMENT_CREATED, issueKey = "ZIR-1",
            payload = Json.parseToJsonElement("""{"mentions":[],"reply_to_author":"ada"}""").jsonObject,
        )
        val descMention = LogEvent(
            seq = 3, at = 3, actor = "bo", kind = Kind.ISSUE_TEXT_SETTLED, issueKey = "ZIR-1",
            payload = Json.parseToJsonElement("""{"field":"description","mentions":["ada"]}""").jsonObject,
        )
        val ownMark = LogEvent(seq = 4, at = 4, actor = "ada", kind = Kind.INBOX_MARKED)
        val otherMark = LogEvent(seq = 5, at = 5, actor = "bo", kind = Kind.INBOX_MARKED)

        assertTrue(touchesInbox(mention, "ada"))
        assertFalse(touchesInbox(selfComment, "ada"))
        assertTrue(touchesInbox(reply, "ada"))
        assertTrue(touchesInbox(descMention, "ada"))
        assertTrue(touchesInbox(ownMark, "ada"))
        assertFalse(touchesInbox(otherMark, "ada"))
        // Someone who sees only the target project hears of no delete, only of the new issue.
        assertTrue(touchesInbox(LogEvent(seq = 6, at = 6, actor = "bo", kind = Kind.ISSUE_MOVED, issueKey = "WEB-1"), "ada"))
    }

    @Test
    fun mentionsStoreLoadsMarksUndoesAndRefusesOffline() = runTest {
        val streamFlow = MutableSharedFlow<StreamItem>(extraBufferCapacity = 16)
        val stream = object : SyncStream {
            override fun follow(credentials: Credentials, after: Long): Flow<StreamItem> =
                streamFlow.onStart { emit(StreamItem.Opened) }
        }
        val cache = object : ReplicaCache {
            override suspend fun load(key: ReplicaKey): Replica? = null
            override suspend fun save(key: ReplicaKey, replica: Replica) = Unit
            override suspend fun drop(key: ReplicaKey) = Unit
            override suspend fun clear() = Unit
        }
        val replicaBackend = object : ReplicaBackend {
            override suspend fun snapshot(credentials: Credentials) = Snapshot(seq = 10)
            override suspend fun me(credentials: Credentials) = Unit
            override suspend fun issueHistory(credentials: Credentials, key: String) = emptyList<LogEvent>()
        }
        val replicaStore = ReplicaStore(
            backend = replicaBackend,
            stream = stream,
            cache = cache,
            scope = backgroundScope,
        )
        val session = StoredSession(
            server = "http://localhost:7795",
            token = "zkd_test",
            member = Member(id = "ada", kind = "human", name = "Ada Stone", short = "Ada", avatar = "AS"),
        )
        replicaStore.start(session)
        runCurrent()

        var serverRows = listOf(row("ZIR-1", seq = 10, unread = true), row("ZIR-2", seq = 8, unread = false))
        var failNext = false
        var inboxCalls = 0
        val mentionsBackend = object : MentionsBackend {
            override suspend fun inbox(credentials: Credentials): List<InboxRow> {
                inboxCalls++
                return serverRows
            }
            override suspend fun markInbox(credentials: Credentials, marks: List<InboxMark>): MarkedInbox {
                if (failNext) {
                    failNext = false
                    throw ApiException(500, "err", "Server rejected")
                }
                serverRows = applyMarks(serverRows, marks, had = listOf(row("ZIR-1", seq = 10, unread = true), row("ZIR-2", seq = 8, unread = false)))
                return MarkedInbox(rows = serverRows, events = listOf(LogEvent(seq = 11, at = 1, actor = "ada", kind = Kind.INBOX_MARKED)))
            }
        }

        val store = MentionsStore(mentionsBackend, replicaStore, backgroundScope, refetchDelayMs = 100)
        store.start("ada")
        runCurrent()

        assertTrue(
            "expected loaded=true, got state=${store.state.value}, inboxCalls=$inboxCalls, replica=${replicaStore.state.value}, creds=${replicaStore.activeCredentials()}",
            store.state.value.loaded,
        )
        assertEquals(2, store.state.value.rows.size)
        assertEquals(1, store.state.value.unreadCount)

        // Archive ZIR-1 and verify optimistic + server update
        val before = store.state.value.rows
        val target = before.first { it.issueKey == "ZIR-1" }
        val ok = store.mark(listOf(archiveMark(target)))
        assertEquals(MarkOutcome.Ok, ok)
        assertEquals(listOf("ZIR-2"), store.state.value.rows.map { it.issueKey })

        // Undo restores ZIR-1
        val undoOk = store.mark(listOf(previousMark(target)), had = before)
        assertEquals(MarkOutcome.Ok, undoOk)
        assertEquals(listOf("ZIR-1", "ZIR-2"), store.state.value.rows.map { it.issueKey })

        // Server error rolls back
        failNext = true
        val failed = store.mark(listOf(archiveMark(target)))
        assertTrue(failed is MarkOutcome.Failed)
        assertEquals(2, store.state.value.rows.size)

        // Offline refuses immediately without modifying rows
        replicaStore.setSimulatedOffline(true)
        runCurrent()
        val offlineRes = store.mark(listOf(archiveMark(target)))
        assertTrue(offlineRes is MarkOutcome.Failed && offlineRes.offline)
        assertEquals(2, store.state.value.rows.size)

        // Online again + incoming mention event triggers debounced reload
        replicaStore.setSimulatedOffline(false)
        runCurrent()
        serverRows = serverRows + row("ZIR-9", seq = 25, unread = true)
        streamFlow.emit(
            StreamItem.Events(
                listOf(
                    LogEvent(
                        seq = 25, at = 25_000L, actor = "bo", kind = Kind.COMMENT_CREATED, issueKey = "ZIR-9",
                        payload = Json.parseToJsonElement("""{"id":"c25","body":"hi","mentions":["ada"]}""").jsonObject,
                    ),
                ),
            ),
        )
        advanceTimeBy(200)
        runCurrent()
        assertEquals(3, store.state.value.rows.size)
        assertEquals("ZIR-9", store.state.value.rows.first().issueKey)

        // ForYou extracts comments and newest
        val fy = forYou(store.state.value.rows.first())
        assertEquals(setOf("c-25"), fy.comments)
        assertEquals("c-25", fy.newest)
        assertNull(forYou(row("ZIR-D", seq = 30, kind = NoticeKind.DESCRIPTION, commentId = null)).newest)
    }
}
