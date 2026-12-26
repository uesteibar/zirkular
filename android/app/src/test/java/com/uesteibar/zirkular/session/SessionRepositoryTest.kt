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
import org.junit.Assert.assertFalse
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

    private fun member(name: String, vararg workspaces: String) =
        """{"id":"m_1","kind":"human","name":"$name","short":"ada","avatar":"AL","created_at":1,"workspaces":[${workspaces.joinToString(",", transform = ::workspace)}]}"""

    private fun workspace(slug: String) = """{"id":"w_$slug","slug":"$slug","name":"$slug","role":"owner","owners":["m_1"]}"""

    /** What connecting asks for: the device's token, then who it is and where. */
    private fun replyConnected(token: String, vararg workspaces: String) {
        reply(201, session(token))
        reply(200, member("Ada", *workspaces))
    }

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
        replyConnected("zkd_a")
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
        replyConnected("zkd_a")

        repo.pair(base, code = "K7Q2-9XPM")

        announced.await()
        val restarted = repository()
        val none = scope.async(start = CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(300) { restarted.paired.first() } }
        reply(200, member("Ada"))
        restarted.start()
        assertNull(none.await())
    }

    @Test
    fun `signing up connects this phone and opens the workspace the server names`() = runBlocking {
        reply(201, """{"id":"m_1","kind":"human","name":"Ada","short":"ada","avatar":"AL","created_at":1,"workspaces":[${workspace("team")},${workspace("ada")}],"workspace":"ada"}""")
        replyConnected("zkd_a", "team", "ada")
        val repo = repository()

        repo.signUp(base, name = "Ada", email = "ada@example.test", password = "long enough")

        assertEquals("zkd_a", repo.session()?.token)
        assertEquals("ada", repo.session()?.workspace?.slug)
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
        replyConnected("zkd_a")
        val repo = repository()
        repo.login(base, email = "ada@example.test", password = "pw")
        reply(401, """{"error":{"code":"unauthenticated","message":"sign in"}}""")

        runCatching { repo.api.me(repo.credentials()!!) }

        assertEquals(SessionState.SignedOut(SignOutReason.Expired), repo.awaitState { it is SessionState.SignedOut })
        assertNull(store.load())
    }

    @Test
    fun `a late 401 for an older token leaves the new session alone`() = runBlocking {
        replyConnected("zkd_old")
        val repo = repository()
        repo.pair(base, code = "OLD")
        val old = repo.credentials()!!
        replyConnected("zkd_new")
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
        replyConnected("zkd_a")
        val repo = repository()
        repo.pair(base, code = "K7Q2-9XPM")
        server.enqueue(MockResponse.Builder().code(204).headersDelay(3, TimeUnit.SECONDS).build())

        scope.launch { repo.signOut() }

        withTimeout(1_000) { repo.state.first { it is SessionState.SignedOut } }
        assertNull(store.load())
    }

    @Test
    fun `signing out revokes the token and wipes the phone, even when the server is away`() = runBlocking {
        replyConnected("zkd_a")
        val repo = repository()
        repo.pair(base, code = "K7Q2-9XPM")
        reply(204)

        repo.signOut()

        val revoke = server.takeRequest().let { server.takeRequest() }.let { server.takeRequest() }
        assertEquals("DELETE /api/devices/current HTTP/1.1", revoke.requestLine)
        assertEquals(SessionState.SignedOut(), repo.state.value)
        assertNull(store.load())

        replyConnected("zkd_b")
        repo.pair(base, code = "AGAIN")
        server.close()

        repo.signOut()

        assertEquals(SessionState.SignedOut(), repo.state.value)
        assertNull(store.load())
    }

    @Test
    fun `signing out by the button deletes what only drafts hold, each in its workspace, then revokes`() = runBlocking {
        replyConnected("zkd_a", "work", "home")
        val repo = SessionRepository(
            store, OkHttpClient(), scope,
            draftFiles = { mapOf("w_home" to setOf("a_1f"), "w_work" to setOf("a_2e"), "w_left" to setOf("a_3d")) },
        )
        repo.pair(base, code = "ONE")
        repeat(2) { server.takeRequest(5, TimeUnit.SECONDS) }
        reply(404, """{"error":{"code":"not_found","message":"No such file"}}""")
        reply(204)
        reply(204)

        repo.signOut()

        val sent = List(3) { server.takeRequest(5, TimeUnit.SECONDS)?.requestLine }
        assertEquals(
            listOf(
                "DELETE /api/files/a_1f?workspace=home HTTP/1.1",
                "DELETE /api/files/a_2e?workspace=work HTTP/1.1",
                "DELETE /api/devices/current HTTP/1.1",
            ),
            sent.take(2).sortedBy { it } + sent.drop(2),
        )
    }

    @Test
    fun `signing out leaves a file that a create on its way names`() = runBlocking {
        replyConnected("zkd_a", "work")
        val repo = SessionRepository(store, OkHttpClient(), scope, draftFiles = { mapOf("w_work" to setOf("a_1f", "a_2e")) })
        repo.pair(base, code = "ONE")
        repeat(2) { server.takeRequest(5, TimeUnit.SECONDS) }
        repo.api.nameFiles(listOf("a_1f"))
        reply(204)
        reply(204)

        repo.signOut()

        assertEquals(
            listOf("DELETE /api/files/a_2e?workspace=work HTTP/1.1", "DELETE /api/devices/current HTTP/1.1"),
            List(2) { server.takeRequest(5, TimeUnit.SECONDS)?.requestLine },
        )
    }

    @Test
    fun `connecting opens the first workspace, and every call names the one that is open`() = runBlocking {
        replyConnected("zkd_a", "work", "home")
        val repo = repository()

        repo.pair(base, code = "K7Q2-9XPM")
        assertEquals("work", repo.credentials()?.workspace)

        repo.openWorkspace("home")
        assertEquals("home", repo.credentials()?.workspace)
        assertEquals("home", store.load()?.workspace?.slug)
    }

    @Test
    fun `a phone that connects again as the same member opens the workspace it used last`() = runBlocking {
        replyConnected("zkd_a", "work", "home")
        val repo = repository()
        repo.pair(base, code = "ONE")
        repo.openWorkspace("home")
        reply(204)
        repo.signOut()

        replyConnected("zkd_b", "work", "home")
        repo.pair(base, code = "TWO")

        assertEquals("home", repo.credentials()?.workspace)
    }

    @Test
    fun `leaving the open workspace opens the one used before it, and coming back does not take over`() = runBlocking {
        replyConnected("zkd_a", "work", "home", "club")
        val repo = repository()
        repo.pair(base, code = "ONE")
        repo.openWorkspace("club")
        repo.openWorkspace("home")

        reply(200, member("Ada", "work", "club"))
        repo.refresh()
        assertEquals("club", repo.credentials()?.workspace)

        reply(200, member("Ada", "work", "home", "club"))
        repo.refresh()
        assertEquals("club", repo.credentials()?.workspace)
    }

    @Test
    fun `a refresh tells a member in no workspace from a server that does not answer`() = runBlocking {
        replyConnected("zkd_a", "work")
        val repo = repository()
        repo.pair(base, code = "ONE")

        reply(500, """{"error":{"code":"internal","message":"busy"}}""")
        assertFalse(repo.refresh())
        assertEquals("work", repo.credentials()?.workspace)

        reply(200, member("Ada"))
        assertTrue(repo.refresh())
        assertNull(repo.credentials()?.workspace)
    }

    @Test
    fun `opening a workspace the phone does not know yet asks the server for it first`() = runBlocking {
        replyConnected("zkd_a", "work")
        val repo = repository()
        repo.pair(base, code = "ONE")

        reply(200, member("Ada", "work", "new"))
        assertTrue(repo.openWorkspace("new"))
        assertEquals("new", repo.credentials()?.workspace)

        reply(200, member("Ada", "work", "new"))
        assertEquals(false, repo.openWorkspace("nowhere"))
        assertEquals("new", repo.credentials()?.workspace)
    }

    @Test
    fun `a 401 on a call made in another workspace still signs the phone out`() = runBlocking {
        replyConnected("zkd_a", "work", "home")
        val repo = repository()
        repo.pair(base, code = "ONE")
        val work = repo.credentials()!!
        repo.openWorkspace("home")
        reply(401, """{"error":{"code":"unauthenticated","message":"sign in"}}""")

        runCatching { repo.api.me(work) }

        assertEquals(SessionState.SignedOut(SignOutReason.Expired), repo.awaitState { it is SessionState.SignedOut })
    }
}
