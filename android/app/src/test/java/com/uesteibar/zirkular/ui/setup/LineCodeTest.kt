package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.api.ConnectCode
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TEN_MINUTES = 600_000L

@OptIn(ExperimentalCoroutinesApi::class)
class LineCodeTest {
    private var kept: Kept? = Kept(way = Way.Agent)
    private var made = 0
    private var asleep = 0L
    private var offline = false
    private var lasts = TEN_MINUTES

    private fun TestScope.now() = testScheduler.currentTime + asleep
    private fun TestScope.code() = LineCode({ kept }, { change -> kept = (kept ?: Kept()).change() }, {
        if (offline) throw IOException("no connection")
        ConnectCode("CODE-${++made}", now() + lasts)
    }, { now() })

    private fun TestScope.look(code: LineCode): Job = backgroundScope.launch { code.follow() }.also { runCurrent() }

    @Test
    fun `a code that is still valid is used again`() = runTest {
        kept = Kept(code = "OLD-1", until = TEN_MINUTES, sharedAt = 5)
        look(code())
        assertEquals("OLD-1", kept?.code)
        assertEquals(0, made)
    }

    @Test
    fun `one that runs out is replaced, and has not been shared`() = runTest {
        val code = code()
        look(code)
        assertFalse("the first one replaces nothing", code.isRenewed)
        kept = kept?.copy(sharedAt = now())
        advanceTimeBy(TEN_MINUTES + 1_000)
        runCurrent()
        assertEquals("CODE-2", kept?.code)
        assertNull(kept?.sharedAt)
        assertEquals(Way.Agent, kept?.way)
        assertTrue(code.isRenewed)
    }

    @Test
    fun `one that ran out while nobody looked is replaced when they are back`() = runTest {
        val code = code()
        look(code).cancel()
        asleep = 2 * TEN_MINUTES
        runCurrent()
        assertEquals("nobody looks: no new one", 1, made)
        look(code)
        assertEquals("CODE-2", kept?.code)
        assertTrue(code.isRenewed)
    }

    @Test
    fun `after a restart too, the new one is said to be new`() = runTest {
        kept = Kept(code = "OLD-1", until = 0, sharedAt = 5)
        asleep = 1
        val code = code()
        look(code)
        assertEquals("CODE-1", kept?.code)
        assertTrue(code.isRenewed)
    }

    @Test
    fun `without a connection it says so, and works again on the next try`() = runTest {
        offline = true
        val code = code()
        look(code)
        assertTrue(code.hasFailed)
        assertNull(kept?.code)
        offline = false
        look(code)
        assertFalse(code.hasFailed)
        assertEquals("CODE-1", kept?.code)
        assertFalse(code.isRenewed)
    }

    @Test
    fun `a phone with a fast clock does not ask for one after the other`() = runTest {
        lasts = -TEN_MINUTES
        look(code())
        advanceTimeBy(50_000)
        runCurrent()
        assertEquals(1, made)
    }

    @Test
    fun `the line names the server of this phone and the way`() {
        assertEquals("Set me up on Zirkular: read https://z.example/start/BTQ-YNM and do what it says.", lineFor("https://z.example", "BTQ-YNM", Way.Agent))
        assertEquals("Set me up on Zirkular: read https://z.example/start/BTQ-YNM/self and do what it says.", lineFor("https://z.example", "BTQ-YNM", Way.Self))
    }
}
