package com.uesteibar.zirkular.api

import com.uesteibar.zirkular.replica.OFFLINE_WRITE_REASON
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.measureTimeMillis

class ZirkularApiTest {
    private val server = MockWebServer()
    private var unauthorizedCalls = 0
    private var lastUnauthorized: Credentials? = null
    private val api = ZirkularApi(OkHttpClient(), onUnauthorized = { unauthorizedCalls++; lastUnauthorized = it })
    private lateinit var base: String

    private val memberJson =
        """{"id":"m_1","kind":"human","name":"Ada Lovelace","short":"ada","avatar":"AL","email":"ada@example.test","role":"owner","created_at":1700000000000,"revoked_at":null}"""
    private val sessionJson =
        """{"token":"zkd_secret","device":{"id":"d_1","name":"Pixel 10 Pro","platform":"android","created_at":1700000000000,"last_used_at":null,"current":true},"member":$memberJson}"""

    @Before
    fun start() {
        server.start()
        base = server.url("/").toString().trimEnd('/')
    }

    @After
    fun stop() = server.close()

    private fun reply(code: Int, body: String = "") =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun sentJson() = server.takeRequest().let { it to Json.parseToJsonElement(it.body!!.utf8()).jsonObject }

    @Test
    fun `a gateway that answers for a server that is away reads as offline`() = runTest {
        val creds = Credentials(base, "zkd_secret")
        for (code in listOf(502, 503, 504)) {
            reply(code, "<html><body>Bad gateway</body></html>")
            val write = runCatching { api.createLabel(creds, "acme") }.exceptionOrNull()
            assertEquals("$code", OFFLINE_WRITE_REASON, (write as UnreachableException).message)

            reply(code)
            val read = runCatching { api.issueDetail(creds, "ACME-1") }.exceptionOrNull()
            assertEquals("$code", SERVER_UNREACHABLE, (read as UnreachableException).message)
        }
    }

    @Test
    fun `an answer the server worded itself, or another empty one, stays a refusal`() = runTest {
        val creds = Credentials(base, "zkd_secret")
        reply(503, """{"error":{"code":"unavailable","message":"push is off"}}""")
        val worded = runCatching { api.createLabel(creds, "acme") }.exceptionOrNull()
        assertEquals("push is off", (worded as ApiException).message)

        reply(500)
        val empty = runCatching { api.createLabel(creds, "acme") }.exceptionOrNull()
        assertEquals(500, (empty as ApiException).status)
    }

    @Test
    fun `pairing sends the code and this device, without a token, and returns the session`() = runTest {
        reply(201, sessionJson)

        val session = api.pair(base, code = "K7Q2-9XPM", name = "Pixel 10 Pro")

        val (request, body) = sentJson()
        assertEquals("POST", request.method)
        assertEquals("/api/devices/pair", request.target)
        assertNull(request.headers["Authorization"])
        assertEquals("K7Q2-9XPM", body["code"]!!.jsonPrimitive.content)
        assertEquals("Pixel 10 Pro", body["name"]!!.jsonPrimitive.content)
        assertEquals("android", body["platform"]!!.jsonPrimitive.content)
        assertEquals(Credentials(base, "zkd_secret"), session.credentials)
        assertEquals("Ada Lovelace", session.member.name)
        assertEquals("d_1", session.device.id)
    }

    @Test
    fun `the caller's thread stays free while a slow answer arrives`() = runBlocking {
        server.enqueue(
            MockResponse.Builder().code(201).addHeader("Content-Type", "application/json").body(sessionJson)
                .bodyDelay(2, TimeUnit.SECONDS).build(),
        )
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { caller ->
            val login = async(caller) { api.login(base, email = "ada@example.test", password = "hunter2", name = "Pixel 10 Pro") }
            delay(300) // The headers are in, the body is still on its way.

            val waited = measureTimeMillis { withContext(caller) {} }

            assertEquals("zkd_secret", login.await().credentials.token)
            assertTrue("the caller's thread was held for $waited ms", waited < 500)
        }
    }

    @Test
    fun `signing in with a password sends the email, password and this device`() = runTest {
        reply(201, sessionJson)

        val session = api.login(base, email = "ada@example.test", password = "hunter2", name = "Pixel 10 Pro")

        val (request, body) = sentJson()
        assertEquals("/api/devices/login", request.target)
        assertEquals("ada@example.test", body["email"]!!.jsonPrimitive.content)
        assertEquals("hunter2", body["password"]!!.jsonPrimitive.content)
        assertEquals("android", body["platform"]!!.jsonPrimitive.content)
        assertEquals("zkd_secret", session.credentials.token)
    }

