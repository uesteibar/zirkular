package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/** Connection state of the live sync stream. */
enum class ConnectionState {
    /** Stream is open and receiving live events. */
    Live,

    /** Loading a snapshot or opening/reconnecting the sync stream. */
    Connecting,

    /** Disconnected (network error, server down, or simulated offline). Writes are refused. */
    Offline,
}

/** Where the current replica was hydrated from when this session started. */
enum class StartSource { Cache, Snapshot }

/** Shown on disabled write controls and returned when a write is attempted offline. */
const val OFFLINE_WRITE_REASON = "You're offline. Reconnect to make changes."

/** Shown when a write is attempted while still connecting. */
const val CONNECTING_WRITE_REASON = "Connecting to server…"

/** The stream does not say where its replay ends: open and quiet this long, it has caught up. */
const val SETTLE_MS = 1_000L

/** Outcome of an optimistic write: accepted by the server or refused (offline or server error). */
sealed interface WriteResult<out T> {
    data class Ok<T>(val value: T, val events: List<LogEvent>) : WriteResult<T>
    data class Refused(val message: String, val offline: Boolean = false, val code: String = "") : WriteResult<Nothing>
}

/** Return value of a network write lambda passed into [ReplicaStore.commit]. */
data class WrittenOutcome<T>(
    val value: T,
    val events: List<LogEvent> = emptyList(),
    /** For an answer that names no event: tells when the log has brought the write. */
    val delivered: Delivered = foundDone(null),
    /** The server accepted it and has yet to write it: a snapshot without it is not newer than it. */
    val unwritten: Boolean = false,
    /** The events say what this device could not know, a new issue's key: they show at once, in place of the local copy. */
    val showsEvents: Boolean = false,
)

private val REQUEST_KINDS = setOf(
    Kind.REQUEST_CREATED,
    Kind.REQUEST_ANSWERED,
    Kind.REQUEST_REOPENED,
    Kind.REQUEST_RESOLVED,
)

/**
 * A request as the confirmed log holds it, or null while an optimistic write on it is in flight
 * (matching `web/src/replica/store.ts` `settledRequest`).
 */
fun settledRequest(state: ReplicaState, id: String): AgentRequest? {
    val writing = state.overlays.any { overlay ->
        overlay.events.any { e -> e.kind in REQUEST_KINDS && e.fields["id"]?.jsonPrimitive?.contentOrNull == id }
    }
    return if (writing) null else state.told.requests[id]
}

/** Builds a local (unconfirmed) [LogEvent] with [LOCAL_SEQ]. */
fun localEvent(
    actor: String,
    kind: String,
    issueKey: String? = null,
    payload: JsonElement = JsonNull,
    at: Long = System.currentTimeMillis(),
): LogEvent = LogEvent(
    seq = LOCAL_SEQ,
    at = at,
    actor = actor,
    kind = kind,
    issueKey = issueKey,
    payload = payload,
)

/** One optimistic write staged on top of what the server told, until the log has brought it. */
data class Overlay(
    val id: Long,
    val events: List<LogEvent>,
    /** Set once the server accepted the write: the highest seq it appended. */
    val confirmedSeq: Long? = null,
    /** Set once the server accepted a write and named no event of it: tells when the log has brought it. */
    val delivered: Delivered? = null,
    /** The server accepted it and has yet to write it. */
    val unwritten: Boolean = false,
    /** The newest seq told when the write was sent, so only a later event can be its own. Null while it waits to be sent. */
    val since: Long? = null,
    /** What the stream brought about its things after [since]. */
    val seen: List<LogEvent> = emptyList(),
    /** The seqs the server answered with: these events are this write's and no other's. */
    val own: Set<Long> = emptySet(),
    /** The seqs of writes that are gone: their events are accounted for. */
    val taken: Set<Long> = emptySet(),
)

/** Snapshot of everything screens and the debug view observe from [ReplicaStore]. */
data class ReplicaState(
    /** Whose replica this is, so nothing still running for the workspace before can write into it. */
    val key: ReplicaKey? = null,
    val ready: Boolean = false,
    /** Confirmed server state in log order. */
    val base: Replica = Replica.EMPTY,
    /** Events a write answered with and the stream has yet to bring. They show, and do not move the cursor. */
    val held: List<LogEvent> = emptyList(),
    /** [told] with the optimistic writes that are not over applied: what screens render. */
    val view: Replica = Replica.EMPTY,
    val overlays: List<Overlay> = emptyList(),
    /** What agents do now, as the stream last said. Each entry runs out by itself, also while there is no stream. */
    val activities: List<AgentActivity> = emptyList(),
    val connection: ConnectionState = ConnectionState.Offline,
    val lastError: String? = null,
    val simulatedOffline: Boolean = false,
    val snapshotCount: Int = 0,
    val lastStartSource: StartSource? = null,
    val lastLoadMs: Long? = null,
    val lastSaveMs: Long? = null,
    /** The open stream has been quiet for [SETTLE_MS]: its replay is over. */
    val settled: Boolean = false,
) {
    val seq: Long get() = base.seq

    /** Everything the server told, by the log or by an answer. */
    val told: Replica get() = if (held.isEmpty()) base else applyEvents(base, held)

    val isOffline: Boolean get() = connection == ConnectionState.Offline

    /** Whether what the server had on connect is in: until then an unknown id may just not be here yet. */
    val caughtUp: Boolean get() = connection == ConnectionState.Live && settled

    /** Why writes are currently disabled, or null when live and ready to write. */
    val writeRefusedReason: String?
        get() = when {
            simulatedOffline || connection == ConnectionState.Offline -> OFFLINE_WRITE_REASON
            connection == ConnectionState.Connecting -> CONNECTING_WRITE_REASON
            else -> null
        }

    /** [writeRefusedReason] as a page under the shell says it: offline, the bar on top already does. */
    val pageWriteNote: String?
        get() = writeRefusedReason.takeUnless { isOffline }
}

