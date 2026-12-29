package com.uesteibar.zirkular.releases

import java.io.File
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WhatsNewTest {
    @get:Rule val folder = TemporaryFolder()

    private val prefs by lazy { TestPrefs(File(folder.root, "p.preferences_pb")) }

    @After
    fun close() = prefs.close()

    private fun release(version: String) = Release(version, "2027-01-02", listOf(Change("In $version", "It does more.")))

    /** The app as it starts, with a list built in. */
    private suspend fun start(vararg versions: String): WhatsNew =
        WhatsNew(prefs.data, prefs.scope).apply { start(versions.map(::release)) }

    private suspend fun WhatsNew.card() = state.filterNotNull().first().news.card?.version

    @Test
    fun `an update shows its card until it is seen, also after a restart`() = runBlocking {
        start("0.14.0").markAllSeen().join()
        prefs.restart()

        val updated = start("0.15.0", "0.14.0")
        assertEquals("0.15.0", updated.card())
        prefs.restart()
        assertEquals("not seen yet", "0.15.0", start("0.15.0", "0.14.0").card())

        prefs.restart()
        val again = start("0.15.0", "0.14.0")
        again.markAllSeen().join()
        assertNull(again.card())
        prefs.restart()
        assertNull(start("0.15.0", "0.14.0").card())
    }

    @Test
    fun `a phone that never kept a mark shows the newest only`() = runBlocking {
        val news = start("0.15.0", "0.14.0").state.value!!.news
        assertEquals(listOf("0.15.0"), news.list.map { it.version })
    }

    @Test
    fun `a sign-in before the list is read still counts all of it as seen`() = runBlocking {
        val whatsNew = WhatsNew(prefs.data, prefs.scope)
        val marked = whatsNew.markAllSeen()
        whatsNew.start(listOf(release("0.15.0")))
        marked.join()
        assertNull(whatsNew.card())
    }
}
