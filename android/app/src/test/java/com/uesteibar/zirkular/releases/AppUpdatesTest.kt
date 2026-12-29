package com.uesteibar.zirkular.releases

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val HOUR = 60 * 60 * 1000L
private const val SOON_MS = 5_000L

class AppUpdatesTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val prefs by lazy { TestPrefs(File(folder.root, "p.preferences_pb")) }
    private val downloads by lazy { File(folder.root, "updates") }
    private val apk = ByteArray(300_000) { (it % 251).toByte() }
    private var now = 1_000 * HOUR

    @Before
    fun start() = server.start()

    @After
    fun stop() {
        prefs.close()
        server.close()
    }

    /** The app as it starts, on version [running]. */
    private fun app(running: String = "0.14.0", on: CoroutineContext = EmptyCoroutineContext): AppUpdates {
        val base = server.url("/").toString()
        val source = UpdateSource(base + "android.json", running) { it.startsWith(base) }
        return AppUpdates(source, prefs.data, OkHttpClient(), downloads, prefs.scope + on) { now }
    }

    private fun publish(version: String = "0.15.0", sha256: String = apk.toByteString().sha256().hex(), size: Int = apk.size) =
        server.enqueue(
            MockResponse.Builder()
                .body("""{"version": "$version", "url": "${server.url("/$version.apk")}", "sha256": "$sha256", "size": $size}""")
                .build(),
        )

    private fun serve(bytes: ByteArray) = server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())

    private suspend fun AppUpdates.offered() = withTimeout(SOON_MS) { offer.first { it != null } }!!.version

    private suspend inline fun <reified T : Download> AppUpdates.reaches(): T =
        withTimeout(SOON_MS) { download.first { it is T } } as T

    /** An app that was told of 0.15.0. */
    private suspend fun told(on: CoroutineContext = EmptyCoroutineContext): AppUpdates {
        publish()
        return app(on = on).apply {
            askIfDue()
            offered()
        }
    }

    @Test
    fun `it asks once an hour, and a restart does not ask again`() = runBlocking {
        publish()
        val first = app()
        first.askIfDue()
        assertEquals("0.15.0", first.offered())
        first.askIfDue()

        prefs.restart()
        now += HOUR - 1
        val second = app()
        assertEquals("known without asking", "0.15.0", second.offered())
        second.askIfDue()
        assertEquals(1, server.requestCount)

        now += 1
        publish("0.16.0")
        second.askIfDue()
        withTimeout(SOON_MS) { second.offer.first { it?.version == "0.16.0" } }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a clock that went back does not stop it`() = runBlocking {
        told()
        now -= 2 * HOUR
        publish("0.16.0")
        app().askIfDue()
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `it says which version asks, and nothing else of the phone`() = runBlocking {
        told()
        assertEquals("Zirkular-Android/0.14.0", server.takeRequest().headers["User-Agent"])
    }

    @Test
    fun `a failure is silent, keeps what is known and waits for the next hour`() = runBlocking {
        val app = told()
        now += HOUR
        for (answer in listOf(MockResponse(code = 404), MockResponse(body = "<html>"), MockResponse(body = " ".repeat(65 * 1024) + "{}"))) {
            server.enqueue(answer)
            app.askIfDue()
            now += HOUR - 1
            app.askIfDue()
            assertEquals("0.15.0", app.offered())
            now += 1
        }
        assertEquals(4, server.requestCount)
        server.close()
        app.askIfDue()
        assertEquals("0.15.0", app.offered())
    }

    @Test
    fun `the running version is no update`() = runBlocking {
        told()
        prefs.restart()
        val updated = app(running = "0.15.0")
        updated.start()
        assertNull(updated.offer.value)
    }

    @Test
    fun `a hidden version stays away until the next one`() = runBlocking {
        val app = told()
        app.hide("0.15.0")
        withTimeout(SOON_MS) { app.offer.first { it == null } }
        now += HOUR
        publish("0.16.0")
        app.askIfDue()
        assertEquals("0.16.0", app.offered())
    }

    @Test
    fun `turned off it neither asks nor tells, and on again it does`() = runBlocking {
        val app = told()
        app.setChecks(false)
        withTimeout(SOON_MS) { app.offer.first { it == null } }
        now += HOUR
        app.askIfDue()
        assertEquals(1, server.requestCount)

        publish("0.16.0")
        app.setChecks(true)
        withTimeout(SOON_MS) { app.offer.first { it?.version == "0.16.0" } }
        assertEquals("turning it on asks when an hour has passed", 2, server.requestCount)
    }

    @Test
    fun `a build that has nowhere to ask never does`() = runBlocking {
        val app = AppUpdates(null, prefs.data, OkHttpClient(), downloads, prefs.scope) { now }
        app.askIfDue()
        assertFalse(app.available)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `the download is the published file, and is kept until it is installed`() = runBlocking {
        val app = told()
        serve(apk)
        app.get()
        assertArrayEquals(apk, app.reaches<Download.Ready>().apk.readBytes())

        // Allowing installs can end the app: the next start finds the file.
        prefs.restart()
        val next = app()
        next.start()
        next.get()
        assertArrayEquals(apk, next.reaches<Download.Ready>().apk.readBytes())
        assertEquals("the file is not downloaded twice", 2, server.requestCount)

        prefs.restart()
        app(running = "0.15.0").start()
        assertFalse("the new version removes it", downloads.exists())
    }

    @Test
    fun `a file that was changed on the phone is downloaded again`() = runBlocking {
        val app = told()
        serve(apk)
        app.get()
        val file = app.reaches<Download.Ready>().apk
        file.writeBytes(ByteArray(apk.size))
        serve(apk)
        app.get()
        assertArrayEquals(apk, app.reaches<Download.Ready>().apk.readBytes())
    }

    @Test
    fun `another file than the published one is refused and removed`() = runBlocking {
        val changed = apk.copyOf().also { it[100] = 0 }
        for (bytes in listOf(changed, apk.copyOf(apk.size - 1), apk + 1)) {
            prefs.restart()
            now += HOUR
            val app = told()
            serve(bytes)
            app.get()
            assertEquals(UpdateProblem.Wrong, app.reaches<Download.Failed>().problem)
            assertEquals("nothing stays", emptyList<String>(), downloads.list().orEmpty().toList())
        }
    }

    @Test
    fun `a longer answer with no length is cut off at the published size`() = runBlocking {
        val app = told()
        server.enqueue(MockResponse.Builder().chunkedBody(Buffer().write(apk + apk), 8_192).build())
        app.get()
        assertEquals(UpdateProblem.Wrong, app.reaches<Download.Failed>().problem)
    }

    @Test
    fun `a download that fails says so, and another try works`() = runBlocking {
        val app = told()
        server.enqueue(MockResponse(code = 503))
        app.get()
        assertEquals(UpdateProblem.Unreachable, app.reaches<Download.Failed>().problem)
        app.forgetFailure()
        assertEquals(Download.Idle, app.download.value)
        serve(apk)
        app.get()
        app.reaches<Download.Ready>()
        Unit
    }

    @Test
    fun `another try counts from the moment a failure shows`() = runBlocking {
        val app = told()
        server.enqueue(MockResponse(code = 503))
        serve(apk)
        // Unconfined: it runs inside the change of state, before the download that failed has wound up.
        val again = launch(Dispatchers.Unconfined) {
            app.download.first { it is Download.Failed }
            app.get()
        }
        app.get()
        again.join()
        app.reaches<Download.Ready>()
        Unit
    }

    @Test
    fun `it can be stopped before it has begun`() = runBlocking {
        val oneThread = Dispatchers.Default.limitedParallelism(1)
        val app = told(on = oneThread)
        withContext(oneThread) {
            app.get()
            app.cancel()
        }
        app.reaches<Download.Idle>()
        serve(apk)
        app.get()
        app.reaches<Download.Ready>()
        Unit
    }

    @Test
    fun `it can be stopped, and started again`() = runBlocking {
        val app = told()
        server.enqueue(MockResponse.Builder().body(Buffer().write(apk)).throttleBody(1_000, 1, TimeUnit.SECONDS).build())
        app.get()
        withTimeout(SOON_MS) { app.download.first { it is Download.Running && it.share > 0 } }
        app.cancel()
        app.reaches<Download.Idle>()
        serve(apk)
        app.get()
        app.reaches<Download.Ready>()
        assertTrue(downloads.list().orEmpty().none { it.endsWith(".part") })
    }
}
