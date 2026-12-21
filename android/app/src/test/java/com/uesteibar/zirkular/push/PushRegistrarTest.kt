package com.uesteibar.zirkular.push

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.session.AesGcmBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class PushRegistrarTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var store: PushStore
    private lateinit var creds: Credentials
    private var token: String? = "fcm-token-1"
    private var relayCalls = mutableListOf<String>()
    private var relayFails = false
    private var signedInAs: Credentials? = null
    private lateinit var registrar: PushRegistrar

    @Before
    fun start() {
        server.start()
        creds = Credentials(server.url("/").toString().trimEnd('/'), "zkd_one")
        signedInAs = creds
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        store = PushStore(PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "push.preferences_pb") }, AesGcmBox { key })
        registrar = PushRegistrar(
            api = ZirkularApi(OkHttpClient()),
            store = store,
            tokens = PushTokenSource { token },
            relay = PushRelay { t ->
                relayCalls += t
                if (relayFails) throw UnreachableException(java.io.IOException("relay down"))
                "https://relay.example.test/p/sealed-$t"
            },
            credentials = { signedInAs },
        )
    }

    @After
    fun stop() {
        server.close()
        scope.cancel()
    }

    private fun reply(code: Int, body: String = "") =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private val pushed = """{"push":{"enabled":true,"created_at":1}}"""

    @Test
    fun `turning on makes keys, asks the relay for an endpoint and gives the server the public half`() = runBlocking {
        reply(200, pushed)

        registrar.turnOn()

        assertEquals(listOf("fcm-token-1"), relayCalls)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/devices/current/push", request.target)
        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        val state = store.load()!!
        assertEquals("https://relay.example.test/p/sealed-fcm-token-1", body.getValue("endpoint").jsonPrimitive.content)
        assertEquals(state.keys.p256dh, body.getValue("p256dh").jsonPrimitive.content)
        assertEquals(state.keys.authSecret, body.getValue("auth").jsonPrimitive.content)
        assertEquals("https://relay.example.test/p/sealed-fcm-token-1", state.endpoint)
        assertTrue(registrar.enabled())
    }

    @Test
    fun `a turn on that fails leaves push off with no keys kept`() = runBlocking {
        relayFails = true

        val error = runCatching { registrar.turnOn() }.exceptionOrNull()

        assertNotNull(error)
        assertNull(store.load())
        assertFalse(registrar.enabled())
    }

    @Test
    fun `a refusal from the server leaves push off`() = runBlocking {
        reply(400, """{"error":{"code":"invalid","message":"no"}}""")

        val error = runCatching { registrar.turnOn() }.exceptionOrNull()

        assertTrue(error is ApiException)
        assertNull(store.load())
    }

    @Test
    fun `no Firebase token means push cannot turn on`() = runBlocking {
        token = null

        val error = runCatching { registrar.turnOn() }.exceptionOrNull()

        assertTrue(error is PushUnavailableException)
        assertEquals(0, server.requestCount)
        assertNull(store.load())
    }

    @Test
    fun `turning off deletes the subscription and forgets the keys`() = runBlocking {
        reply(200, pushed)
        registrar.turnOn()
        reply(204)

        registrar.turnOff()

        server.takeRequest()
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/devices/current/push", request.target)
        assertNull(store.load())
    }

    @Test
    fun `a turn off that cannot reach the server keeps push on`() = runBlocking {
        reply(200, pushed)
        registrar.turnOn()
        server.close()

        val error = runCatching { registrar.turnOff() }.exceptionOrNull()

        assertTrue(error is UnreachableException)
        assertNotNull(store.load())
    }

    @Test
    fun `a new Firebase token registers again with the same keys`() = runBlocking {
        reply(200, pushed)
        registrar.turnOn()
        val before = store.load()!!
        reply(200, pushed)

        registrar.onNewToken("fcm-token-2")

        assertEquals(listOf("fcm-token-1", "fcm-token-2"), relayCalls)
        val after = store.load()!!
        assertEquals("https://relay.example.test/p/sealed-fcm-token-2", after.endpoint)
        assertEquals(before.keys.p256dh, after.keys.p256dh)
    }

    @Test
    fun `a new token while push is off does nothing`() = runBlocking {
        registrar.onNewToken("fcm-token-2")

        assertTrue(relayCalls.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `app start registers again when the endpoint is missing, and not when all is in place`() = runBlocking {
        reply(200, pushed)
        registrar.turnOn()
        store.save(store.load()!!.copy(endpoint = null))
        reply(200, pushed)

        registrar.ensureRegistered()
        registrar.ensureRegistered()

        assertEquals(2, relayCalls.size)
        assertEquals(2, server.requestCount)
        assertNotNull(store.load()!!.endpoint)
    }

    @Test
    fun `after pairing again, the new device token gets its own registration`() = runBlocking {
        reply(200, pushed)
        registrar.turnOn()
        signedInAs = Credentials(creds.server, "zkd_two")
        reply(200, pushed)

        registrar.ensureRegistered()

        assertEquals(2, server.requestCount)
        server.takeRequest()
        assertEquals("Bearer zkd_two", server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `app start never throws when the network is down, it tries again next time`() = runBlocking {
        reply(200, pushed)
        registrar.turnOn()
        store.save(store.load()!!.copy(endpoint = null))
        relayFails = true

        registrar.ensureRegistered()

        assertTrue(registrar.enabled())
    }

    @Test
    fun `signing out forgets the keys`() = runBlocking {
        reply(200, pushed)
        registrar.turnOn()

        registrar.wipe()

        assertNull(store.load())
        assertFalse(registrar.enabled())
    }

    @Test
    fun `a failed turn on reports why by type`() = runBlocking {
        relayFails = true
        try {
            registrar.turnOn()
            fail()
        } catch (e: UnreachableException) {
            // the caller shows "Could not reach the server" or similar
        }
    }
}
