package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.UnreachableException
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HttpPushRelayTest {
    private val server = MockWebServer()
    private lateinit var relay: HttpPushRelay

    @Before
    fun start() {
        server.start()
        relay = HttpPushRelay(OkHttpClient(), server.url("/").toString().trimEnd('/') + "/")
    }

    @After
    fun stop() = server.close()

    private fun reply(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    @Test
    fun `the Firebase token goes to register and the endpoint comes back`() = runBlocking {
        reply(200, """{"endpoint":"https://relay.example.test/p/sealed"}""")

        val endpoint = relay.register("fcm-token")

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/register", request.target)
        assertEquals("""{"token":"fcm-token"}""", request.body!!.utf8())
        assertEquals("https://relay.example.test/p/sealed", endpoint)
    }

    @Test
    fun `a refusal or an answer without an endpoint is an error`() = runBlocking {
        reply(500, "{}")
        reply(200, """{"nope":1}""")

        assertTrue(runCatching { relay.register("t") }.exceptionOrNull() is ApiException)
        assertTrue(runCatching { relay.register("t") }.exceptionOrNull() is ApiException)
    }

    @Test
    fun `a relay that cannot be reached is told apart`() = runBlocking {
        server.close()

        assertTrue(runCatching { relay.register("t") }.exceptionOrNull() is UnreachableException)
    }
}
