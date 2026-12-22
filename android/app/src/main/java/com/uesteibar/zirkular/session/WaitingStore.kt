package com.uesteibar.zirkular.session

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.WorkspaceWaiting
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.isCountCue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Events come in bursts: one question covers them. */
const val WAITING_REFETCH_MS = 300L

/**
 * How much waits in each workspace of the member (`GET /api/me/workspaces`). The replica holds the
 * open workspace alone, so the numbers of the others are asked of the server, again whenever the
 * stream says one may have changed.
 */
class WaitingStore(
    private val fetch: suspend (Credentials) -> List<WorkspaceWaiting>,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<List<WorkspaceWaiting>>(emptyList())
    val state: StateFlow<List<WorkspaceWaiting>> = _state.asStateFlow()

    private val asks = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var session: StoredSession? = null

    fun follow(sessions: Flow<StoredSession?>, live: Flow<Boolean>, events: Flow<List<LogEvent>>) {
        scope.launch {
            sessions.distinctUntilChanged { a, b -> a?.token == b?.token && a?.workspace?.id == b?.workspace?.id }
                .collect(::opened)
        }
        scope.launch { live.distinctUntilChanged().collect { if (it) asks.trySend(Unit) } }
        scope.launch {
            events.map { batch -> batch.any { isCountCue(it, session?.workspace) } }.collect { if (it) asks.trySend(Unit) }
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
            if (session?.token == asked.token) _state.value = waiting
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next event, or the stream coming back, asks again.
        }
    }
}

/** The workspaces other than [open] with something new, in the server's order. */
fun elsewhere(waiting: List<WorkspaceWaiting>, open: Workspace?): List<WorkspaceWaiting> =
    waiting.filter { it.slug != open?.slug && it.count > 0 }
