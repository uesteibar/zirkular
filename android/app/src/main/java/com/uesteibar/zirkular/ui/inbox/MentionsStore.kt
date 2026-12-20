package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.InboxMark
import com.uesteibar.zirkular.api.InboxRow
import com.uesteibar.zirkular.api.MarkedInbox
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.OFFLINE_WRITE_REASON
import com.uesteibar.zirkular.replica.ReplicaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/** Events come in bursts (reconnect catch-up): one fetch covers them. */
const val INBOX_REFETCH_MS = 300L

data class MentionsState(
    val rows: List<InboxRow> = emptyList(),
    val loaded: Boolean = false,
) {
    val unreadCount: Int get() = unreadCount(rows)
}

interface MentionsBackend {
    suspend fun inbox(credentials: Credentials): List<InboxRow>
    suspend fun markInbox(credentials: Credentials, marks: List<InboxMark>): MarkedInbox
}

class ApiMentionsBackend(private val api: ZirkularApi) : MentionsBackend {
    override suspend fun inbox(credentials: Credentials): List<InboxRow> = api.inbox(credentials)
    override suspend fun markInbox(credentials: Credentials, marks: List<InboxMark>): MarkedInbox =
        api.markInbox(credentials, marks)
}

sealed interface MarkOutcome {
    data object Ok : MarkOutcome
    data class Failed(val message: String, val offline: Boolean = false) : MarkOutcome
}

/**
 * Manages the Mentions inbox (`GET /api/me/inbox`, `POST /api/me/inbox/marks`), matching
 * `web/src/views/inbox/store.ts`: watches `replica.logEvents` for bursts, serializes mark writes
 * in order, applies optimistic updates at once, refuses offline, and rolls back on refusal.
 */
class MentionsStore(
    private val backend: MentionsBackend,
    private val replica: ReplicaStore,
    private val scope: CoroutineScope,
    private val refetchDelayMs: Long = INBOX_REFETCH_MS,
) {
    private val _state = MutableStateFlow(MentionsState())
    val state: StateFlow<MentionsState> = _state.asStateFlow()

    private val generation = AtomicLong(0)
    private val writeMutex = Mutex()
    private var answeredSeq: Long = 0
    private var memberId: String = ""
    private var refetchJob: Job? = null
    private var logJob: Job? = null

    fun start(me: String) {
        if (memberId == me && logJob?.isActive == true) return
        stop()
        memberId = me
        scope.launch { load() }
        logJob = scope.launch {
            replica.logEvents.collect { events ->
                onLogEvents(events)
            }
        }
    }

    fun stop() {
        memberId = ""
        generation.incrementAndGet()
        answeredSeq = 0
        refetchJob?.cancel()
        refetchJob = null
        logJob?.cancel()
        logJob = null
        _state.value = MentionsState()
    }

    suspend fun reload() {
        load()
    }

    internal fun onLogEvents(events: List<LogEvent>) {
        val me = memberId
        if (me.isEmpty()) return
        val relevant = events.any { e ->
            val mine = e.kind == Kind.INBOX_MARKED && e.seq <= answeredSeq
            touchesInbox(e, me) && !mine
        }
        if (!relevant) return
        refetchJob?.cancel()
        refetchJob = scope.launch {
            delay(refetchDelayMs)
            load()
        }
    }

    private suspend fun load() {
        val creds = replica.activeCredentials() ?: return
        if (replica.state.value.simulatedOffline) return
        val gen = generation.get()
        try {
            val rows = backend.inbox(creds)
            if (gen == generation.get()) {
                _state.value = MentionsState(rows = byNewest(rows), loaded = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Next event touching inbox or next reload tries again.
        }
    }

    /**
     * Applies [marks] optimistically at once and writes them in order to `POST /api/me/inbox/marks`.
     * Refuses immediately when offline. Pass [had] for Undo of an archive so archived rows return.
     */
    suspend fun mark(marks: List<InboxMark>, had: List<InboxRow> = emptyList()): MarkOutcome {
        if (marks.isEmpty()) return MarkOutcome.Ok
        val refusal = replica.state.value.writeRefusedReason
        if (refusal != null) return MarkOutcome.Failed(refusal, offline = true)
        val creds = replica.activeCredentials() ?: return MarkOutcome.Failed("Not signed in")

        val gen = generation.incrementAndGet()
        _state.value = _state.value.copy(rows = applyMarks(_state.value.rows, marks, had))

        return writeMutex.withLock {
            try {
                val res = backend.markInbox(creds, marks)
                val maxSeq = res.events.maxOfOrNull { it.seq } ?: 0L
                if (maxSeq > answeredSeq) answeredSeq = maxSeq
                if (gen == generation.get()) {
                    _state.value = MentionsState(rows = byNewest(res.rows), loaded = true)
                }
                MarkOutcome.Ok
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                load()
                MarkOutcome.Failed(e.message ?: "Could not update the Inbox")
            } catch (e: UnreachableException) {
                load()
                MarkOutcome.Failed(e.message ?: OFFLINE_WRITE_REASON, offline = true)
            } catch (e: Throwable) {
                load()
                MarkOutcome.Failed(e.message ?: "Could not update the Inbox")
            }
        }
    }
}
