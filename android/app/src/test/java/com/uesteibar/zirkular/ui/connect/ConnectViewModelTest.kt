package com.uesteibar.zirkular.ui.connect

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.session.AesGcmBox
import com.uesteibar.zirkular.session.SessionRepository
import com.uesteibar.zirkular.session.SessionState
import com.uesteibar.zirkular.session.SessionStore
import com.uesteibar.zirkular.session.SignOutReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URLEncoder
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private lateinit var base: String

    private fun reply(code: Int, body: String = "") =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun link(code: String) = "zirkular://pair?server=${URLEncoder.encode(base, "UTF-8")}&code=$code"

    /** A repository whose phone the server has just signed out: Connect shows the note. */
    private suspend fun signedOutByTheServer(file: String): SessionRepository {
        val repo = SessionRepository(newStore(file), OkHttpClient(), scope)
        reply(201, """{"token":"zkd_a","device":{"id":"d_1","name":"Pixel","platform":"android","created_at":1,"current":true},"member":{"id":"m_1","kind":"human","name":"Ada","short":"ada","avatar":"AL","created_at":1}}""")
        reply(200, """{"id":"m_1","kind":"human","name":"Ada","short":"ada","avatar":"AL","created_at":1,"workspaces":[]}""")
        repo.login(base, email = "ada@example.test", password = "pw")
        reply(401, UNAUTHORIZED)
        runCatching { repo.api.me(repo.credentials()!!) }
        withTimeout(5_000) { repo.state.first { it == SessionState.SignedOut(SignOutReason.Expired) } }
        return repo
    }

    private suspend fun ConnectViewModel.settled() = withTimeout(5_000) { while (busy) delay(10) }

    @Before
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        server.start()
        base = server.url("/").toString().trimEnd('/')
    }

    @After
    fun stop() {
        server.close()
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `the next scan, link or form submit clears the signed-out-by-the-server note`() = runBlocking {
        val attempts: Map<String, (ConnectViewModel) -> Unit> = mapOf(
            "a scan" to { vm -> vm.onScanned("https://example.test/not-a-pairing-code") },
            "a link" to { vm -> reply(401, UNAUTHORIZED); vm.openLink(link("USED-CODE")) },
            "a form submit" to { vm -> reply(401, UNAUTHORIZED); vm.login(base, "ada@example.test", "wrong") },
        )
        for ((i, entry) in attempts.entries.withIndex()) {
            val (attempt, act) = entry
            val repo = signedOutByTheServer(file = "session-$i")
            val vm = ConnectViewModel(repo)

            act(vm)
            vm.settled()

            assertEquals("after $attempt", SessionState.SignedOut(reason = null), repo.state.value)
        }
    }

    @Test
    fun `an account can be made only on a server that says so`() = runBlocking {
        val vm = ConnectViewModel(SessionRepository(newStore("fresh"), OkHttpClient(), scope))
        val answers = listOf(
            "open" to { reply(200, """{"open":true}""") },
            "closed" to { reply(200, """{"open":false}""") },
            "open again" to { reply(200, """{"open":true}""") },
            "older than sign-up" to { reply(404, """{"error":{"code":"not_found","message":"not found"}}""") },
            "not Zirkular" to { reply(200, "<html></html>") },
        )
        val offered = answers.map { (_, answer) -> answer(); vm.lookAt(base); vm.signupOpen }
        assertEquals(listOf(true, false, true, false, false), offered)

        reply(200, """{"open":true}""")
        vm.lookAt(base)
        vm.lookAt("not an address")
        assertEquals("half an address", false, vm.signupOpen)
    }

    @Test
    fun `signing up connects the phone, and a refusal stays in the form`() = runBlocking {
        val repo = SessionRepository(newStore("fresh"), OkHttpClient(), scope)
        val vm = ConnectViewModel(repo)
        vm.showForm()
        vm.showSignUp(true)

        reply(409, """{"error":{"code":"conflict","message":"a member with this email already exists"}}""")
        vm.signUp(base, " Ada ", "ada@example.test", "long enough")
        vm.settled()
        assertEquals("A member with this email already exists.", vm.error)
        assertEquals(true, vm.signingUp)

        reply(201, """{"id":"m_1","kind":"human","name":"Ada","short":"ada","avatar":"AL","created_at":1,"workspaces":[],"workspace":"ada"}""")
        reply(201, """{"token":"zkd_a","device":{"id":"d_1","name":"Pixel","platform":"android","created_at":1,"current":true},"member":{"id":"m_1","kind":"human","name":"Ada","short":"ada","avatar":"AL","created_at":1}}""")
        reply(200, """{"id":"m_1","kind":"human","name":"Ada","short":"ada","avatar":"AL","created_at":1,"workspaces":[{"id":"w_ada","slug":"ada","name":"Ada","role":"owner","owners":["m_1"]}]}""")
        vm.signUp(base, " Ada ", "ada@example.test", "long enough")
        vm.settled()
        assertEquals(null, vm.error)
        assertEquals("ada", repo.credentials()?.workspace)
        assertEquals("the next time starts from the scanner", ConnectMode.Scan to false, vm.mode to vm.signingUp)
    }

    private fun newStore(file: String) =
        SessionStore(PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "$file.preferences_pb") }, AesGcmBox { key })

    private companion object {
        const val UNAUTHORIZED = """{"error":{"code":"unauthenticated","message":"sign in"}}"""
    }
}
