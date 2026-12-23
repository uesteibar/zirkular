package com.uesteibar.zirkular.pulse

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.PulseAnswer
import com.uesteibar.zirkular.api.PulseQuery
import com.uesteibar.zirkular.api.PulseSlot
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.WorkspaceFiles
import com.uesteibar.zirkular.replica.replicaKey
import com.uesteibar.zirkular.session.StoredSession
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Why the last answer could not be replaced. */
enum class PulseTrouble {
    /** The server was not reached. */
    Offline,

    /** The server is from before the Pulse. */
    NeedsNewerServer,

    /** The server answered something else than the Pulse. */
    Refused,
}

/** The Pulse of the open workspace. */
data class PulseState(
    val picks: PulsePicks = PulsePicks(),
    /** The last answer, which can be of other picks while the next one is on its way. */
    val answer: PulseAnswer? = null,
    val trouble: PulseTrouble? = null,
)

private const val PULSE_SCHEMA_VERSION = 1
private const val PULSE_FILE_NAME = "pulse"

/** The last answer of each workspace. */
fun pulseFiles(directory: File, io: CoroutineDispatcher = Dispatchers.IO) =
    WorkspaceFiles(directory, PULSE_FILE_NAME, PulseAnswer.serializer(), PULSE_SCHEMA_VERSION, io)

private val GATEWAY_ERRORS = 502..504

/**
 * The Pulse page's data, as the web keeps it (`views/pulse/store.ts`): the last answer of the open workspace and the
 * reader's picks. It asks again when they change, when events arrive and when the page opens, and only while it is open.
 *
 * @param scope runs on one thread, the one that calls in here: that keeps an older answer from replacing a newer one.
 */
class PulseStore(
    private val fetch: suspend (Credentials, PulseQuery) -> PulseAnswer,
    private val data: () -> PulseKnown,
    private val saved: WorkspaceFiles<PulseAnswer>,
    private val keptPicks: PulsePicksStore,
    private val scope: CoroutineScope,
    private val elapsed: () -> Long,
    private val zone: () -> String = { ZoneId.systemDefault().id },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(PulseState())
    val state: StateFlow<PulseState> = _state.asStateFlow()

    private var session: StoredSession? = null
    private var isOpen = false
    private var isLoaded = false
    private var loading: Job? = null
    private var request: Job? = null
    private var waiting: Job? = null
    private var askedAt: Long? = null

    /** Whether events arrived after the request that is out. */
    private var changedSince = false

    fun follow(connection: Flow<ConnectionState>, events: Flow<List<LogEvent>>) {
        scope.launch {
            connection.distinctUntilChanged().collect {
                val trouble = _state.value.trouble
                val lost = it == ConnectionState.Offline && trouble != PulseTrouble.Offline
                if (lost || it == ConnectionState.Live && trouble != null) refresh()
            }
        }
        scope.launch { events.collect { if (it.isNotEmpty()) refreshSoon() } }
    }

    /** The page shows: with what the phone holds at once, then with what the server says. */
    fun open(next: StoredSession) {
        stop()
        if (next.replicaKey != session?.replicaKey) {
            _state.value = PulseState()
            isLoaded = false
        }
        session = next
        isOpen = true
        if (isLoaded) return refresh()
        loading = scope.launch {
            _state.value = PulseState(keptPicks.load(next.replicaKey), saved.load(next.replicaKey))
            isLoaded = true
            loading = null
            refresh()
        }
    }

    /** The page is gone. What it showed stays for when it opens again. */
    fun leave() {
        isOpen = false
        stop()
    }

    /** Signing out: nothing of the member stays, in memory or on the phone. */
    suspend fun forget() = scope.launch {
        leave()
        session = null
        isLoaded = false
        _state.value = PulseState()
        saved.clear()
    }.join()

    /** The phone is [next]'s: another member can sign in without the one before signing out. */
    suspend fun keepOnly(next: StoredSession) = saved.keepOnlyAccountOf(next.replicaKey)

    fun retry() = refresh()

    /** [slot] is one of the two that take several picks: [PulseSlot.PROJECTS] or [PulseSlot.MEMBERS]. */
    fun toggle(slot: String, id: String) = change(slot) { toggled(it, id) }

    fun clear(slot: String) = change(slot) { emptyList() }

    fun showOnly(member: String) = change(PulseSlot.MEMBERS) { only(known(it, data().members), member) }

    fun pickPeriod(id: String) = keep(_state.value.picks.copy(period = id))

    private fun change(slot: String, picked: (List<String>) -> List<String>) = _state.value.picks.let {
        keep(if (slot == PulseSlot.PROJECTS) it.copy(projects = picked(it.projects)) else it.copy(members = picked(it.members)))
    }

    private fun keep(picks: PulsePicks) {
        val key = session?.replicaKey ?: return
        _state.update { it.copy(picks = picks) }
        scope.launch { keptPicks.save(key, picks) }
        refresh()
    }

    private fun stop() {
        loading?.cancel()
        waiting?.cancel()
        request?.cancel()
    }

    private fun refreshSoon() {
        if (!isOpen || loading?.isActive == true || waiting?.isActive == true) return
        if (request?.isActive == true) {
            changedSince = true
            return
        }
        waiting = scope.launch {
            delay(refreshWait(askedAt, elapsed()))
            refresh()
        }
    }

    private fun refresh() {
        val asking = session ?: return
        if (!isOpen || loading?.isActive == true) return
        waiting?.cancel()
        // The older answer must not arrive after the one asked for now.
        request?.cancel()
        askedAt = elapsed()
        changedSince = false
        request = scope.launch {
            try {
                val answer = fetch(asking.credentials, pulseQuery(_state.value.picks, data(), zone(), now()))
                _state.update { it.copy(answer = answer, trouble = null) }
                saved.save(asking.replicaKey, answer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(trouble = troubleOf(e)) }
            }
            request = null
            if (changedSince) refreshSoon()
        }
    }

    private fun troubleOf(e: Exception): PulseTrouble = when {
        e is UnreachableException || e is ApiException && e.status in GATEWAY_ERRORS -> PulseTrouble.Offline
        e is ApiException && e.isMissingEndpoint -> PulseTrouble.NeedsNewerServer
        else -> PulseTrouble.Refused
    }
}
