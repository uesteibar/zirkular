package com.uesteibar.zirkular.pulse

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.PulseAnswer
import com.uesteibar.zirkular.api.PulseLine
import com.uesteibar.zirkular.api.PulsePeriod
import com.uesteibar.zirkular.api.PulsePeriodSaid
import com.uesteibar.zirkular.api.PulseQuery
import com.uesteibar.zirkular.api.PulseSlot
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.session.StoredSession
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The cases of the web's `store.test.ts`, on the phone's own files. */
@OptIn(ExperimentalCoroutinesApi::class)
private const val DAY_MS = 24 * 60 * 60_000L
private const val WALL_CLOCK = 1_798_020_000_000L

class PulseStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val home = Workspace("w1", "home", "Home")
    private val lab = Workspace("w2", "lab", "Lab")
    private val inHome = StoredSession("http://z.test", "t", Member("u1", "human", "Ada", "Ada", "AD"), listOf(home, lab), listOf(home.id))
    private val inLab = inHome.opening(lab)

    private class Asked(val credentials: Credentials, val query: PulseQuery, val reply: CompletableDeferred<PulseAnswer>)

    /** Every request the page made, to be answered by hand and in any order. */
    private val requests = mutableListOf<Asked>()
    private val connection = MutableStateFlow(ConnectionState.Live)
    private val events = MutableSharedFlow<List<LogEvent>>()
    private lateinit var prefs: DataStore<Preferences>

    private fun answer(name: String) = PulseAnswer(1, 2, PulsePeriodSaid(PulsePeriod.DAY, "last 24 hours"), headline = PulseLine(name))

    /** A phone that starts, on the files of the one before it. */
    private fun TestScope.phone(): PulseStore {
        if (!::prefs.isInitialized) prefs = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(folder.root, "view.preferences_pb") }
        return PulseStore(
            fetch = { credentials, query -> Asked(credentials, query, CompletableDeferred()).also { requests += it }.reply.await() },
            data = { PulseKnown(setOf("p1", "p2"), setOf("m1", "m2")) },
            saved = pulseFiles(File(folder.root, "pulse"), StandardTestDispatcher(testScheduler)),
            keptPicks = PulsePicksStore(prefs),
            scope = backgroundScope,
            elapsed = { currentTime },
            zone = { "UTC" },
            now = { WALL_CLOCK },
        ).also {
            it.follow(connection, events)
            runCurrent()
        }
    }

    private fun TestScope.open(store: PulseStore, session: StoredSession = inHome) {
        store.open(session)
        runCurrent()
    }

    private fun TestScope.reply(request: Int, name: String) {
        requests[request].reply.complete(answer(name))
        runCurrent()
    }

    private fun TestScope.fail(request: Int, error: Exception) {
        requests[request].reply.completeExceptionally(error)
        runCurrent()
    }

    private suspend fun TestScope.newEvent() {
        events.emit(listOf(LogEvent(1, 0, "m1", "issue.moved", "home", buildJsonObject {})))
        runCurrent()
    }

    private val PulseStore.shown get() = state.value.answer?.headline?.text
    private val PulseStore.picks get() = state.value.picks

    @Test fun `a phone that starts again shows the last answer at once, and the server replaces it`() = runTest {
        open(phone())
        reply(0, "saved")

        val restarted = phone()
        open(restarted)
        assertEquals("saved", restarted.shown)
        reply(1, "fresh")
        assertEquals("fresh", restarted.shown)
    }

    @Test fun `the page stays while the next answer is on its way, and an older one that arrives late is dropped`() = runTest {
        val store = phone()
        open(store)
        reply(0, "everything")
        store.toggle(PulseSlot.PROJECTS, "p1")
        runCurrent()
        store.toggle(PulseSlot.PROJECTS, "p2")
        runCurrent()
        assertEquals("everything", store.shown)
        reply(2, "two projects")
        reply(1, "one project")
        assertEquals("two projects", store.shown)
    }

    @Test fun `a picked moment is asked for, and the last 24 hours once it is too old`() = runTest {
        val store = phone()
        open(store)
        reply(0, "everything")
        store.pickPeriod("${WALL_CLOCK - DAY_MS}")
        runCurrent()
        assertEquals("${WALL_CLOCK - DAY_MS}", requests.last().query.since)

        store.pickPeriod("${WALL_CLOCK - 31 * DAY_MS}")
        runCurrent()
        assertEquals("24h", requests.last().query.since)
    }

    @Test fun `signing out leaves nothing on the page or on the phone, also of an answer on its way`() = runTest {
        val store = phone()
        open(store)
        reply(0, "mine")
        store.toggle(PulseSlot.PROJECTS, "p1")
        runCurrent()
        store.forget()
        reply(1, "mine too")
        assertNull(store.shown)
        assertEquals(emptyList<String>(), File(folder.root, "pulse").list().orEmpty().toList())
    }

    @Test fun `a phone that moves to another member keeps nothing of the one before, without opening the page`() = runTest {
        val store = phone()
        val saved = { File(folder.root, "pulse").list().orEmpty().size }
        open(store)
        reply(0, "mine")
        store.leave()
        store.keepOnly(inLab)
        assertEquals("a switch of workspace", 1, saved())
        store.keepOnly(inHome.copy(member = inHome.member.copy(id = "u2")))
        assertEquals("another member", 0, saved())
    }

    @Test fun `the answer is still there when the page opens again, and not in another workspace`() = runTest {
        val store = phone()
        open(store)
        reply(0, "home")
        store.leave()
        store.open(inHome)
        assertEquals("home", store.shown)
        store.leave()
        store.open(inLab)
        assertNull(store.shown)
        runCurrent()
        assertEquals("lab", requests.last().credentials.workspace)
        reply(requests.lastIndex, "lab")
        assertEquals("lab", store.shown)
    }

    @Test fun `picks change at once, and each change asks for them`() = runTest {
        val store = phone()
        open(store)
        store.toggle(PulseSlot.PROJECTS, "p1")
        store.toggle(PulseSlot.MEMBERS, "m1")
        store.toggle(PulseSlot.MEMBERS, "m2")
        store.pickPeriod(PulsePeriod.WEEK)
        assertEquals(PulsePicks("7d", listOf("p1"), listOf("m1", "m2")), store.picks)
        runCurrent()
        assertEquals(PulseQuery("7d", "UTC", listOf("p1"), listOf("m1", "m2")), requests.last().query)
        store.clear(PulseSlot.MEMBERS)
        runCurrent()
        assertEquals(PulseQuery("7d", "UTC", listOf("p1")), requests.last().query)
    }

    @Test fun `picks are kept for each workspace, also when the phone starts again`() = runTest {
        val store = phone()
        open(store)
        store.toggle(PulseSlot.PROJECTS, "p1")
        store.pickPeriod(PulsePeriod.WEEK)
        runCurrent()
        open(store, inLab)
        assertEquals(PulsePicks(), store.picks)

        val restarted = phone()
        open(restarted)
        assertEquals(PulsePicks("7d", listOf("p1")), restarted.picks)
        assertEquals(PulseQuery("7d", "UTC", listOf("p1")), requests.last().query)
    }

    @Test fun `a name shows one member and then everyone again, also when a member that is gone was picked`() = runTest {
        val store = phone()
        open(store)
        store.toggle(PulseSlot.MEMBERS, "gone")
        store.showOnly("m1")
        assertEquals(listOf("m1"), store.picks.members)
        store.toggle(PulseSlot.MEMBERS, "gone")
        store.showOnly("m1")
        assertEquals(emptyList<String>(), store.picks.members)
    }

    @Test fun `new events refresh the page at most every five seconds, and the last one is not missed`() = runTest {
        val store = phone()
        open(store)
        reply(0, "first")
        newEvent()
        newEvent()
        advanceTimeBy(PULSE_REFRESH_MS)
        assertEquals(1, requests.size)
        runCurrent()
        assertEquals(2, requests.size)
        reply(1, "second")
        advanceTimeBy(PULSE_REFRESH_MS + 1)
        assertEquals(2, requests.size)
        newEvent()
        assertEquals(3, requests.size)
    }

    @Test fun `new events wait for a slow answer instead of throwing it away`() = runTest {
        val store = phone()
        open(store)
        advanceTimeBy(PULSE_REFRESH_MS * 2)
        newEvent()
        assertEquals(1, requests.size)
        reply(0, "slow")
        assertEquals("slow", store.shown)
        assertEquals(2, requests.size)
    }

    @Test fun `nothing is asked once the page is closed`() = runTest {
        val store = phone()
        open(store)
        reply(0, "first")
        newEvent()
        store.leave()
        connection.value = ConnectionState.Offline
        advanceTimeBy(PULSE_REFRESH_MS + 1)
        assertEquals(1, requests.size)
    }

    @Test fun `a request that fails keeps the page, and says why until one succeeds`() = runTest {
        val cases = mapOf<IOException, PulseTrouble>(
            UnreachableException(IOException("no network")) to PulseTrouble.Offline,
            ApiException(502, "", "Bad Gateway") to PulseTrouble.Offline,
            ApiException(404, "not_found", "no such endpoint") to PulseTrouble.NeedsNewerServer,
            ApiException(404, "not_found", "project p1 not found") to PulseTrouble.Refused,
        )
        val store = phone()
        open(store)
        reply(0, "before")
        for ((error, trouble) in cases) {
            store.toggle(PulseSlot.PROJECTS, "p1")
            runCurrent()
            fail(requests.lastIndex, error)
            assertEquals("before", store.shown)
            assertEquals("$error", trouble, store.state.value.trouble)
        }
        store.retry()
        runCurrent()
        reply(requests.lastIndex, "after")
        assertEquals("after", store.shown)
        assertNull(store.state.value.trouble)
    }

    @Test fun `losing the stream asks at once, and so does having it back after being offline`() = runTest {
        val store = phone()
        open(store)
        reply(0, "before")
        connection.value = ConnectionState.Offline
        runCurrent()
        fail(1, UnreachableException(IOException("no network")))
        connection.value = ConnectionState.Connecting
        runCurrent()
        assertEquals(2, requests.size)
        connection.value = ConnectionState.Live
        runCurrent()
        reply(2, "after")
        assertEquals("after", store.shown)
        assertNull(store.state.value.trouble)
    }
}
