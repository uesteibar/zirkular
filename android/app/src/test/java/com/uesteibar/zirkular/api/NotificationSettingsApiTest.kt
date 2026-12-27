package com.uesteibar.zirkular.api

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NotificationSettingsApiTest {
    private val server = MockWebServer()
    private val api = ZirkularApi(OkHttpClient())
    private lateinit var credentials: Credentials

    private val settingsJson =
        """{"requests":true,"mentions":false,"replies":true,"quiet":{"enabled":true,"from":"22:00","to":"08:00","weekend":true,"tz":"Europe/Madrid"}}"""

    @Before
    fun start() {
        server.start()
        credentials = Credentials(server.url("/").toString().trimEnd('/'), "zkd_secret")
    }

    @After
    fun stop() = server.close()

    private fun reply(code: Int, body: String = "") =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun sent(): JsonObject = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject

    @Test
    fun `settings are read as the server writes them`() = runTest {
        reply(200, settingsJson)

        val s = api.notificationSettings(credentials)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/me/notifications", request.target)
        assertEquals("Bearer zkd_secret", request.headers["Authorization"])
        // This answer is one of a server from before reminders: it says nothing of due times, which reads as on.
        assertEquals(NotificationSettings(true, false, true, due = true, QuietHours(true, "22:00", "08:00", true, "Europe/Madrid")), s)
    }

    @Test
    fun `due times is read and saved as the server names it`() = runTest {
        reply(200, settingsJson.replace("\"replies\":true", "\"replies\":true,\"due\":false"))

        val saved = api.patchNotificationSettings(credentials, NotificationSettingsPatch(tz = "Europe/Madrid", due = false))

        assertFalse(sent().getValue("due").jsonPrimitive.boolean)
        assertFalse(saved.due)
    }

    @Test
    fun `a patch sends only what changed and always this phone's time zone`() = runTest {
        reply(200, settingsJson)

        api.patchNotificationSettings(credentials, NotificationSettingsPatch(mentions = false, tz = "Europe/Madrid"))

        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/me/notifications", request.target)
        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals(setOf("mentions", "quiet"), body.keys)
        assertFalse(body.getValue("mentions").jsonPrimitive.boolean)
        assertEquals(setOf("tz"), body.getValue("quiet").jsonObject.keys)
        assertEquals("Europe/Madrid", body.getValue("quiet").jsonObject.getValue("tz").jsonPrimitive.content)
    }

    @Test
    fun `a quiet hours patch carries the times and the weekend with the zone`() = runTest {
        reply(200, settingsJson)

        api.patchNotificationSettings(
            credentials,
            NotificationSettingsPatch(tz = "Europe/Madrid", quietEnabled = true, quietFrom = "21:30", quietTo = "07:00", quietWeekend = false),
        )

        val quiet = sent().getValue("quiet").jsonObject
        assertEquals(setOf("enabled", "from", "to", "weekend", "tz"), quiet.keys)
        assertEquals("21:30", quiet.getValue("from").jsonPrimitive.content)
        assertTrue(quiet.getValue("enabled").jsonPrimitive.boolean)
    }

    @Test
    fun `this phone registers its endpoint and keys`() = runTest {
        reply(200, """{"push":{"enabled":true,"created_at":1700000000000}}""")

        api.putPush(credentials, PushSubscription("https://relay.example.test/p/abc", "p256", "auth"))

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/devices/current/push", request.target)
        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals("https://relay.example.test/p/abc", body.getValue("endpoint").jsonPrimitive.content)
        assertEquals("p256", body.getValue("p256dh").jsonPrimitive.content)
        assertEquals("auth", body.getValue("auth").jsonPrimitive.content)
    }

    @Test
    fun `turning push off deletes this phone's subscription`() = runTest {
        reply(204)

        api.deletePush(credentials)

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/devices/current/push", request.target)
    }

    @Test
    fun `a device row says whether it gets pushes`() {
        val d = ZkJson.decodeFromString(Device.serializer(), """{"id":"d_1","name":"Pixel","platform":"android","push":true}""")
        val old = ZkJson.decodeFromString(Device.serializer(), """{"id":"d_1","name":"Pixel","platform":"android"}""")

        assertTrue(d.push)
        assertFalse(old.push)
    }
}
