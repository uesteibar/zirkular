package com.uesteibar.zirkular.text

import com.uesteibar.zirkular.ui.editor.SAVE_DELAY_MS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The rules of a title or description typed in place; the web's `textOverwrite.test.tsx` has the same cases. */
@OptIn(ExperimentalCoroutinesApi::class)
class TextFieldTest {
    private val written = mutableListOf<String>()
    private var online = true
    private var retry: (() -> Unit)? = null

    private fun TestScope.field(stored: String = "Old", draft: Draft? = null) = TextField(
        stored = stored,
        scope = this,
        write = { if (online) written += it; online },
        onFailure = { retry = it },
        draft = draft,
    )

    private fun TextField.typeAll(text: String) = type(text, text)

    @Test
    fun `with the caret and nothing typed the field follows the server, and leaving it writes nothing`() = runTest {
        val field = field()
        field.focus()
        field.moved("Theirs", "m_bo")
        assertEquals("Theirs", field.shown)
        field.blur()
        advanceUntilIdle()
        assertEquals("Theirs", field.shown)
        assertEquals(emptyList<String>(), written)
        assertNull(field.theirs)
    }

    @Test
    fun `typed text stays on screen and someone else's change is kept beside it`() = runTest {
        val field = field()
        field.focus()
        field.typeAll("Mine")
        field.moved("Theirs", "m_bo")
        assertEquals("Mine", field.shown)
        assertEquals(Theirs("Theirs", "m_bo"), field.theirs)
        field.blur()
        advanceUntilIdle()
        assertEquals(listOf("Mine"), written)
        assertEquals("Mine", field.shown)
    }

    @Test
    fun `the next caret with nothing unsaved shows the server, so a letter cannot write the old text over theirs`() = runTest {
        val field = field()
        field.focus()
        field.typeAll("Mine")
        advanceUntilIdle()
        field.moved("Theirs", "m_bo")
        field.blur()
        assertEquals("Mine", field.shown)
        field.focus()
        assertEquals("Theirs", field.shown)
        assertNull(field.theirs)
    }

    @Test
    fun `text typed again after someone's change is written again`() = runTest {
        val field = field()
        field.focus()
        field.typeAll("Mine")
        advanceUntilIdle()
        field.blur()
        field.moved("Theirs", "m_bo")
        field.focus()
        field.typeAll("Mine")
        advanceUntilIdle()
        assertEquals(listOf("Mine", "Mine"), written)
    }

    @Test
    fun `my own text coming back is nobody's edit, trimmed or not`() = runTest {
        val field = field()
        field.focus()
        field.typeAll("Mine ")
        field.moved("Mine", null)
        assertNull(field.theirs)
        assertEquals("Mine ", field.shown)
    }

    @Test
    fun `the screen going back after a failed write is nobody's edit`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        val field = TextField("Old", this, write = { gate.await() }, onFailure = {})
        field.focus()
        field.typeAll("Mine")
        field.blur()
        advanceUntilIdle()
        field.moved("Mine", null)
        field.moved("Old", null)
        gate.complete(false)
        advanceUntilIdle()
        assertNull(field.theirs)
        assertEquals("Mine", field.shown)
    }

    @Test
    fun `a write that starts before a failed one has left the screen does not make my text someone else's`() = runTest {
        val gates = mutableListOf<CompletableDeferred<Boolean>>()
        val field = TextField("Old", this, write = { CompletableDeferred<Boolean>().also(gates::add).await() }, onFailure = {})
        field.focus()
        field.typeAll("Mine")
        advanceUntilIdle()
        field.moved("Mine", null)
        field.typeAll("Mine too")
        field.blur()
        gates[0].complete(false)
        advanceUntilIdle()
        // The second write is on its way, and only now the screen is back to the old text.
        field.moved("Old", null)
        assertEquals(2, gates.size)
        assertNull(field.theirs)
        assertEquals("Mine too", field.shown)
        gates[1].complete(false)
    }

    @Test
    fun `a draft kept while a write shows my text is restored over the text the server holds`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        val field = TextField("Old", this, write = { gate.await() }, onFailure = {})
        field.focus()
        // The space typed first trims to the old text itself.
        field.typeAll("Old ")
        field.typeAll("Old mine")
        advanceUntilIdle()
        field.moved("Old mine", null)
        val kept = field.draft()
        gate.complete(false)

        val restored = field("Old", kept)
        restored.moved("Old", null)
        assertNull(restored.theirs)
        assertEquals("Old mine", restored.shown)
    }

    @Test
    fun `a failed write keeps the text, and Retry writes it`() = runTest {
        val field = field()
        online = false
        field.focus()
        field.typeAll("Mine")
        field.blur()
        advanceUntilIdle()
        assertEquals("Mine", field.shown)
        assertEquals("Mine", field.unsaved)
        online = true
        retry!!.invoke()
        advanceUntilIdle()
        assertEquals(listOf("Mine"), written)
        assertNull(field.unsaved)
    }

    @Test
    fun `use theirs drops my unsaved text, which no later flush or Retry writes`() = runTest {
        val field = field()
        online = false
        field.focus()
        field.typeAll("Mine")
        field.blur()
        advanceUntilIdle()
        field.moved("Theirs", "m_bo")
        online = true
        field.useTheirs()
        advanceUntilIdle()
        retry!!.invoke()
        field.flush().join()
        assertEquals(listOf("Theirs"), written)
        assertEquals("Theirs", field.shown)
        assertNull(field.theirs)
    }

    @Test
    fun `a field left empty saves nothing and shows the server again`() = runTest {
        val field = field()
        field.focus()
        field.type("", null)
        assertEquals("", field.shown)
        field.blur()
        advanceUntilIdle()
        assertEquals("Old", field.shown)
        assertEquals(emptyList<String>(), written)
    }

    @Test
    fun `the writer is named when the history comes after the text`() = runTest {
        val field = field()
        field.focus()
        field.typeAll("Mine")
        field.moved("Theirs", null)
        field.moved("Theirs", "m_bo")
        assertEquals("m_bo", field.theirs?.by)
    }

    @Test
    fun `a restored draft keeps my text and shows a change made meanwhile`() = runTest {
        val before = field()
        online = false
        before.focus()
        before.typeAll("Mine")
        before.blur()
        advanceUntilIdle()

        val after = field(stored = "Old", draft = before.draft())
        assertEquals("Mine", after.shown)
        assertEquals("Mine", after.unsaved)
        after.moved("Theirs", "m_bo")
        online = true
        after.flush().join()
        assertEquals(listOf("Mine"), written)
        assertEquals("Mine", after.shown)
        assertEquals(Theirs("Theirs", "m_bo"), after.theirs)
    }

    @Test
    fun `a restored draft the server already holds is not someone else's edit`() = runTest {
        val before = field()
        online = false
        before.focus()
        before.typeAll("Mine")
        advanceUntilIdle()

        val after = field(stored = "Mine", draft = before.draft())
        after.moved("Mine", null)
        assertNull(after.theirs)
    }

    @Test
    fun `nothing to keep once the text is saved and nobody else wrote`() = runTest {
        val field = field()
        field.focus()
        field.typeAll("Mine")
        testScheduler.advanceTimeBy(SAVE_DELAY_MS + 1)
        advanceUntilIdle()
        assertNull(field.draft())
    }
}
