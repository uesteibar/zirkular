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
}
