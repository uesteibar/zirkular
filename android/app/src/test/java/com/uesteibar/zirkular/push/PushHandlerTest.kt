package com.uesteibar.zirkular.push

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.session.AesGcmBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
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
    private val bo = Member(id = "m_bo", kind = "human", name = "Bo", short = "Bo", avatar = "BO")
    /** How the author is looked up: a test replaces it. */
    private var author: suspend (slug: String?, actorId: String) -> Member? = { _, id -> bo.takeIf { id == bo.id } }
    private val handler by lazy {
        PushHandler(store, object : PushNotifications {
            override fun show(spec: NotificationSpec) { shown += spec }
            override fun clear(tag: String) { cleared += tag }
        }, otherWorkspace = { slug -> "Work".takeIf { slug == "work" } }, author = { slug, id -> author(slug, id) }, lookups = scope)
    }

    private fun by(actorId: String) = show.replace("\"actor\":\"Tenex\"", "\"actor\":\"Tenex\",\"actor_id\":\"$actorId\"")

    private suspend fun deliver(plain: String) = handler.handle(WebPushSender.encryptBase64Url(keys, plain))

    @Test
    fun `a show carries the member who wrote the newest item`() = runBlocking {
        on()

        deliver(by("m_bo"))

        assertEquals(bo, shown.single().author)
    }

    @Test
    fun `a member the phone does not know, or a server that names none, shows without one`() = runBlocking {
        on()

        deliver(by("m_who"))
        deliver(show)

        assertEquals(listOf(null, null), shown.map { it.author })
    }

    @Test
    fun `a lookup that fails still shows the notification, once`() = runBlocking {
        on()
        author = { _, _ -> throw IOException("unreadable") }

        deliver(by("m_bo"))

        assertNull(shown.single().author)
    }

    @Test
    fun `a lookup that does not end, even one that cannot be cancelled, is not waited for`() = runBlocking {
        on()
        val never = CountDownLatch(1)
        author = { _, _ ->
            never.await()
            bo
        }

        withTimeout(PushHandler.AUTHOR_WAIT_MS * 3) { deliver(by("m_bo")) }

        assertNull(shown.single().author)
        never.countDown()
    }

    @Test
    fun `a reminder is nobody's words, and no author is looked up`() = runBlocking {
        on()
        val asked = mutableListOf<String>()
        author = { _, id -> bo.also { asked += id } }

        deliver(
            """{"v":1,"type":"show","issue":"HOM-14","title":"Water the plants","count":1,"alert":true,
            "newest":{"kind":"due","actor":"","actor_id":"","text":"Due now · 15:00","due_at":1798380000000},"open":{"issue":"HOM-14"}}""",
        )

        assertEquals(PushChannel.Due, shown.single().channel)
        assertNull(shown.single().author)
        assertEquals(emptyList<String>(), asked)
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
