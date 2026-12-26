package com.uesteibar.zirkular.api

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

private const val KEY = "k-acme-1"

/** OkHttp sends a POST again by itself when a pooled connection dies under it: the key is what posts it once. */
class CommentResendTest {
    private val server = MockWebServer()
    private val api = ZirkularApi(OkHttpClient())
    private lateinit var creds: Credentials

    @Before
    fun start() {
        server.start()
        creds = Credentials(server.url("/").toString().trimEnd('/'), "zkd_tok")
    }

    @After
    fun stop() = server.close()

    private fun ok() = server.enqueue(MockResponse.Builder().code(200).body("""{"events":[]}""").build())

    @Test
    fun `a comment sent again by the http client carries the same key`() = runTest {
        ok()
        api.comment(creds, "ZIR-1", "Acme", idempotencyKey = "warms-the-pool")
        server.takeRequest()
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        ok()

        api.comment(creds, "ZIR-1", "Acme", idempotencyKey = KEY)

        assertEquals(3, server.requestCount)
        val keys = List(2) { server.takeRequest().headers["Idempotency-Key"] }
        assertEquals(listOf(KEY, KEY), keys)
    }

    private val issue = NewIssue(projectId = "p1", title = "Acme")

    @Test
    fun `an issue create sent again by the http client carries the same key`() = runTest {
        ok()
        runCatching { api.createIssue(creds, issue, "warms-the-pool") }
        server.takeRequest()
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        ok()

        runCatching { api.createIssue(creds, issue, KEY) }

        assertEquals(3, server.requestCount)
        val keys = List(2) { server.takeRequest().headers["Idempotency-Key"] }
        assertEquals(listOf(KEY, KEY), keys)
    }

    @Test
    fun `every create and upload goes out with a key of its own when its caller keeps none`() = runTest {
        val creates: List<suspend () -> Any> = listOf(
            { api.createIssue(creds, issue) },
            { api.createRecurrence(creds, "p1", NewRecurrence(text = "every day", tz = "UTC", title = "Acme")) },
            { api.createEpic(creds, "p1", "Acme") },
            { api.uploadFile(creds, "ZIR-1", "a.txt", "text/plain", byteArrayOf(1)) },
        )
        val keys = (creates + creates).map { create ->
            ok()
            // The answer is not what is looked at here, only what went out.
            runCatching { create() }
            server.takeRequest().headers["Idempotency-Key"]
        }
        assertEquals(keys.size, keys.filterNotNull().distinct().size)
    }
}