/**
 * One workspace, for writes that can outlive it on screen (an Undo tapped after a switch): they still go
 * there, show nothing in the workspace on screen and wait for nothing from it.
 */
class WorkspacePin(val key: ReplicaKey, val slug: String?)

/** REST operations [ReplicaStore] needs for sync and history loading. */
interface ReplicaBackend {
    suspend fun snapshot(credentials: Credentials): Snapshot
    suspend fun me(credentials: Credentials)
    suspend fun issueHistory(credentials: Credentials, key: String): List<LogEvent>
}

class ApiReplicaBackend(private val api: ZirkularApi) : ReplicaBackend {
    override suspend fun snapshot(credentials: Credentials): Snapshot = api.snapshot(credentials)
    override suspend fun me(credentials: Credentials) {
        api.me(credentials)
    }

    override suspend fun issueHistory(credentials: Credentials, key: String): List<LogEvent> =
        api.issueDetail(credentials, key).history
}

private data class SyncControl(
    val session: StoredSession? = null,
    val foreground: Boolean = true,
    val simulatedOffline: Boolean = false,
    val skipCacheOnce: Boolean = false,
    val generation: Long = 0,
)

private class ForceSnapshotException(val failedSeq: Long?) : CancellationException("force fresh snapshot")

/**
 * Owns the phone's local replica and live sync loop:
 * - Starts from [ReplicaCache] immediately when valid, else fetches `GET /api/snapshot`.
 * - Follows `GET /api/sync?after=<seq>` with exponential backoff (1 s → 15 s, reset on open).
 * - Unknown event kinds, malformed frames, or reducer failures drop the cache and take a fresh snapshot.
 * - The stream carries every workspace of the member; [route] keeps the open one's events, and tells
 *   [onAccountChanged] when where the member is, or as what, may have changed.
 * - Pauses the stream in the background (flushing any pending save) and resumes with `after=` on return.
 * - Exposes [catchUp] for manual retries and future push/background wake (ZIR-90).
 */