    @Test
    fun `a refused code or password reports the server's message and is not a lost session`() = runTest {
        reply(401, """{"error":{"code":"unauthenticated","message":"That code has expired. Make a new one on the web."}}""")

        val error = runCatching { api.pair(base, code = "OLD", name = "Pixel") }.exceptionOrNull()

        assertTrue(error is ApiException)
        error as ApiException
        assertEquals(401, error.status)
        assertEquals("unauthenticated", error.code)
        assertEquals("That code has expired. Make a new one on the web.", error.message)
        assertEquals(0, unauthorizedCalls)
    }

    @Test
    fun `me sends the device token and returns the member`() = runTest {
        reply(200, memberJson)

        val member = api.me(Credentials(base, "zkd_secret")).member

        val request = server.takeRequest()
        assertEquals("/api/me", request.target)
        assertEquals("Bearer zkd_secret", request.headers["Authorization"])
        assertEquals("AL", member.avatar)
        assertFalse(member.isAgent)
    }

    @Test
    fun `me brings the workspaces the member is in`() = runTest {
        reply(200, memberJson.dropLast(1) + ""","workspaces":[{"id":"w_1","slug":"home","name":"Home","role":"owner","owners":["m_1"]}]}""")

        val me = api.me(Credentials(base, "zkd_secret"))

        assertEquals(listOf(Workspace("w_1", "home", "Home", WorkspaceRole.OWNER, listOf("m_1"))), me.workspaces)
        assertEquals("Ada Lovelace", me.member.name)
    }

    @Test
    fun `every signed-in call names the workspace, beside the query the call already has`() = runTest {
        val home = Credentials(base, "zkd_secret", workspace = "home")
        reply(200, """{"seq":1}""")
        reply(201, """{"events":[]}""")
        reply(200, """{"occurrences":[]}""")
        reply(204)

        api.snapshot(home)
        api.comment(home, "APP-1", "Hello")
        api.occurrences(home, "2026-01-01", "2026-01-02")
        api.deleteIssue(home, "APP-1")

        assertEquals(
            listOf(
                "/api/snapshot?workspace=home",
                "/api/issues/APP-1/comments?workspace=home",
                "/api/occurrences?from=2026-01-01&to=2026-01-02&workspace=home",
                "/api/issues/APP-1?workspace=home",
            ),
            List(4) { server.takeRequest().target },
        )
    }

    @Test
    fun `a call about the account names no workspace, so it works after the open one is gone`() = runTest {
        val gone = Credentials(base, "zkd_secret", workspace = "gone")
        reply(200, memberJson)
        reply(200, """{"devices":[]}""")
        reply(204)
        reply(200, """[{"slug":"home","name":"Home","role":"owner","unread":2,"pending":1}]""")
        reply(204)

        api.me(gone)
        api.devices(gone)
        api.deletePush(gone)
        val waiting = api.workspacesWaiting(gone)
        api.signOut(gone)

        assertEquals(listOf(WorkspaceWaiting("home", "Home", WorkspaceRole.OWNER, unread = 2, pending = 1)), waiting)
        assertEquals(
            listOf("/api/me", "/api/devices", "/api/devices/current/push", "/api/me/workspaces", "/api/devices/current"),
            List(5) { server.takeRequest().target },
        )
    }

    @Test
    fun `a 401 on a signed-in call reports the session as lost`() = runTest {
        reply(401, """{"error":{"code":"unauthenticated","message":"sign in"}}""")

        try {
            api.me(Credentials(base, "zkd_revoked"))
            fail("expected a 401")
        } catch (e: ApiException) {
            assertEquals(401, e.status)
        }
        assertEquals(1, unauthorizedCalls)
        assertEquals(Credentials(base, "zkd_revoked"), lastUnauthorized)
    }

    @Test
    fun `a file is gone only when the server says it is not there`() = runTest {
        val credentials = Credentials(base, "zkd_secret", workspace = "acme")
        listOf(200 to false, 404 to true, 403 to false, 500 to false).forEach { (code, gone) ->
            reply(code)
            assertEquals("$code", gone, api.fileGone(credentials, "a_1f"))
            val asked = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "no request was made" }
            assertEquals("HEAD", asked.method)
            assertEquals("/api/files/a_1f/file?workspace=acme", asked.url.encodedPath + "?" + asked.url.encodedQuery)
        }
    }

    @Test
    fun `signing out revokes this device`() = runTest {
        reply(204)

        api.signOut(Credentials(base, "zkd_secret"))

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/devices/current", request.target)
        assertEquals("Bearer zkd_secret", request.headers["Authorization"])
    }

    @Test
    fun `a server that cannot be reached is told apart from a refusal`() = runTest {
        server.close()

        val error = runCatching { api.me(Credentials(base, "zkd_secret")) }.exceptionOrNull()

        assertTrue("got $error", error is UnreachableException)
        assertEquals(0, unauthorizedCalls)
    }

    @Test
    fun `credentials never print their token`() {
        assertFalse(Credentials(base, "zkd_secret").toString().contains("zkd_secret"))
    }
}
