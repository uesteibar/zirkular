package com.uesteibar.zirkular.session

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.WorkspaceWaiting
import com.uesteibar.zirkular.replica.HeldAnswers
import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.UNDO_WINDOW_MS
import com.uesteibar.zirkular.replica.isCountCue
import com.uesteibar.zirkular.replica.requestId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Events come in bursts: one question covers them. */
const val WAITING_REFETCH_MS = 300L

/** When a held answer is over even if the log never told of it: past the server's hold (`HOLD_MS` in `src/apply/queue.rs`). */
const val HELD_ANSWER_MS = UNDO_WINDOW_MS + 3_000L

/**
 * How much waits in each workspace of the member (`GET /api/me/workspaces`). The replica holds the
 * open workspace alone, so the numbers of the others are asked of the server, again whenever the
 * stream says one may have changed. The server counts a request as pending until it writes the answer
 * it holds for the Undo, so the ones answered here are left out until then.
 */
class WaitingStore(
    private val fetch: suspend (Credentials) -> List<WorkspaceWaiting>,
    private val scope: CoroutineScope,
) : HeldAnswers {
    private class Held(val workspace: String, val expiry: Job)
    private val _state = MutableStateFlow<List<WorkspaceWaiting>>(emptyList())
    val state: StateFlow<List<WorkspaceWaiting>> = _state.asStateFlow()

    private val asks = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var session: StoredSession? = null
    private val held = ConcurrentHashMap<String, Held>()

    override fun answerHeld(request: String, workspace: String) {
        val expiry = scope.launch {
            delay(HELD_ANSWER_MS)
            answerTakenBack(request)
        }
        held.put(request, Held(workspace, expiry))?.expiry?.cancel()
    }

    override fun answerTakenBack(request: String) {
        val gone = held.remove(request) ?: return
        gone.expiry.cancel()
        if (gone.workspace != session?.workspace?.slug) asks.trySend(Unit)
    }

    fun follow(sessions: Flow<StoredSession?>, live: Flow<Boolean>, events: Flow<List<LogEvent>>) {
        scope.launch {
            sessions.distinctUntilChanged { a, b -> a?.token == b?.token && a?.workspace?.id == b?.workspace?.id }
                .collect(::opened)
        }
        scope.launch { live.distinctUntilChanged().collect { if (it) asks.trySend(Unit) } }
        scope.launch {
            events.collect { batch ->
                batch.filter { it.kind == Kind.REQUEST_ANSWERED }.forEach { answerTakenBack(it.requestId) }
                if (batch.any { isCountCue(it, session?.workspace) }) asks.trySend(Unit)
            }
        }
        scope.launch {
            asks.consumeAsFlow().collectLatest {
                delay(WAITING_REFETCH_MS)
                load()
            }
        }
    }

    private fun opened(next: StoredSession?) {
        val left = session
        session = next
        if (next == null || next.token != left?.token) {
            _state.value = emptyList()
            held.values.forEach { it.expiry.cancel() }
            held.clear()
        } else {
            // Its number is from before it was open, and what was read there since is not in it.
            _state.update { all -> all.filter { it.slug != left.workspace?.slug } }
        }
        if (next != null) asks.trySend(Unit)
    }

    private suspend fun load() {
        val asked = session ?: return
        try {
            val waiting = fetch(asked.credentials)
            if (session?.token == asked.token) _state.value = waiting.map(::withoutHeld)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next event, or the stream coming back, asks again.
        }
    }

    private fun withoutHeld(row: WorkspaceWaiting): WorkspaceWaiting {
        val answered = held.values.count { it.workspace == row.slug }
        return if (answered == 0) row else row.copy(pending = (row.pending - answered).coerceAtLeast(0))
    }
}

/** The workspaces other than [open] with something new, in the server's order. */
fun elsewhere(waiting: List<WorkspaceWaiting>, open: Workspace?): List<WorkspaceWaiting> =
    waiting.filter { it.slug != open?.slug && it.count > 0 }
