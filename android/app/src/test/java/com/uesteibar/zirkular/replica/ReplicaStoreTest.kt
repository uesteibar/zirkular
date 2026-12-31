package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ReplicaStoreTest {
    private val ada = Member(id = "m_ada", kind = "human", name = "Ada", short = "ada", avatar = "AD")
    private val session = StoredSession("http://example.test", "zkd_tok", ada)

    private fun labelEvent(seq: Long, name: String) = LogEvent(
        seq = seq,
        at = 1_000L + seq,
        actor = ada.id,
        kind = Kind.LABEL_CREATED,
        payload = buildJsonObject { put("name", name) },
    )

    private class MemoryCache(initial: Replica? = null) : ReplicaCache {
        val kept = mutableMapOf<String?, Replica>()
        var saveCount = 0
        var dropCount = 0

        /** The copy of the only workspace most of these tests have. */
        val saved: Replica? get() = kept[null]

        init {
            initial?.let { kept[null] = it }
        }

        override suspend fun load(key: ReplicaKey): Replica? = kept[key.workspaceId]
        override suspend fun save(key: ReplicaKey, replica: Replica) {
            saveCount++
            kept[key.workspaceId] = replica
        }

        override suspend fun drop(key: ReplicaKey) {
            dropCount++
            kept -= key.workspaceId
        }

        override suspend fun clear() {
            dropCount++
            kept.clear()
        }
    }

    private class FakeBackend(
        var snapshotFn: suspend () -> Snapshot = { Snapshot(seq = 10, labels = listOf("initial")) },
        var meFn: suspend () -> Unit = {},
        var historyFn: suspend (String) -> List<LogEvent> = { emptyList() },
    ) : ReplicaBackend {
        var snapshotCalls = 0
        val snapshotsOf = mutableListOf<String?>()
        var meCalls = 0

        override suspend fun snapshot(credentials: Credentials): Snapshot {
            snapshotCalls++
            snapshotsOf += credentials.workspace
            return snapshotFn()
        }

        override suspend fun me(credentials: Credentials) {
            meCalls++
            meFn()
        }

        override suspend fun issueHistory(credentials: Credentials, key: String): List<LogEvent> =
            historyFn(key)
    }

    private class ScriptedStream(
        private val script: suspend (attempt: Int, after: Long, emit: suspend (StreamItem) -> Unit) -> Unit,
    ) : SyncStream {
        val afterArgs = mutableListOf<Long>()
        var attempts = 0

        override fun follow(credentials: Credentials, after: Long): Flow<StreamItem> = flow {
            val attempt = ++attempts
            afterArgs += after
            script(attempt, after) { emit(it) }
        }
    }

    @Test
    fun pageNoteLeavesOfflineToTheBarAndStillSaysConnecting() {
        assertEquals(null, ReplicaState(connection = ConnectionState.Offline).pageWriteNote)
        assertEquals(CONNECTING_WRITE_REASON, ReplicaState(connection = ConnectionState.Connecting).pageWriteNote)
        assertEquals(null, ReplicaState(connection = ConnectionState.Live).pageWriteNote)
        // No bar over a live stream, so a refusal there is still said in the page.
        assertEquals(OFFLINE_WRITE_REASON, ReplicaState(connection = ConnectionState.Live, simulatedOffline = true).pageWriteNote)
    }

    @Test
    fun coldStartFetchesSnapshotThenFollowsStreamAndSavesAfterDebounce() = runTest {
        val cache = MemoryCache()
        val backend = FakeBackend(snapshotFn = { Snapshot(seq = 10, labels = listOf("bug")) })
        val liveEvents = Channel<StreamItem>(Channel.UNLIMITED)
        val stream = ScriptedStream { _, _, emit ->
            emit(StreamItem.Opened)
            for (item in liveEvents) emit(item)
        }
        val store = ReplicaStore(backend, stream, cache, backgroundScope)

        store.start(session)
        runCurrent()

        assertTrue(store.state.value.ready)
        assertEquals(StartSource.Snapshot, store.state.value.lastStartSource)
        assertEquals(ConnectionState.Live, store.state.value.connection)
        assertEquals(10L, store.state.value.seq)
        assertEquals(listOf("bug"), store.state.value.view.labels)
        assertEquals(1, backend.snapshotCalls)
        assertEquals(listOf(10L), stream.afterArgs)

        // Rapid events coalesce into one debounced save.
        liveEvents.send(StreamItem.Events(listOf(labelEvent(11, "docs"))))
        liveEvents.send(StreamItem.Events(listOf(labelEvent(12, "ux"))))
        runCurrent()
        assertEquals(12L, store.state.value.seq)
        assertEquals(listOf("bug", "docs", "ux"), store.state.value.view.labels)
        assertEquals(0, cache.saveCount)

        advanceTimeBy(401)
        runCurrent()
        assertEquals(1, cache.saveCount)
        assertEquals(12L, cache.saved?.seq)
    }

    @Test
    fun warmStartHydratesFromCacheAndFollowsCursorWithoutSnapshot() = runTest {
        val cached = Replica(seq = 42, labels = listOf("cached"))
        val cache = MemoryCache(initial = cached)
        val backend = FakeBackend()
        val stream = ScriptedStream { _, _, emit ->
            emit(StreamItem.Opened)
            emit(StreamItem.Events(listOf(labelEvent(43, "fresh"))))
            awaitCancellation()
        }
        val store = ReplicaStore(backend, stream, cache, backgroundScope)

        store.start(session)
        runCurrent()

        assertEquals(0, backend.snapshotCalls)
        assertEquals(StartSource.Cache, store.state.value.lastStartSource)
        assertEquals(listOf(42L), stream.afterArgs)
        assertEquals(43L, store.state.value.seq)
        assertEquals(listOf("cached", "fresh"), store.state.value.view.labels)
        assertEquals(ConnectionState.Live, store.state.value.connection)
    }

    @Test
    fun warmStartWhileOfflineShowsCachedDataAndBacksOffWith1sTo15s() = runTest {
        val cache = MemoryCache(initial = Replica(seq = 20, labels = listOf("offline-ok")))
        val backend = FakeBackend()
        val stream = ScriptedStream { attempt, _, emit ->
            if (attempt <= 5) throw UnreachableException(IOException("refused"))
            emit(StreamItem.Opened)
            emit(StreamItem.Events(listOf(labelEvent(21, "caught-up"))))
            awaitCancellation()
        }
        val store = ReplicaStore(backend, stream, cache, backgroundScope)

        store.start(session)
        runCurrent()

        assertTrue(store.state.value.ready)
        assertEquals(listOf("offline-ok"), store.state.value.view.labels)
        assertEquals(ConnectionState.Offline, store.state.value.connection)
        assertNotNull(store.state.value.writeRefusedReason)
        assertEquals(1, stream.attempts)

        // Backoff schedule: 1s, 2s, 4s, 8s, 15s (capped)
        advanceTimeBy(999); runCurrent(); assertEquals(1, stream.attempts)
        advanceTimeBy(1); runCurrent(); assertEquals(2, stream.attempts)
        advanceTimeBy(1_999); runCurrent(); assertEquals(2, stream.attempts)
        advanceTimeBy(1); runCurrent(); assertEquals(3, stream.attempts)
        advanceTimeBy(4_000); runCurrent(); assertEquals(4, stream.attempts)
        advanceTimeBy(8_000); runCurrent(); assertEquals(5, stream.attempts)
        advanceTimeBy(14_999); runCurrent(); assertEquals(5, stream.attempts)
        advanceTimeBy(1); runCurrent(); assertEquals(6, stream.attempts)

        assertEquals(ConnectionState.Live, store.state.value.connection)
        assertNull(store.state.value.writeRefusedReason)
        assertEquals(0, backend.snapshotCalls)
        assertEquals(21L, store.state.value.seq)
    }

    @Test
    fun unknownEventKindDropsCacheAndTakesFreshSnapshot() = runTest {
        val cache = MemoryCache(initial = Replica(seq = 10, labels = listOf("old")))
        val backend = FakeBackend(snapshotFn = { Snapshot(seq = 15, labels = listOf("old", "from-snapshot")) })
        val stream = ScriptedStream { attempt, _, emit ->
            emit(StreamItem.Opened)
            if (attempt == 1) {
                emit(StreamItem.Events(listOf(LogEvent(seq = 11, at = 1_000, actor = ada.id, kind = "future.thing"))))
            }
            awaitCancellation()
        }
        val store = ReplicaStore(backend, stream, cache, backgroundScope)

        store.start(session)
        runCurrent()

        assertEquals(1, cache.dropCount)
        assertEquals(1, backend.snapshotCalls)
        assertEquals(1, store.state.value.snapshotCount)
        assertEquals(listOf(10L, 15L), stream.afterArgs)
        assertEquals(15L, store.state.value.seq)
        assertEquals(listOf("old", "from-snapshot"), store.state.value.view.labels)
        assertEquals(ConnectionState.Live, store.state.value.connection)
    }

    @Test
    fun reducerFailureDropsCacheAndTakesFreshSnapshot() = runTest {
        val cache = MemoryCache(initial = Replica(seq = 10, labels = listOf("old")))
        val backend = FakeBackend(snapshotFn = { Snapshot(seq = 12, labels = listOf("recovered")) })
        val stream = ScriptedStream { attempt, _, emit ->
            emit(StreamItem.Opened)
            if (attempt == 1) {
                // label.created without required `name` field throws IllegalArgumentException in reducer.
                emit(StreamItem.Events(listOf(LogEvent(seq = 11, at = 1_000, actor = ada.id, kind = Kind.LABEL_CREATED))))
            }
            awaitCancellation()
        }
        val store = ReplicaStore(backend, stream, cache, backgroundScope)

        store.start(session)
        runCurrent()

        assertEquals(1, cache.dropCount)
        assertEquals(1, backend.snapshotCalls)
        assertEquals(listOf(10L, 12L), stream.afterArgs)
        assertEquals(listOf("recovered"), store.state.value.view.labels)
    }

    @Test
    fun backgroundPausesStreamFlushesSaveAndForegroundResumesFromCursor() = runTest {
        val cache = MemoryCache(initial = Replica(seq = 10))
        val backend = FakeBackend()
        val liveEvents = Channel<StreamItem>(Channel.UNLIMITED)
        var cancelledCount = 0
        val stream = ScriptedStream { attempt, _, emit ->
            emit(StreamItem.Opened)
            try {
                if (attempt == 1) {
                    for (item in liveEvents) emit(item)
                } else {
                    emit(StreamItem.Events(listOf(labelEvent(12, "after-resume"))))
                    awaitCancellation()
                }
            } finally {
                cancelledCount++
            }
        }
        val store = ReplicaStore(backend, stream, cache, backgroundScope)

        store.start(session)
        runCurrent()
        liveEvents.send(StreamItem.Events(listOf(labelEvent(11, "before-bg"))))
        runCurrent()
        assertEquals(0, cache.saveCount) // Still inside 400ms debounce.

        // Going to background pauses stream and flushes pending save right away.
        store.setForeground(false)
        runCurrent()
        assertEquals(1, cancelledCount)
        assertEquals(1, cache.saveCount)
        assertEquals(11L, cache.saved?.seq)

        // Returning to foreground resumes at seq 11 without a snapshot.
        store.setForeground(true)
        runCurrent()
        assertEquals(0, backend.snapshotCalls)
        assertEquals(listOf(10L, 11L), stream.afterArgs)
        assertEquals(12L, store.state.value.seq)
        assertEquals(ConnectionState.Live, store.state.value.connection)
    }

    @Test
    fun unauthorizedStopsRetryingAndLiveDropChecksMe() = runTest {
        val cache = MemoryCache(initial = Replica(seq = 5))
        val backend = FakeBackend()
        val stream = ScriptedStream { attempt, _, emit ->
            if (attempt == 1) {
                emit(StreamItem.Opened)
                // Clean EOF after being live -> triggers /api/me check.
            } else {
                throw ApiException(401, "unauthorized", "revoked")
            }
        }
        val store = ReplicaStore(backend, stream, cache, backgroundScope)

        store.start(session)
        runCurrent()
        assertEquals(1, backend.meCalls)
        assertEquals(ConnectionState.Offline, store.state.value.connection)

        // Next retry hits 401 and stops permanently.
        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, stream.attempts)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(2, stream.attempts)
    }

    @Test
    fun catchUpInForegroundCancelsBackoffAndBackgroundCatchUpPersistsOneShot() = runTest {
        val cache = MemoryCache(initial = Replica(seq = 5))
        val backend = FakeBackend()
        var failNetwork = true
        val stream = ScriptedStream { _, _, emit ->
            if (failNetwork) throw UnreachableException(IOException("down"))
            emit(StreamItem.Opened)
            emit(StreamItem.Events(listOf(labelEvent(6, "pushed"))))
            awaitCancellation()
        }
        val store = ReplicaStore(backend, stream, cache, backgroundScope)

        store.start(session)
        runCurrent()
        assertEquals(ConnectionState.Offline, store.state.value.connection)

        // Server returns while we are sleeping in backoff; catchUp wakes immediately.
        failNetwork = false
        val fgOk = async { store.catchUp(minSeq = 6) }
        runCurrent()
        assertTrue(fgOk.await())
        assertEquals(6L, store.state.value.seq)
        assertEquals(ConnectionState.Live, store.state.value.connection)

        // Now go to background and simulate a push wake for seq 7.
        store.setForeground(false)
        runCurrent()
        val bgStream = ScriptedStream { _, _, emit ->
            emit(StreamItem.Opened)
            emit(StreamItem.Events(listOf(labelEvent(7, "from-push"))))
            awaitCancellation()
        }
        val bgCache = MemoryCache(initial = Replica(seq = 6))
        val bgStore = ReplicaStore(backend, bgStream, bgCache, backgroundScope, initialForeground = false)
        bgStore.start(session)
        runCurrent()
        assertEquals(0, bgStream.attempts) // Background start does not open a long-lived stream.

        val bgOk = async { bgStore.catchUp(minSeq = 7) }
        runCurrent()
        assertTrue(bgOk.await())
        assertEquals(7L, bgStore.state.value.seq)
        assertEquals(7L, bgCache.saved?.seq)
        assertEquals(listOf(6L), bgStream.afterArgs)
    }

    private val home = Workspace(id = "w_home", slug = "home", name = "Home")
    private val work = Workspace(id = "w_work", slug = "work", name = "Work")
    private val atHome = session.inWorkspaces(listOf(home, work)).opening(home)

    @Test
    fun switchingWorkspaceShowsThatWorkspacesReplicaAndKeepsTheOneLeftBehind() = runTest {
        val cache = MemoryCache()
        val backend = FakeBackend()
        backend.snapshotFn = { Snapshot(seq = 10, labels = listOf("in " + backend.snapshotsOf.last())) }
        val stream = ScriptedStream { _, _, emit ->
            emit(StreamItem.Opened)
            awaitCancellation()
        }
        val store = ReplicaStore(backend, stream, cache, backgroundScope)

        store.start(atHome)
        runCurrent()
        assertEquals(listOf("in home"), store.state.value.view.labels)

        store.start(atHome.opening(work))
        assertFalse("nothing of the workspace left behind shows", store.state.value.ready)
        runCurrent()
        assertEquals(listOf("in work"), store.state.value.view.labels)
        assertEquals(listOf("in home"), cache.kept["w_home"]?.labels)

        store.start(atHome)
        runCurrent()
        assertEquals("the way back is from the cache", listOf("home", "work"), backend.snapshotsOf)
        assertEquals(listOf("in home"), store.state.value.view.labels)
    }

    @Test
    fun aNewSlugForTheOpenWorkspaceChangesWhatCallsNameWithoutStartingOver() = runTest {
        val stream = ScriptedStream { _, _, emit ->
            emit(StreamItem.Opened)
            awaitCancellation()
        }
        val store = ReplicaStore(FakeBackend(), stream, MemoryCache(), backgroundScope)
        store.start(atHome)
        runCurrent()

        store.start(atHome.inWorkspaces(listOf(home.copy(slug = "house"), work)))
        runCurrent()

        assertEquals("house", store.activeCredentials()?.workspace)
        assertEquals(1, stream.attempts)
        assertTrue(store.state.value.ready)
    }

    @Test
    fun anEventOfAnotherWorkspaceOnlyMovesTheCursorAndIsTold() = runTest {
        val stream = ScriptedStream { _, _, emit ->
            emit(StreamItem.Opened)
            emit(StreamItem.Events(listOf(labelEvent(11, "here").copy(workspace = "home"), labelEvent(12, "there").copy(workspace = "work"))))
            awaitCancellation()
        }
        val store = ReplicaStore(FakeBackend(), stream, MemoryCache(), backgroundScope)
        val own = mutableListOf<Long>()
        val all = mutableListOf<Long>()
        backgroundScope.launch { store.logEvents.collect { batch -> own += batch.map { it.seq } } }
        backgroundScope.launch { store.allEvents.collect { batch -> all += batch.map { it.seq } } }

        store.start(atHome)
        runCurrent()

        assertEquals(listOf("initial", "here"), store.state.value.view.labels)
        assertEquals(12L, store.state.value.seq)
        assertEquals(listOf(11L), own)
        assertEquals(listOf(11L, 12L), all)
    }

    @Test
    fun someoneNewInTheWorkspaceBringsAFreshSnapshotAndTheAccountIsAskedAgain() = runTest {
        val backend = FakeBackend(snapshotFn = { Snapshot(seq = 12) })
        val stream = ScriptedStream { attempt, _, emit ->
            emit(StreamItem.Opened)
            if (attempt == 1) {
                val added = buildJsonObject { put("id", "w_home"); put("member", "m_new"); put("role", "member") }
                emit(StreamItem.Events(listOf(LogEvent(13, 1, ada.id, Kind.WORKSPACE_MEMBER_ADDED, payload = added, workspace = "home"))))
            }
            awaitCancellation()
        }
        var asked = 0
        val store = ReplicaStore(backend, stream, MemoryCache(), backgroundScope, onAccountChanged = { asked++ })

        store.start(atHome)
        runCurrent()

        assertEquals(2, backend.snapshotCalls)
        assertEquals(1, asked)
    }

    @Test
    fun aWorkspaceTheServerNoLongerFindsAsksWhereTheMemberIs() = runTest {
        val backend = FakeBackend(snapshotFn = { throw ApiException(404, "not_found", "workspace home not found") })
        var asked = 0
        val store = ReplicaStore(backend, ScriptedStream { _, _, _ -> awaitCancellation() }, MemoryCache(), backgroundScope, onAccountChanged = { asked++ })

        store.start(atHome)
        runCurrent()

        assertEquals(1, asked)
    }

    @Test
    fun writeWhileTheStreamIsPausedInTheBackgroundGoesToTheServer() = runTest {
        val stream = ScriptedStream { _, _, _ -> awaitCancellation() }
        val store = ReplicaStore(FakeBackend(), stream, MemoryCache(initial = Replica(seq = 5)), backgroundScope, initialForeground = false)
        store.start(session)
        runCurrent()
        assertEquals(ConnectionState.Offline, store.state.value.connection)

        var sent = false
        val result = store.commit(listOf(labelEvent(0, "from-widget"))) {
            sent = true
            WrittenOutcome(Unit, listOf(labelEvent(6, "from-widget")))
        }

        assertTrue(sent)
        assertTrue(result is WriteResult.Ok)
        assertEquals(listOf("from-widget"), store.state.value.view.labels)
    }

    @Test
    fun simulatedOfflineAndDropCacheWorkAsExpected() = runTest {
        val cache = MemoryCache(initial = Replica(seq = 10, labels = listOf("cached")))
        val backend = FakeBackend(snapshotFn = { Snapshot(seq = 10, labels = listOf("reloaded")) })
        val gate = CompletableDeferred<Unit>()
        val stream = ScriptedStream { _, _, emit ->
            emit(StreamItem.Opened)
            gate.await()
        }
        val store = ReplicaStore(backend, stream, cache, backgroundScope)

        store.start(session)
        runCurrent()
        assertEquals(ConnectionState.Live, store.state.value.connection)

        store.setSimulatedOffline(true)
        runCurrent()
        assertEquals(ConnectionState.Offline, store.state.value.connection)
        assertTrue(store.state.value.simulatedOffline)
        assertEquals(OFFLINE_WRITE_REASON, store.state.value.writeRefusedReason)

        store.setSimulatedOffline(false)
        runCurrent()
        assertEquals(ConnectionState.Live, store.state.value.connection)
        assertFalse(store.state.value.simulatedOffline)
        assertEquals(0, backend.snapshotCalls)

        store.dropCache()
        runCurrent()
        assertEquals(1, cache.dropCount)
        assertEquals(1, backend.snapshotCalls)
        assertEquals(listOf("reloaded"), store.state.value.view.labels)
    }

    @Test
    fun whatAgentsDoNowIsReplacedByEachMessageOutlivesADropAndIsNeverSavedNorMovesTheCursor() = runTest {
        val working = AgentActivity("p1", "ZIR-1", "m_bot", AgentActivity.WORKING, since = 1, expiresAt = 2)
        val items = Channel<StreamItem>(Channel.UNLIMITED)
        val stream = ScriptedStream { attempt, _, emit ->
            if (attempt > 1) throw UnreachableException(IOException("gone"))
            emit(StreamItem.Opened)
            for (item in items) emit(item)
        }
        val cache = MemoryCache(initial = Replica(seq = 10))
        val store = ReplicaStore(FakeBackend(), stream, cache, backgroundScope)
        store.start(session)
        items.send(StreamItem.Activities(listOf(working, working.copy(issueKey = "ZIR-2"))))
        runCurrent()
        assertEquals(listOf("ZIR-1", "ZIR-2"), store.state.value.activities.map { it.issueKey })
        items.send(StreamItem.Activities(listOf(working)))
        runCurrent()
        assertEquals(listOf(working), store.state.value.activities)
        assertEquals(10L, store.state.value.seq)
        assertEquals(0, cache.saveCount)

        items.close()
        runCurrent()
        assertEquals(ConnectionState.Offline, store.state.value.connection)
        assertEquals(listOf(working), store.state.value.activities) // each runs out by its own time

        store.start(session.copy(token = "zkd_other"))
        assertEquals(emptyList<AgentActivity>(), store.state.value.activities)
    }

    @Test
    fun caughtUpOnceTheOpenStreamGoesQuietAndNoLongerAfterADrop() = runTest {
        val items = Channel<StreamItem>(Channel.UNLIMITED)
        val stream = ScriptedStream { attempt, _, emit ->
            if (attempt > 1) awaitCancellation()
            emit(StreamItem.Opened)
            for (item in items) emit(item)
        }
        val store = ReplicaStore(FakeBackend(), stream, MemoryCache(initial = Replica(seq = 10)), backgroundScope)

        store.start(session)
        runCurrent()
        assertFalse(store.state.value.caughtUp)

        // A replay still arriving puts it off.
        advanceTimeBy(SETTLE_MS - 1)
        items.send(StreamItem.Events(listOf(labelEvent(11, "replayed"))))
        advanceTimeBy(SETTLE_MS - 1)
        assertFalse(store.state.value.caughtUp)
        advanceTimeBy(2)
        assertTrue(store.state.value.caughtUp)

        items.close()
        runCurrent()
        assertFalse(store.state.value.caughtUp)
    }
}
