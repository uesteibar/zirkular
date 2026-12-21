package com.uesteibar.zirkular.session

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Member
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

class SessionRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val store by lazy {
        SessionStore(PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "s.preferences_pb") }, AesGcmBox { key })
    }
    private lateinit var base: String

    private fun member(name: String) =
        """{"id":"m_1","kind":"human","name":"$name","short":"ada","avatar":"AL","created_at":1}"""

    private fun session(token: String) =
        """{"token":"$token","device":{"id":"d_1","name":"Pixel","platform":"android","created_at":1,"current":true},"member":${member("Ada")}}"""

    private fun reply(code: Int, body: String = "") =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun repository() = SessionRepository(store, OkHttpClient(), scope)

    private suspend fun SessionRepository.awaitState(test: (SessionState) -> Boolean): SessionState =
        withTimeout(5_000) { state.first(test) }

    @Before
    fun start() {
        server.start()
        base = server.url("/").toString().trimEnd('/')
    }

    @After
    fun stop() {
        server.close()
        scope.cancel()
    }

    @Test
    fun `with nothing stored the phone starts signed out`() = runBlocking {
        val repo = repository()

        repo.start()

        assertEquals(SessionState.SignedOut(), repo.awaitState { it !is SessionState.Loading })
    }

    @Test
    fun `pairing signs in and the session outlives a restart`() = runBlocking {
        reply(201, session("zkd_a"))
        repository().pair(base, code = "K7Q2-9XPM")
        reply(200, member("Ada Lovelace"))

        val restarted = repository()
        restarted.start()

        val signedIn = restarted.awaitState { it is SessionState.SignedIn } as SessionState.SignedIn
        assertEquals("zkd_a", signedIn.session.token)
    }

    @Test
    fun `pairing and signing in announce that this phone has just been connected, a restart does not`() = runBlocking {
        val repo = repository()
        val announced = scope.async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { repo.paired.first() } }
        reply(201, session("zkd_a"))

        repo.pair(base, code = "K7Q2-9XPM")

        announced.await()
        val restarted = repository()
        val none = scope.async(start = CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(300) { restarted.paired.first() } }
        reply(200, member("Ada"))
        restarted.start()
        assertNull(none.await())
    }

    @Test
    fun `on start the member is refreshed from the server`() = runBlocking {
        store.save(StoredSession(base, "zkd_a", Member(id = "m_1", kind = "human", name = "Ada", short = "ada", avatar = "AL")))
        reply(200, member("Ada Lovelace"))
        val repo = repository()

        repo.start()

        repo.awaitState { (it as? SessionState.SignedIn)?.session?.member?.name == "Ada Lovelace" }
        assertEquals("Ada Lovelace", store.load()?.member?.name)
    }

    @Test
    fun `a 401 on any signed-in call signs the phone out and says why`() = runBlocking {
        reply(201, session("zkd_a"))
        val repo = repository()
        repo.login(base, email = "ada@example.test", password = "pw")
        reply(401, """{"error":{"code":"unauthenticated","message":"sign in"}}""")

        runCatching { repo.api.me(repo.credentials()!!) }

        assertEquals(SessionState.SignedOut(SignOutReason.Expired), repo.awaitState { it is SessionState.SignedOut })
        assertNull(store.load())
    }

    @Test
    fun `a late 401 for an older token leaves the new session alone`() = runBlocking {
        reply(201, session("zkd_old"))
        val repo = repository()
        repo.pair(base, code = "OLD")
        val old = repo.credentials()!!
        reply(201, session("zkd_new"))
        repo.pair(base, code = "NEW")
        reply(401, """{"error":{"code":"unauthenticated","message":"sign in"}}""")

        runCatching { repo.api.me(old) }

        assertEquals("zkd_new", repo.credentials()?.token)
        assertEquals("zkd_new", store.load()?.token)
    }

    @Test
    fun `a refused code keeps the phone signed out and reports the reason`() = runBlocking {
        reply(400, """{"error":{"code":"invalid","message":"That code was already used."}}""")
        val repo = repository()
        repo.start()

        val error = runCatching { repo.pair(base, code = "USED") }.exceptionOrNull()

        assertEquals("That code was already used.", (error as ApiException).message)
        assertTrue(repo.state.value is SessionState.SignedOut)
    }

    @Test
    fun `signing out returns to Connect at once while the server is still answering`() = runBlocking {
        reply(201, session("zkd_a"))
        val repo = repository()
        repo.pair(base, code = "K7Q2-9XPM")
        server.enqueue(MockResponse.Builder().code(204).headersDelay(3, TimeUnit.SECONDS).build())

        scope.launch { repo.signOut() }

        withTimeout(1_000) { repo.state.first { it is SessionState.SignedOut } }
        assertNull(store.load())
    }

    @Test
    fun `signing out revokes the token and wipes the phone, even when the server is away`() = runBlocking {
        reply(201, session("zkd_a"))
        val repo = repository()
        repo.pair(base, code = "K7Q2-9XPM")
        reply(204)

        repo.signOut()

        val revoke = server.takeRequest().let { server.takeRequest() }
        assertEquals("DELETE /api/devices/current HTTP/1.1", revoke.requestLine)
        assertEquals(SessionState.SignedOut(), repo.state.value)
        assertNull(store.load())

        reply(201, session("zkd_b"))
        repo.pair(base, code = "AGAIN")
        server.close()

        repo.signOut()

        assertEquals(SessionState.SignedOut(), repo.state.value)
        assertNull(store.load())
    }
}
