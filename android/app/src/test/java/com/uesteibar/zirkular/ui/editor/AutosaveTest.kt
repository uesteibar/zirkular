package com.uesteibar.zirkular.ui.editor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutosaveTest {
    @Test
    fun `typing saves once, after the pause, with the last text`() = runTest {
        val written = mutableListOf<String>()
        val save = Autosave<String>(this, write = { written += it; true }, onFailure = {})
        save.change("a")
        advanceTimeBy(300)
        save.change("ab")
        advanceTimeBy(300)
        assertTrue(written.isEmpty())
        advanceTimeBy(300)
        assertEquals(listOf("ab"), written)
    }

    @Test
    fun `leaving the field saves at once, and text already saved is not written again`() = runTest {
        val written = mutableListOf<String>()
        val save = Autosave<String>(this, write = { written += it; true }, onFailure = {})
        save.change("a")
        save.flush().join()
        save.flush().join()
        advanceUntilIdle()
        assertEquals(listOf("a"), written)
    }

    @Test
    fun `text typed again is written again, as someone may have changed it since`() = runTest {
        val written = mutableListOf<String>()
        val save = Autosave<String>(this, write = { written += it; true }, onFailure = {})
        save.change("Mine")
        advanceUntilIdle()
        save.change("Mine")
        advanceUntilIdle()
        assertEquals(listOf("Mine", "Mine"), written)
    }

    @Test
    fun `text is pending until a write goes through, and dropped text is never written`() = runTest {
        var online = false
        val written = mutableListOf<String>()
        var retry: (() -> Unit)? = null
        val save = Autosave<String>(this, write = { if (online) written += it; online }, onFailure = { retry = it })
        save.change("a")
        save.flush().join()
        assertEquals("a", save.pending)
        save.drop()
        assertNull(save.pending)
        online = true
        retry!!.invoke()
        save.flush().join()
        advanceUntilIdle()
        assertTrue(written.isEmpty())
    }

    @Test
    fun `one write at a time, and the one after reads the newest text`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val written = mutableListOf<String>()
        var running = 0
        var overlapped = false
        val save = Autosave<String>(this, write = {
            running++
            if (running > 1) overlapped = true
            if (written.isEmpty()) gate.await()
            written += it
            running--
            true
        }, onFailure = {})
        save.change("a")
        advanceTimeBy(600)
        save.change("ab")
        save.change("abc")
        advanceTimeBy(600)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("a", "abc"), written)
        assertTrue(!overlapped)
    }

    @Test
    fun `a failed write offers a retry that writes the same text`() = runTest {
        var attempts = 0
        var retry: (() -> Unit)? = null
        val save = Autosave<String>(this, write = { attempts++; attempts > 1 }, onFailure = { retry = it })
        save.change("a")
        save.flush().join()
        assertEquals(1, attempts)
        retry!!.invoke()
        advanceUntilIdle()
        assertEquals(2, attempts)
    }
}
