package com.uesteibar.zirkular.ui.repeat

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RecurrencePreviewBody
import com.uesteibar.zirkular.ui.repeat.RepeatTest.Companion.EXAMPLES
import com.uesteibar.zirkular.ui.repeat.RepeatTest.Companion.PREVIEW
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The typing cases of web/src/ui/repeat.test.ts. */
@OptIn(ExperimentalCoroutinesApi::class)
class RepeatPreviewerTest {
    private val asked = mutableListOf<RecurrencePreviewBody>()

    private fun TestScope.previewer(answer: suspend (RecurrencePreviewBody) -> RecurrencePreview = { PREVIEW }) =
        RepeatPreviewer(backgroundScope) { body -> asked += body; answer(body) }

    @Test
    fun `asks once the typing pauses, with only the last text`() = runTest {
        val p = previewer()
        p.type("e", null)
        advanceTimeBy(PREVIEW_DEBOUNCE_MS - 10)
        p.type("every", null)
        advanceTimeBy(PREVIEW_DEBOUNCE_MS - 10)
        p.type("every day ", null)
        assertTrue(asked.isEmpty())
        assertFalse(canSet(p.state.value))

        advanceTimeBy(PREVIEW_DEBOUNCE_MS + 1)
        runCurrent()

        assertEquals(listOf(RecurrencePreviewBody("every day")), asked)
        assertEquals(PreviewState(text = "every day ", preview = PREVIEW), p.state.value)
        assertTrue(canSet(p.state.value))
    }

    @Test
    fun `sends the zone once one is chosen`() = runTest {
        val p = previewer()
        p.type("every day", "Asia/Tokyo")
        advanceTimeBy(PREVIEW_DEBOUNCE_MS + 1)
        assertEquals(listOf(RecurrencePreviewBody("every day", "Asia/Tokyo")), asked)
    }

    @Test
    fun `a rule the server cannot read shows its teaching error, and Set waits`() = runTest {
        val p = previewer { throw ApiException(400, "invalid_input", "could not understand \"blursday\" in \"every blursday\". $EXAMPLES") }
        p.type("every blursday", null)
        advanceTimeBy(PREVIEW_DEBOUNCE_MS + 1)

        assertEquals("Could not understand \"blursday\" in \"every blursday\".", p.state.value.problem?.headline)
        assertEquals(3, p.state.value.problem?.examples?.size)
        assertNull(p.state.value.preview)
        assertFalse(canSet(p.state.value))
    }

    @Test
    fun `a failure that is not about the rule says to check the connection`() = runTest {
        val p = previewer { throw java.io.IOException("reset") }
        p.type("every day", null)
        advanceTimeBy(PREVIEW_DEBOUNCE_MS + 1)
        assertEquals(Teaching(READ_FAILED, emptyList()), p.state.value.problem)
    }

    @Test
    fun `an answer to an older text never replaces a newer one`() = runTest {
        val old = CompletableDeferred<RecurrencePreview>()
        val p = previewer { body -> if (body.text == "every day") old.await() else PREVIEW.copy(sentence = "Every weekday") }
        p.type("every day", null)
        advanceTimeBy(PREVIEW_DEBOUNCE_MS + 1)
        p.type("every weekday", null)
        advanceTimeBy(PREVIEW_DEBOUNCE_MS + 1)
        old.complete(PREVIEW)
        runCurrent()
        assertEquals("Every weekday", p.state.value.preview?.sentence)
    }

    @Test
    fun `an empty field asks nothing and shows nothing`() = runTest {
        val p = previewer()
        p.type("every day", null)
        p.type("  ", null)
        advanceTimeBy(PREVIEW_DEBOUNCE_MS + 1)
        assertTrue(asked.isEmpty())
        assertEquals(PreviewState(text = "  "), p.state.value)
    }

    @Test
    fun `Set does not wait for the pause, it asks at once and answers what the server read`() = runTest {
        val p = previewer()
        p.type("every day", null)
        val settled = p.now()
        assertEquals(1, asked.size)
        assertEquals(PREVIEW, settled.preview)
        advanceTimeBy(PREVIEW_DEBOUNCE_MS + 1)
        assertEquals(1, asked.size)
    }
}
