package com.uesteibar.zirkular.ui.shell

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.session.AesGcmBox
import com.uesteibar.zirkular.session.SessionRepository
import com.uesteibar.zirkular.session.SessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
class PairLinkViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    /** The server this phone is signed in to, as Ada. */
    private val here = MockWebServer()
    private val other = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private lateinit var hereBase: String
    private lateinit var otherBase: String
    private lateinit var sessions: SessionRepository
    private lateinit var vm: PairLinkViewModel

    private fun MockWebServer.base() = url("/").toString().trimEnd('/')

    private fun MockWebServer.reply(code: Int, body: String = "") =
        enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun session(token: String, member: String, name: String = member) =
        """{"token":"$token","device":{"id":"d_$token","name":"Pixel","platform":"android","created_at":1,"current":true},""" +
            """"member":{"id":"$member","kind":"human","name":"$name","short":"$member","avatar":"M","created_at":1}}"""

    /** What `GET /api/me` answers once a session is taken. */
    private fun me(member: String, name: String = member) =
        """{"id":"$member","kind":"human","name":"$name","short":"$member","avatar":"M","created_at":1,"workspaces":[]}"""

    private fun link(server: String, code: String) = "zirkular://pair?server=${URLEncoder.encode(server, "UTF-8")}&code=$code"

    private suspend fun awaitPrompt(test: (LinkPrompt?) -> Boolean) = withTimeout(5_000) {
        while (!test(vm.prompt)) delay(10)
        vm.prompt
    }

    /** The next request [this] server gets, skipping none: null if none comes within a few seconds. */
    private fun MockWebServer.next(): RecordedRequest? = takeRequest(5, TimeUnit.SECONDS)

    private fun RecordedRequest.revoked(): String? =
        headers["Authorization"]?.removePrefix("Bearer ")?.takeIf { requestLine == "DELETE /api/devices/current HTTP/1.1" }

    @Before
    fun start() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        here.start()
        other.start()
        hereBase = here.base()
        otherBase = other.base()
        val store = SessionStore(PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "s.preferences_pb") }, AesGcmBox { key })
        sessions = SessionRepository(store, OkHttpClient(), scope)
        here.reply(201, session("zkd_ada", member = "m_ada", name = "Ada Lovelace"))
        here.reply(200, me("m_ada", "Ada Lovelace"))
        sessions.pair(hereBase, "ADA")
        here.next()
        here.next()
        vm = PairLinkViewModel(sessions)
    }

    @After
    fun stop() {
        here.close()
        other.close()
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `a link to another server asks first, and Connect moves the phone there and signs it out of the old one`() = runBlocking {
        vm.open(link(otherBase, "NEW"))

        assertEquals(LinkPrompt.Confirm(server = otherBase, current = hereBase), vm.prompt)
        assertEquals(0, other.requestCount)

        other.reply(201, session("zkd_new", member = "m_bea"))
        other.reply(200, me("m_bea"))
        here.reply(204)
        vm.connect()

        awaitPrompt { it == null }
        assertEquals(Credentials(otherBase, "zkd_new"), sessions.credentials())
        assertEquals("zkd_ada", here.next()?.revoked())
    }

    @Test
    fun `cancelling a link to another server leaves the phone as it was`() = runBlocking {
        vm.open(link(otherBase, "NEW"))

        vm.dismiss()

        assertEquals(null, vm.prompt)
        assertEquals(Credentials(hereBase, "zkd_ada"), sessions.credentials())
        assertEquals(0, other.requestCount)
    }

    @Test
    fun `a link for the member the phone already is says so and changes nothing`() = runBlocking {
        here.reply(201, session("zkd_again", member = "m_ada"))
        here.reply(204)

        vm.open(link(hereBase, "AGAIN"))

        assertEquals(LinkPrompt.AlreadyConnected, awaitPrompt { it != null })
        assertEquals(Credentials(hereBase, "zkd_ada"), sessions.credentials())
        here.next()
        assertEquals("the token the code made is revoked", "zkd_again", here.next()?.revoked())
    }

    @Test
    fun `a link for another member of the same server asks first, and Cancel revokes the token the code made`() = runBlocking {
        here.reply(201, session("zkd_bea", member = "m_bea", name = "Bea Ortiz"))
        here.reply(204)

        vm.open(link(hereBase, "BEA"))
        assertEquals(
            LinkPrompt.Confirm(server = hereBase, current = hereBase, member = "Bea Ortiz", currentMember = "Ada Lovelace"),
            awaitPrompt { it != null },
        )
        vm.dismiss()

        here.next()
        assertEquals("zkd_bea", here.next()?.revoked())
        assertEquals(Credentials(hereBase, "zkd_ada"), sessions.credentials())
    }

    @Test
    fun `a link for another member of the same server signs in as them on Connect without spending a second code`() = runBlocking {
        here.reply(201, session("zkd_bea", member = "m_bea"))
        here.reply(200, me("m_bea"))
        here.reply(204)

        vm.open(link(hereBase, "BEA"))
        awaitPrompt { it is LinkPrompt.Confirm }
        vm.connect()

        awaitPrompt { it == null }
        assertEquals(Credentials(hereBase, "zkd_bea"), sessions.credentials())
        assertEquals("POST /api/devices/pair HTTP/1.1", here.next()?.requestLine)
        assertEquals("GET /api/me HTTP/1.1", here.next()?.requestLine)
        assertEquals("zkd_ada", here.next()?.revoked())
    }

    @Test
    fun `a refused code keeps the phone signed in where it was and says why`() = runBlocking {
        other.reply(401, """{"error":{"code":"invalid_code","message":"this code was already used, make a new one"}}""")

        vm.open(link(otherBase, "USED"))
        vm.connect()

        assertEquals(LinkPrompt.Failed("This code was already used, make a new one."), awaitPrompt { it is LinkPrompt.Failed })
        assertEquals(Credentials(hereBase, "zkd_ada"), sessions.credentials())
    }
}
