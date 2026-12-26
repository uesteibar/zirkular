package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.UnreachableException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class SyncStreamTest {
    private val server = MockWebServer()
    private var unauthorized: Credentials? = null
    private lateinit var base: String
    private lateinit var creds: Credentials
    private lateinit var stream: OkHttpSyncStream

    @Before
    fun start() {
        server.start()
        base = server.url("/").toString().trimEnd('/')
        creds = Credentials(base, "zkd_tok")
        stream = OkHttpSyncStream(OkHttpClient(), onUnauthorized = { unauthorized = it })
    }

    @After
    fun stop() = server.close()

    @Test
    fun parsesEventsSkipsKeepAliveAndSendsAuthAndAfterParam() = runBlocking {
        val sseBody = buildString {
            append(": keep-alive\n\n")
            append("id: 5\n")
            append("""data: {"seq":5,"at":1000,"actor":"m1","kind":"label.created","payload":{"name":"bug"}}""")
            append("\n\n")
            append("id: 6\n")
            append("data: {\"seq\":6,\"at\":1001,\"actor\":\"m1\",\n")
            append("data: \"kind\":\"label.created\",\"payload\":{\"name\":\"docs\"}}\n\n")
        }
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/event-stream")
                .body(sseBody)
                .build(),
        )

        val items = stream.follow(creds, after = 4).toList()

        val req = server.takeRequest()
        assertEquals("/api/sync?after=4", req.target)
        assertEquals("Bearer zkd_tok", req.headers["Authorization"])
        assertEquals("text/event-stream", req.headers["Accept"])

        assertEquals(StreamItem.Opened, items.first())
        val events = items.filterIsInstance<StreamItem.Events>().flatMap { it.events }
        assertEquals(listOf(5L, 6L), events.map { it.seq })
        assertEquals("label.created", events[0].kind)
        assertEquals("label.created", events[1].kind)
    }

    @Test
    fun aGatewayInFrontOfAServerThatIsAwayIsUnreachable() = runBlocking {
        server.enqueue(MockResponse.Builder().code(502).build())

        val failed = runCatching { stream.follow(creds, after = 0).toList() }.exceptionOrNull()

        assertTrue("$failed", failed is UnreachableException)
    }

    @Test
    fun unauthorizedCallsHandlerAndThrows401() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .code(401)
                .addHeader("Content-Type", "application/json")
                .body("""{"error":{"code":"unauthorized","message":"token revoked"}}""")
                .build(),
        )

        try {
            stream.follow(creds, after = 10).toList()
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertTrue(e.unauthorized)
            assertEquals("token revoked", e.message)
        }
        assertEquals(creds, unauthorized)
    }

    @Test
    fun malformedJsonEmitsMalformedInsteadOfCrashing() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/event-stream")
                .body("data: {not-json}\n\n")
                .build(),
        )

        val items = stream.follow(creds, after = 0).toList()

        assertEquals(StreamItem.Opened, items[0])
        assertTrue(items[1] is StreamItem.Malformed)
    }

    @Test
    fun unreachableServerThrowsUnreachableException() = runBlocking {
        server.close()
        try {
            stream.follow(creds, after = 0).toList()
            fail("expected UnreachableException")
        } catch (_: UnreachableException) {
            // expected
        }
    }
}
