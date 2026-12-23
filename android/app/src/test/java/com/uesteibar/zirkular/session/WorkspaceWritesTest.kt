package com.uesteibar.zirkular.session

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.api.WorkspaceRole
import com.uesteibar.zirkular.replica.WriteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class WorkspaceWritesTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val store by lazy {
        SessionStore(PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "s.preferences_pb") }, AesGcmBox { key })
    }
    private val sessions by lazy { SessionRepository(store, OkHttpClient(), scope) }
    private val writes by lazy { WorkspaceWrites(sessions, now = { DELETED_AT }) }

    private fun workspace(slug: String, name: String = slug, vararg owners: String = arrayOf("m_1")) =
        """{"id":"w_$slug","slug":"$slug","name":"$name","role":"owner","owners":[${owners.joinToString(",") { "\"$it\"" }}]}"""

    private fun me(vararg workspaces: String) =
        """{"id":"m_1","kind":"human","name":"Ada","short":"ada","avatar":"AL","created_at":1,"workspaces":[${workspaces.joinToString(",")}]}"""

    private fun reply(code: Int, body: String = "") =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private suspend fun connect(vararg workspaces: String) {
        reply(201, """{"token":"zkd_a","device":{"id":"d_1","name":"Pixel","platform":"android","created_at":1,"current":true},"member":${me()}}""")
        reply(200, me(*workspaces))
        sessions.pair(server.url("/").toString().trimEnd('/'), code = "K7Q2-9XPM")
    }

    private val open get() = sessions.session()?.workspace
    private val restorable get() = sessions.session()?.restorable(DELETED_AT)

    @Before
    fun start() = server.start()

    @After
    fun stop() {
        server.close()
        scope.cancel()
    }

    private fun pictured(slug: String, picture: String) = workspace(slug).dropLast(1) + ""","avatar_image":"$picture"}"""

    @Test
    fun `a picture set on a workspace is kept, offline too, and removing it sends null`() = runBlocking {
        connect(workspace("work"), workspace("home"))
        val before = server.requestCount
        reply(200, """{"workspace":${pictured("work", PICTURE)},"events":[]}""")
        reply(200, me(pictured("work", PICTURE), workspace("home")))

        writes.setPicture(open!!, PICTURE)

        repeat(before) { server.takeRequest() }
        val set = server.takeRequest()
        assertEquals("PATCH /api/workspaces/work", "${set.method} ${set.url.encodedPath}")
        assertEquals("""{"avatar_image":"$PICTURE"}""", set.body?.utf8())
        // What a phone with no network reads at its next start.
        assertEquals(PICTURE, store.load()?.workspace?.avatarImage)

        server.takeRequest()
        reply(200, """{"workspace":${workspace("work")},"events":[]}""")
        reply(200, me(workspace("work"), workspace("home")))

        writes.setPicture(open!!, null)

        assertEquals("""{"avatar_image":null}""", server.takeRequest().body?.utf8())
        assertNull(open?.avatarImage)
    }

    @Test
    fun `an undo after a rename elsewhere reaches the workspace at its new address`() = runBlocking {
        connect(workspace("work"))
        val asItWas = open!!
        reply(200, me("""{"id":"w_work","slug":"job","name":"Job","role":"owner"}"""))
        sessions.refresh()
        val before = server.requestCount
        reply(200, """{"workspace":{"id":"w_work","slug":"job","name":"Job"},"events":[]}""")
        reply(200, me("""{"id":"w_work","slug":"job","name":"Job","role":"owner"}"""))

        writes.setPicture(asItWas, PICTURE)

        repeat(before) { server.takeRequest() }
        assertEquals("/api/workspaces/job", server.takeRequest().url.encodedPath)
    }

    @Test
    fun `a workspace just created is the one that opens`() = runBlocking {
        connect(workspace("work"))
        reply(201, """{"workspace":${workspace("home", "Home")},"events":[]}""")
        reply(200, me(workspace("work"), workspace("home", "Home")))

        writes.create("Home", "home")

        assertEquals("home", open?.slug)
    }

    @Test
    fun `after a delete the workspace used before opens, and an undo opens the deleted one again`() = runBlocking {
        connect(workspace("work"), workspace("home"), workspace("club"))
        sessions.openWorkspace("club")
        sessions.openWorkspace("home")
        reply(204)
        reply(200, me(workspace("work"), workspace("club")))

        writes.delete(open!!)
        assertEquals("club", open?.slug)

        reply(201, """{"workspace":${workspace("home")},"events":[]}""")
        reply(200, me(workspace("work"), workspace("home"), workspace("club")))
        writes.restore("home")
        assertEquals("home", open?.slug)
    }

    @Test
    fun `a deleted workspace is still offered after a restart, for the ten minutes the server can restore it`() = runBlocking {
        connect(workspace("home", "Home"))
        reply(204)
        reply(200, me())

        writes.delete(open!!)

        val afterRestart = store.load()!!
        assertEquals(DeletedWorkspace("home", "Home", DELETED_AT), afterRestart.restorable(DELETED_AT + TEN_MINUTES - 1))
        assertNull(afterRestart.restorable(DELETED_AT + TEN_MINUTES))
    }

    @Test
    fun `a restore that the server refuses can be tried again, and one that worked is offered no more`() = runBlocking {
        connect(workspace("work"), workspace("home"))
        sessions.openWorkspace("home")
        reply(204)
        reply(200, me(workspace("work")))
        writes.delete(open!!)

        reply(503, """{"error":{"code":"unavailable","message":"try again"}}""")
        writes.restore("home")
        assertEquals("home", restorable?.slug)

        reply(201, """{"workspace":${workspace("home")},"events":[]}""")
        reply(200, me(workspace("work"), workspace("home")))
        writes.restore("home")
        reply(200, me(workspace("work")))
        sessions.refresh()
        assertNull(restorable)
    }

    @Test
    fun `one that was restored elsewhere is not offered`() = runBlocking {
        connect(workspace("work"), workspace("home"))
        sessions.openWorkspace("home")
        reply(204)
        reply(200, me(workspace("work")))
        writes.delete(open!!)
        assertEquals("home", restorable?.slug)

        reply(200, me(workspace("work"), workspace("home")))
        sessions.refresh()

        assertNull(restorable)
    }

    @Test
    fun `leaving a workspace opens another one`() = runBlocking {
        connect(workspace("work"), workspace("home"))
        sessions.openWorkspace("home")
        reply(200, """{"member":${me()},"events":[]}""")
        reply(200, me(workspace("work")))

        writes.remove("home", "m_1")

        assertEquals("work", open?.slug)
    }

    @Test
    fun `a new address and a new owner are known at once`() = runBlocking {
        connect(workspace("home"))
        reply(200, """{"workspace":${workspace("casa")},"events":[]}""")
        reply(200, me("""{"id":"w_home","slug":"casa","name":"Casa","role":"owner","owners":["m_1"]}"""))
        writes.update("home", "Casa", "casa")
        assertEquals("casa", sessions.credentials()?.workspace)

        reply(200, """{"workspace":${workspace("casa")},"events":[]}""")
        reply(200, me("""{"id":"w_home","slug":"casa","name":"Casa","role":"owner","owners":["m_1","m_2"]}"""))
        writes.setRole("casa", "m_2", WorkspaceRole.OWNER)
        assertEquals(WorkspaceRole.OWNER, open?.roleOf("m_2"))
    }

    @Test
    fun `a refusal says what the server said and leaves the phone where it was`() = runBlocking {
        connect(workspace("work"), workspace("home"))
        sessions.openWorkspace("home")
        reply(422, """{"error":{"code":"invalid","message":"Home still has 2 shared projects"}}""")

        val result = writes.delete(open!!)

        assertEquals("Home still has 2 shared projects", (result as WriteResult.Refused).message)
        assertEquals("home", open?.slug)
    }

    private companion object {
        const val DELETED_AT = 1_000_000L
        const val TEN_MINUTES = 600_000L
        const val PICTURE = "data:image/png;base64,AAAA"
    }
}
