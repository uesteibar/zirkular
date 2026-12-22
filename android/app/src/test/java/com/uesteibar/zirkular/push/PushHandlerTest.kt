package com.uesteibar.zirkular.push

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.session.AesGcmBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class PushHandlerTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val keys = WebPushCrypto.generateKeys()
    private val store by lazy {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        PushStore(PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "push.preferences_pb") }, AesGcmBox { key })
    }
    private val shown = mutableListOf<NotificationSpec>()
    private val cleared = mutableListOf<String>()
    private val handler by lazy {
        PushHandler(store, object : PushNotifications {
            override fun show(spec: NotificationSpec) { shown += spec }
            override fun clear(tag: String) { cleared += tag }
        }, otherWorkspace = { slug -> "Work".takeIf { slug == "work" } })
    }

    @After
    fun close() = scope.cancel()

    private val show = """{"v":1,"type":"show","issue":"ZIR-12","title":"Ship push","count":2,"alert":true,
        "newest":{"kind":"request","actor":"Tenex","text":"Approve?"},"open":{"request":"r_9f2"}}"""

    private suspend fun on() = store.save(PushState(keys, "https://relay.example.test/p/x", "fp"))

    @Test
    fun `an encrypted show becomes a notification, with no network involved`() = runBlocking {
        on()

        handler.handle(WebPushSender.encryptBase64Url(keys, show))

        assertEquals(1, shown.size)
        assertEquals("ZIR-12 Ship push", shown.single().title)
        assertEquals("Tenex: Approve? · 2 new", shown.single().text)
        assertEquals("zirkular://request/r_9f2", shown.single().link)
    }

    @Test
    fun `a push from another workspace carries its name, and its clear finds it again`() = runBlocking {
        on()

        handler.handle(WebPushSender.encryptBase64Url(keys, show.replace("\"title\"", "\"workspace\":\"work\",\"title\"")))
        handler.handle(WebPushSender.encryptBase64Url(keys, """{"v":1,"type":"clear","issue":"ZIR-12","workspace":"work"}"""))

        assertEquals("Work", shown.single().workspace)
        assertEquals("zirkular://w/work/request/r_9f2", shown.single().link)
        assertEquals(listOf(shown.single().tag), cleared)
    }

    @Test
    fun `an encrypted clear takes the issue's notification down`() = runBlocking {
        on()

        handler.handle(WebPushSender.encryptBase64Url(keys, """{"v":1,"type":"clear","issue":"ZIR-12"}"""))

        assertEquals(listOf("ZIR-12"), cleared)
        assertTrue(shown.isEmpty())
    }

    @Test
    fun `an unknown version or type does nothing`() = runBlocking {
        on()

        handler.handle(WebPushSender.encryptBase64Url(keys, show.replace("\"v\":1", "\"v\":2")))
        handler.handle(WebPushSender.encryptBase64Url(keys, """{"v":1,"type":"badge"}"""))

        assertTrue(shown.isEmpty() && cleared.isEmpty())
    }

    @Test
    fun `a body for another device, damage, a missing body, or push being off does nothing`() = runBlocking {
        on()
        handler.handle(WebPushSender.encryptBase64Url(WebPushCrypto.generateKeys(), show))
        handler.handle("not-base64-!!")
        handler.handle(null)
        store.wipe()
        handler.handle(WebPushSender.encryptBase64Url(keys, show))

        assertTrue(shown.isEmpty() && cleared.isEmpty())
    }
}