class ReplicaStore(
    private val backend: ReplicaBackend,
    private val stream: SyncStream,
    private val cache: ReplicaCache,
    internal val scope: CoroutineScope,
    initialForeground: Boolean = true,
    private val retryMinMs: Long = DEFAULT_RETRY_MIN_MS,
    private val retryMaxMs: Long = DEFAULT_RETRY_MAX_MS,
    private val saveDebounceMs: Long = DEFAULT_SAVE_DEBOUNCE_MS,
    private val bgCatchUpIdleMs: Long = DEFAULT_BG_CATCHUP_IDLE_MS,
    private val openWaitMs: Long = OPEN_WAIT_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onLog: (String) -> Unit = {},
    /** Asks the server again which workspaces the member is in; the answer comes back through [start]. */
    private val onAccountChanged: () -> Unit = {},
) {
    private val _state = MutableStateFlow(ReplicaState())
    val state: StateFlow<ReplicaState> = _state.asStateFlow()

    private val _logEvents = MutableSharedFlow<List<LogEvent>>(extraBufferCapacity = 64)

    /** Confirmed batches of the open workspace as they arrive from the log (for screens like Inbox that watch events beside the replica). */
    val logEvents: SharedFlow<List<LogEvent>> = _logEvents.asSharedFlow()

    private val _allEvents = MutableSharedFlow<List<LogEvent>>(extraBufferCapacity = 64)

    /** The same with every workspace's events in it. */
    val allEvents: SharedFlow<List<LogEvent>> = _allEvents.asSharedFlow()

    private val control = MutableStateFlow(SyncControl(foreground = initialForeground))
    private val saveMutex = Mutex()
    private val bgCatchUpMutex = Mutex()
    private val overlayIds = AtomicLong(0)
    private val turns = Turns(scope)

    /** Asks the sync loop to read the snapshot again. */
    private val snapshotWanted = Channel<Unit>(Channel.CONFLATED)
    private var saveJob: Job? = null
    private var dirtySave = false

    @Volatile
    private var loadedKey: ReplicaKey? = null

    /** What the stream has said about the workspaces since [start], ahead of the session's own list. */
    @Volatile
    private var place: Place? = null

    init {
        scope.launch {
            // A session that only learnt something (a new slug, another role) goes on with the same stream.
            control.distinctUntilChangedBy { it.copy(session = null) }.collectLatest { ctrl ->
                runSyncLoop(ctrl)
            }
        }
    }

    /** Current signed-in session, or null while signed out. */
    fun activeSession(): StoredSession? = control.value.session

    /** Current credentials, or null while signed out. */
    fun activeCredentials(): Credentials? = control.value.session?.credentials

    /**
     * Starts syncing the workspace that is open in [session]. For the one already followed it only takes
     * over what changed about it; for another, the replica left behind is saved and this one starts empty.
     */
    fun start(session: StoredSession) {
        val current = control.value.session
        if (current != null && current.token == session.token && current.replicaKey == session.replicaKey) {
            place = session.place()
            control.update { it.copy(session = session) }
            return
        }
        saveLeftBehind(session)
        loadedKey = null
        place = session.place()
        val simulated = control.value.simulatedOffline
        _state.value = ReplicaState(
            key = session.replicaKey,
            connection = if (simulated) ConnectionState.Offline else ConnectionState.Connecting,
            lastError = if (simulated) SIMULATED_OFFLINE_ERROR else null,
            simulatedOffline = simulated,
        )
        control.update {
            it.copy(
                session = session,
                skipCacheOnce = false,
                generation = it.generation + 1,
            )
        }
    }

    /** Stops syncing and clears in-memory state (leaving cache on disk). */
    fun stop() {
        cancelPendingSave()
        loadedKey = null
        control.update { it.copy(session = null, skipCacheOnce = false, generation = it.generation + 1) }
        _state.value = ReplicaState(simulatedOffline = control.value.simulatedOffline)
    }

    /** Stops syncing and deletes the persisted cache (called on sign out or 401). */
    suspend fun wipe() {
        stop()
        cache.clear()
    }

    /** Pauses the SSE stream in the background (flushing any pending save) and resumes on return. */
    fun setForeground(foreground: Boolean) {
        val previous = control.value.foreground
        if (previous == foreground) return
        if (!foreground) {
            scope.launch { flushSaveNow() }
        }
        control.update { it.copy(foreground = foreground) }
    }

    /** Debug control: drops the on-disk cache and reloads from a fresh snapshot. */
    suspend fun dropCache() {
        cancelPendingSave()
        cache.clear()
        val session = control.value.session
        val simulated = control.value.simulatedOffline
        loadedKey = session?.replicaKey
        _state.update {
            ReplicaState(
                key = session?.replicaKey,
                connection = if (simulated || session == null) ConnectionState.Offline else ConnectionState.Connecting,
                lastError = if (simulated) SIMULATED_OFFLINE_ERROR else null,
                simulatedOffline = simulated,
                snapshotCount = it.snapshotCount,
            )
        }
        if (session != null) {
            control.update { it.copy(skipCacheOnce = true, generation = it.generation + 1) }
        }
    }

    /** Debug control: forces the engine offline without stopping the server, or reconnects from the cursor. */
    fun setSimulatedOffline(offline: Boolean) {
        if (control.value.simulatedOffline == offline) return
        if (offline) {
            _state.update {
                it.copy(
                    connection = ConnectionState.Offline,
                    lastError = SIMULATED_OFFLINE_ERROR,
                    simulatedOffline = true,
                )
            }
        } else {
            _state.update {
                it.copy(
                    connection = if (control.value.session != null && control.value.foreground) {
                        ConnectionState.Connecting
                    } else {
                        ConnectionState.Offline
                    },
                    lastError = null,
                    simulatedOffline = false,
                )
            }
        }
        control.update { it.copy(simulatedOffline = offline, generation = it.generation + 1) }
    }

    /**
     * Catches the replica up with the server.
     * - In the foreground: immediately cancels any backoff sleep and reconnects (or returns true if already live and past [minSeq]).
     * - In the background (e.g. a push wake in ZIR-90): opens a one-shot catch-up against `/api/sync?after=<seq>` (or `/api/snapshot`
     *   if uncached), persists the updated replica immediately, and closes the stream without keeping a background service alive.
     */
    suspend fun catchUp(minSeq: Long? = null, timeoutMs: Long = DEFAULT_CATCHUP_TIMEOUT_MS): Boolean {
        val ctrl = control.value
        val session = ctrl.session ?: return false
        if (ctrl.simulatedOffline) return false

        val current = _state.value
        if (current.ready && current.connection == ConnectionState.Live && (minSeq == null || current.seq >= minSeq)) {
            return true
        }

        if (ctrl.foreground) {
            if (current.connection != ConnectionState.Live) {
                _state.update { it.copy(connection = ConnectionState.Connecting, lastError = null) }
                control.update { it.copy(generation = it.generation + 1) }
            }
            return withTimeoutOrNull(timeoutMs) {
                state.first { s ->
                    s.ready && s.connection == ConnectionState.Live && (minSeq == null || s.seq >= minSeq)
                }
                true
            } ?: false
        }

        return catchUpInBackground(session, minSeq, timeoutMs)
    }

    /** Fetches an issue's history (`GET /api/issues/{key}`) and folds it into the replica. */
    suspend fun loadHistory(key: String): Boolean {
        val session = activeSession() ?: return false
        if (control.value.simulatedOffline) return false
        return try {
            val history = backend.issueHistory(session.credentials, key)
            updateBase(session.replicaKey) { mergeHistory(it, key, history) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Optimistic write: refuses at once when offline, otherwise shows [local] and sends it when its turn comes (see
     * [Turns]). Returns when the server accepted it. The local copy stays until the log has brought the write, however
     * long that takes. On any failure it is dropped, and the result has the server's error message.
     *
     * [names] is what the write is about and [local] does not say: the neighbours of a drop.
     *
     * [at] is for a write that belongs to one workspace whatever is on screen: see [WorkspacePin].
     */
    suspend fun <T> commit(
        local: List<LogEvent>,
        names: List<String> = emptyList(),
        at: WorkspacePin? = null,
        send: suspend (Credentials) -> WrittenOutcome<T>,
    ): WriteResult<T> = write(null, local, names, at, send)

    /**
     * Shows [local] now and sends it after [first]: an Undo goes out after the write it takes back. When [first] was
     * refused there is nothing to take back, so the local copy goes and nothing is sent. One with no answer in time may
     * be in, so the Undo goes out.
     */
    suspend fun <T> commitAfter(
        first: suspend () -> WriteResult<*>,
        local: List<LogEvent>,
        names: List<String> = emptyList(),
        at: WorkspacePin? = null,
        send: suspend (Credentials) -> WrittenOutcome<T>,
    ): WriteResult<T> = write(first, local, names, at, send)

    private suspend fun <T> write(
        first: (suspend () -> WriteResult<*>)?,
        local: List<LogEvent>,
        names: List<String>,
        at: WorkspacePin?,
        send: suspend (Credentials) -> WrittenOutcome<T>,
    ): WriteResult<T> {
        val refusal = writeRefusal(at)
        if (refusal != null) return WriteResult.Refused(refusal, offline = true)
        // Taken now, not when its turn comes: a write belongs to the workspace it was made in.
        val creds = credentials(at) ?: return WriteResult.Refused("Not signed in", offline = false)
        val there = at ?: _state.value.key?.let { WorkspacePin(it, creds.workspace) }
        // Comments are only added, and nothing else says what they say: they neither wait nor are waited for.
        val things = local.filter { it.kind != Kind.COMMENT_CREATED }.flatMap(::subjectsOf) + names
        val guess = local.find { it.kind == Kind.ISSUE_CREATED }?.issueKey
        val id = overlayIds.incrementAndGet()
        return turns.take(things.mapTo(mutableSetOf()) { About(there?.key, it) }, guess?.let { About(there?.key, it) }) { turn, earlier ->
            val staged = overlay(id, local, there)
            if (staged.events.isNotEmpty()) updateOverlays { it + staged }
            try {
                val prior = awaitTurn(earlier, first)
                val refused = prior as? WriteResult.Refused ?: earlier.firstNotNullOfOrNull { it.refusalFor(turn) }?.let { WriteResult.Refused(it) }
                if (refused != null) drop(id)
                // Its workspace may have a new name by now.
                refused ?: turn.run { transmit(id, creds.copy(workspace = credentials(there)?.workspace ?: creds.workspace), there, turn, send) }
            } catch (e: CancellationException) {
                drop(id)
                throw e
            } catch (e: ApiException) {
                drop(id)
                WriteResult.Refused(e.message ?: "Request failed", offline = false, code = e.code)
            } catch (e: UnreachableException) {
                drop(id)
                WriteResult.Refused(e.message ?: OFFLINE_WRITE_REASON, offline = true)
            } catch (e: Throwable) {
                drop(id)
                WriteResult.Refused(e.message ?: "Something went wrong", offline = false)
            }
        }
    }

    private suspend fun <T> transmit(
        id: Long,
        creds: Credentials,
        there: WorkspacePin?,
        turn: Turns.Turn,
        send: suspend (Credentials) -> WrittenOutcome<T>,
    ): WriteResult<T> {
        _state.update { s -> s.changed(id) { it.copy(since = s.newest()) } }
        val snapshots = _state.value.snapshotCount
        val outcome = send(creds)
        val own = outcome.events.mapTo(mutableSetOf()) { it.seq }
        outcome.events.find { it.kind == Kind.ISSUE_CREATED }?.issueKey?.let(turn::gave)
        when {
            outcome.showsEvents && shows(there) -> receiveAnswer(id, outcome.events)
            own.isNotEmpty() -> _state.update { s -> s.changed(id) { it.copy(own = own, confirmedSeq = own.max()) } }
            else -> {
                _state.update { s -> s.changed(id) { it.copy(delivered = outcome.delivered, unwritten = outcome.unwritten) } }
                // Its event may lie under a snapshot that came meanwhile, and then the stream never brings it.
                val state = _state.value
                if (state.snapshotCount != snapshots && state.overlays.any { it.id == id }) snapshotWanted.trySend(Unit)
            }
        }
        return WriteResult.Ok(outcome.value, outcome.events)
    }

    /** Shows the events the write [id] answered with in place of its local copy, and holds them until the stream reaches them. */
    private fun receiveAnswer(id: Long, events: List<LogEvent>) = _state.update { s ->
        // What this app cannot reduce is for the snapshot that the same event makes the stream take.
        val known = events.takeIf { all -> all.all { isKnownKind(it.kind) } && runCatching { applyEvents(s.told, all) }.isSuccess }.orEmpty()
        s.copy(
            held = (s.held + known).distinctBy { it.seq }.sortedBy { it.seq },
            overlays = s.overlays.find { it.id == id }?.let { retire(s.overlays, it, known.mapTo(mutableSetOf()) { e -> e.seq }) } ?: s.overlays,
        ).shown()
    }

    /** Whether the replica on screen is the one [at] writes to. */
    fun shows(at: WorkspacePin?, state: ReplicaState = _state.value): Boolean = at == null || state.key == at.key

    /** What a write at [at] signs in with: the workspace's slug as the session knows it now, so a new name is no matter. */
    fun credentials(at: WorkspacePin?): Credentials? {
        val session = activeSession() ?: return null
        if (at == null) return session.credentials
        if (session.server != at.key.server) return null
        val slug = session.workspaces.find { it.id == at.key.workspaceId }?.slug ?: at.slug
        return session.credentials.copy(workspace = slug)
    }

    /** The local events of a write. None for a workspace that is not on screen: keys repeat between workspaces. */
    private fun overlay(id: Long, local: List<LogEvent>, at: WorkspacePin?) =
        Overlay(id, if (shows(at)) local.map { it.copy(seq = LOCAL_SEQ) } else emptyList(), confirmedSeq = null)

    private fun ReplicaState.changed(id: Long, to: (Overlay) -> Overlay) =
        copy(overlays = overlays.map { if (it.id == id) to(it) else it }).shown()

    /** The newest event any answer or the stream told of: what is sent now comes after it in the log. */
    private fun ReplicaState.newest() = overlays.maxOfOrNull { it.confirmedSeq ?: 0L }.let { maxOf(it ?: 0L, told.seq) }

    /** Takes a write the server refused off the screen. */
    private fun drop(id: Long) = updateOverlays { list -> list.filterNot { it.id == id } }

    /**
     * Why [commit] refuses at once, or null. In the background the stream is paused, not down, so a write
     * (a home-screen widget's tap) goes to the server and fails there if the network does.
     */
    private fun writeRefusal(at: WorkspacePin?): String? {
        val ctrl = control.value
        // The stream is another workspace's then, and says nothing about this one.
        if (!shows(at) && !ctrl.simulatedOffline) return null
        if (!ctrl.foreground && !ctrl.simulatedOffline && ctrl.session != null) return null
        return _state.value.writeRefusedReason
    }

    /** Waits until [ReplicaState.base] satisfies [predicate], for a page that opens what a write made, bounded by [openWaitMs]. */
    suspend fun awaitBase(at: WorkspacePin? = null, predicate: (Replica) -> Boolean) {
        fun done(state: ReplicaState) = !shows(at, state) || predicate(state.base)
        if (done(_state.value)) return
        withTimeoutOrNull(openWaitMs) {
            state.first(::done)
        }
    }

    /** Current time from this store's clock (used by optimistic event builders). */
    fun now(): Long = clock()

    /** Changes the writes on screen, and takes off what is over. */
    internal fun updateOverlays(transform: (List<Overlay>) -> List<Overlay>) {
        _state.update { it.copy(overlays = transform(it.overlays)).shown() }
    }

    /** Takes off what a [Delivered] says is over by now, for one that also goes by something outside the log. */
    fun resettle() = updateOverlays { it }

    private suspend fun runSyncLoop(ctrl: SyncControl) {
        val session = ctrl.session ?: return
        val key = session.replicaKey

        // Hydrate from cache once per workspace unless dropCache() explicitly asked for a fresh snapshot.
        if (loadedKey != key && !ctrl.skipCacheOnce) {
            val start = clock()
            val cached = cache.load(key)
            val elapsed = (clock() - start).coerceAtLeast(0)
            loadedKey = key
            if (cached != null) {
                onLog("hydrate=cache ms=$elapsed seq=${cached.seq} issues=${cached.issues.size} comments=${cached.comments.values.sumOf { it.size }}")
                updateIf(key) { s ->
                    s.copy(ready = true, base = cached, lastStartSource = StartSource.Cache, lastLoadMs = elapsed).shown()
                }
            }
        }

        if (ctrl.simulatedOffline) {
            updateIf(key) {
                it.copy(
                    connection = ConnectionState.Offline,
                    lastError = SIMULATED_OFFLINE_ERROR,
                    simulatedOffline = true,
                )
            }
            return
        }

        if (!ctrl.foreground) {
            // Stream is paused while backgrounded; keep existing data visible for instant resume.
            if (_state.value.connection == ConnectionState.Live || _state.value.connection == ConnectionState.Connecting) {
                updateIf(key) { it.copy(connection = ConnectionState.Offline) }
            }
            return
        }

        var backoff = retryMinMs
        var firstAttempt = true

        while (coroutineContext.isActive) {
            if (!_state.value.ready) {
                if (firstAttempt) {
                    updateIf(key) { it.copy(connection = ConnectionState.Connecting, lastError = null) }
                }
                when (val outcome = fetchAndApplySnapshot(session, isInitial = _state.value.lastStartSource == null)) {
                    SnapshotOutcome.Ok -> {
                        backoff = retryMinMs
                    }
                    is SnapshotOutcome.Unauthorized -> {
                        updateIf(key) { it.copy(connection = ConnectionState.Offline, lastError = outcome.message) }
                        return
                    }
                    is SnapshotOutcome.Failed -> {
                        firstAttempt = false
                        updateIf(key) { it.copy(connection = ConnectionState.Offline, lastError = outcome.message) }
                        delay(backoff)
                        backoff = nextBackoff(backoff)
                        continue
                    }
                }
            }

            if (firstAttempt) {
                updateIf(key) { it.copy(connection = ConnectionState.Connecting, lastError = null) }
            }

            var wasLive = false
            var dropError: String? = null
            var forceSnapshot: ForceSnapshotException? = null

            try {
                coroutineScope {
                    val again = launch {
                        snapshotWanted.receive()
                        this@coroutineScope.cancel(ForceSnapshotException(failedSeq = null))
                    }
                    var settle: Job? = null
                    fun awaitQuiet() {
                        settle?.cancel()
                        settle = launch {
                            delay(SETTLE_MS)
                            updateIf(key) { it.copy(settled = true) }
                        }
                    }
                    try {
                        stream.follow(session.credentials, after = _state.value.base.seq).collect { item ->
                            when (item) {
                                StreamItem.Opened -> {
                                    wasLive = true
                                    firstAttempt = false
                                    backoff = retryMinMs
                                    updateIf(key) { it.copy(connection = ConnectionState.Live, lastError = null, settled = false) }
                                    awaitQuiet()
                                }
                                is StreamItem.Events -> {
                                    if (!_state.value.settled) awaitQuiet()
                                    applyIncomingBatch(key, item.events)
                                }
                                is StreamItem.Activities -> updateIf(key) { it.copy(activities = item.all) }
                                is StreamItem.Malformed -> {
                                    throw ForceSnapshotException(failedSeq = null)
                                }
                            }
                        }
                    } finally {
                        settle?.cancel()
                        again.cancel()
                    }
                }
                // Stream closed cleanly (EOF) — reconnect after backoff.
                dropError = "Sync stream closed"
            } catch (e: ForceSnapshotException) {
                forceSnapshot = e
            } catch (e: ApiException) {
                if (e.unauthorized) {
                    updateIf(key) { it.copy(connection = ConnectionState.Offline, lastError = e.message) }
                    return
                }
                dropError = e.message
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                dropError = e.message ?: "The server can't be reached"
            }

            if (forceSnapshot != null) {
                cache.drop(key)
                updateIf(key) { it.copy(connection = ConnectionState.Connecting, lastError = null) }
                when (val outcome = fetchAndApplySnapshot(session, isInitial = false)) {
                    SnapshotOutcome.Ok -> {
                        backoff = retryMinMs
                        val failedSeq = forceSnapshot.failedSeq
                        if (failedSeq != null && _state.value.base.seq < failedSeq) {
                            // Defensive: if a server snapshot lags behind the unparseable event, avoid a hot loop.
                            delay(backoff)
                            backoff = nextBackoff(backoff)
                        }
                    }
                    is SnapshotOutcome.Unauthorized -> {
                        updateIf(key) { it.copy(connection = ConnectionState.Offline, lastError = outcome.message) }
                        return
                    }
                    is SnapshotOutcome.Failed -> {
                        firstAttempt = false
                        updateIf(key) { it.copy(connection = ConnectionState.Offline, lastError = outcome.message) }
                        delay(backoff)
                        backoff = nextBackoff(backoff)
                    }
                }
                continue
            }

            firstAttempt = false
            updateIf(key) { it.copy(connection = ConnectionState.Offline, lastError = dropError) }
            if (wasLive) {
                // Ask /api/me after a live drop so a revoked device hits 401 -> Connect without waiting for backoff.
                scope.launch {
                    try {
                        backend.me(session.credentials)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // A 401 already ran onUnauthorized; any other error will retry on backoff.
                    }
                }
            }
            delay(backoff)
            backoff = nextBackoff(backoff)
        }
    }

    private suspend fun catchUpInBackground(session: StoredSession, minSeq: Long?, timeoutMs: Long): Boolean =
        bgCatchUpMutex.withLock {
            val key = session.replicaKey
            if (!_state.value.ready) {
                val cached = cache.load(key)
                if (cached != null) {
                    loadedKey = key
                    updateIf(key) { s ->
                        s.copy(ready = true, base = cached, lastStartSource = StartSource.Cache).shown()
                    }
                } else {
                    when (fetchAndApplySnapshot(session, isInitial = true)) {
                        SnapshotOutcome.Ok -> Unit
                        else -> return@withLock false
                    }
                }
            }

            if (minSeq != null && _state.value.base.seq >= minSeq) {
                flushSaveNow()
                return@withLock true
            }

            var forceSnapshot = false
            var ok = false
            try {
                withTimeout(timeoutMs) {
                    var idleJob: Job? = null
                    val collector = coroutineContext[Job]
                    fun resetIdle() {
                        idleJob?.cancel()
                        idleJob = scope.launch {
                            delay(bgCatchUpIdleMs)
                            collector?.cancel(CaughtUpIdleException())
                        }
                    }
                    try {
                        stream.follow(session.credentials, after = _state.value.base.seq).collect { item ->
                            when (item) {
                                StreamItem.Opened -> {
                                    ok = true
                                    resetIdle()
                                }
                                is StreamItem.Events -> {
                                    applyIncomingBatch(key, item.events)
                                    if (minSeq != null && _state.value.base.seq >= minSeq) {
                                        idleJob?.cancel()
                                        throw CaughtUpIdleException()
                                    }
                                    resetIdle()
                                }
                                is StreamItem.Activities -> Unit // nobody is looking
                                is StreamItem.Malformed -> {
                                    idleJob?.cancel()
                                    throw ForceSnapshotException(failedSeq = null)
                                }
                            }
                        }
                    } finally {
                        idleJob?.cancel()
                    }
                }
            } catch (_: CaughtUpIdleException) {
                ok = true
            } catch (_: ForceSnapshotException) {
                forceSnapshot = true
            } catch (_: TimeoutCancellationException) {
                ok = minSeq == null || _state.value.base.seq >= minSeq
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                return@withLock false
            }

            if (forceSnapshot) {
                cache.drop(key)
                ok = fetchAndApplySnapshot(session, isInitial = false) is SnapshotOutcome.Ok
            }
            flushSaveNow()
            ok && (minSeq == null || _state.value.base.seq >= minSeq)
        }

    private class CaughtUpIdleException : CancellationException("background catch-up idle")

    private sealed interface SnapshotOutcome {
        data object Ok : SnapshotOutcome
        data class Unauthorized(val message: String) : SnapshotOutcome
        data class Failed(val message: String) : SnapshotOutcome
    }

    private suspend fun fetchAndApplySnapshot(session: StoredSession, isInitial: Boolean): SnapshotOutcome {
        val start = clock()
        val key = session.replicaKey
        // The slug may have changed since the loop started.
        val latest = control.value.session?.takeIf { it.replicaKey == key } ?: session
        return try {
            // What the server had written before the read is in it, also when it named no event the stream would bring now.
            val written = _state.value.awaited().mapTo(mutableSetOf()) { it.id }
            val snap = backend.snapshot(latest.credentials)
            if (key.workspaceId == null && snap.workspaces.isNotEmpty()) onAccountChanged()
            val base = fromSnapshot(snap)
            val elapsed = (clock() - start).coerceAtLeast(0)
            onLog("hydrate=snapshot initial=$isInitial ms=$elapsed seq=${base.seq} issues=${base.issues.size} comments=${base.comments.values.sumOf { it.size }}")
            updateIf(key) { s ->
                s.copy(
                    ready = true,
                    base = base,
                    overlays = s.overlays.filterNot { it.id in written },
                    lastError = null,
                    snapshotCount = s.snapshotCount + 1,
                    lastStartSource = if (isInitial && s.lastStartSource == null) StartSource.Snapshot else s.lastStartSource,
                    lastLoadMs = if (isInitial) elapsed else s.lastLoadMs,
                ).shown()
            }
            scheduleSave()
            // Accepted while it was read: the snapshot may have it or not, and the next one has.
            if (_state.value.awaited().isNotEmpty()) snapshotWanted.trySend(Unit)
            SnapshotOutcome.Ok
        } catch (e: ApiException) {
            if (e.unauthorized) {
                SnapshotOutcome.Unauthorized(e.message ?: "Unauthorized")
            } else {
                // The workspace is gone, or the member is no longer in it: the account says where they are now.
                if (e.status == HTTP_NOT_FOUND) onAccountChanged()
                SnapshotOutcome.Failed(e.message ?: "Could not load snapshot")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SnapshotOutcome.Failed(e.message ?: "The server can't be reached")
        }
    }

    /**
     * Reduces [events] onto [ReplicaState.base]. If any event has an unknown kind or fails reduction
     * (missing required field, serialization mismatch), throws [ForceSnapshotException] without
     * advancing [ReplicaState.base] so the caller drops the cache and loads a fresh snapshot. The same
     * when [route] says the batch brings what its events do not carry. An event of another workspace
     * only moves the cursor.
     */
    private fun applyIncomingBatch(key: ReplicaKey, events: List<LogEvent>) {
        val current = _state.value
        val here = place
        if (events.isEmpty() || current.key != key || here == null) return
        _allEvents.tryEmit(events)
        val unknown = events.firstOrNull { !isKnownKind(it.kind) }
        if (unknown != null) throw ForceSnapshotException(failedSeq = unknown.seq)

        val last = events.maxOf { it.seq }
        val routed = route(events, here.copy(known = current.base.members.keys))
        place = routed.place
        if (routed.accountChanged) onAccountChanged()
        if (routed.reload) {
            _logEvents.tryEmit(routed.own)
            throw ForceSnapshotException(failedSeq = last)
        }

        fun reduced(base: Replica): Replica = try {
            applyEvents(base, routed.own).let { if (last > it.seq) it.copy(seq = last) else it }
        } catch (_: Throwable) {
            throw ForceSnapshotException(failedSeq = last)
        }
        val currentBase = current.base
        val nextBase = reduced(currentBase)

        updateIf(key) { s ->
            val recomputed = if (s.base === currentBase) nextBase else reduced(s.base)
            s.copy(base = recomputed, overlays = noteSeen(s.overlays, routed.own)).shown()
        }
        scheduleSave()
        if (routed.own.isNotEmpty()) _logEvents.tryEmit(routed.own)
    }

    /** Changes the state unless it has become another workspace's since. */
    private inline fun updateIf(key: ReplicaKey, transform: (ReplicaState) -> ReplicaState) =
        _state.update { if (it.key == key) transform(it) else it }

    private fun updateBase(key: ReplicaKey, transform: (Replica) -> Replica) {
        updateIf(key) { it.copy(base = transform(it.base)).shown() }
        scheduleSave()
    }

    private fun scheduleSave() {
        dirtySave = true
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(saveDebounceMs)
            flushSaveNow()
        }
    }

    private fun cancelPendingSave() {
        dirtySave = false
        saveJob?.cancel()
        saveJob = null
    }

    /** Keeps what the workspace being left has not written to disk yet, so going back finds it. */
    private fun saveLeftBehind(next: StoredSession) {
        val left = _state.value
        val pending = dirtySave
        cancelPendingSave()
        val key = left.key ?: return
        if (pending && left.ready && key.server == next.server && key.memberId == next.member.id) {
            scope.launch { cache.save(key, left.base) }
        }
    }

    /** Persists the current confirmed replica immediately if dirty (called on debounce or backgrounding). */
    suspend fun flushSaveNow() {
        saveMutex.withLock {
            if (!dirtySave) return
            val snapshot = _state.value
            val key = snapshot.key ?: return
            if (!snapshot.ready) return
            dirtySave = false
            val start = clock()
            cache.save(key, snapshot.base)
            val elapsed = (clock() - start).coerceAtLeast(0)
            onLog("cache_save ms=$elapsed seq=${snapshot.base.seq} issues=${snapshot.base.issues.size}")
            _state.update { it.copy(lastSaveMs = elapsed) }
        }
    }

    private fun nextBackoff(current: Long): Long = (current * 2).coerceAtMost(retryMaxMs)



    private fun StoredSession.place() = Place(open = workspace, all = workspaces, me = member.id)

    companion object {
        const val DEFAULT_RETRY_MIN_MS = 1_000L
        const val DEFAULT_RETRY_MAX_MS = 15_000L
        const val DEFAULT_SAVE_DEBOUNCE_MS = 400L
        const val DEFAULT_BG_CATCHUP_IDLE_MS = 500L
        const val DEFAULT_CATCHUP_TIMEOUT_MS = 10_000L

        /** How long a page waits for what it opens. It takes nothing off the screen. */
        const val OPEN_WAIT_MS = 8_000L
        const val SIMULATED_OFFLINE_ERROR = "Offline (simulated)"
        private const val HTTP_NOT_FOUND = 404

        /** What the server told, and over it the writes that are not over. */
        private fun ReplicaState.shown(): ReplicaState {
            val ahead = copy(held = held.filter { it.seq > base.seq })
            val told = ahead.told
            val left = settle(overlays, told, base.seq)
            return ahead.copy(overlays = left, view = uncovered(told, left).flatten().fold(told, ::applyLocal))
        }

        /** The writes the server has made and named no event of, and the log has yet to bring. */
        private fun ReplicaState.awaited() = overlays.filter { it.delivered != null && !it.unwritten }
    }
}
