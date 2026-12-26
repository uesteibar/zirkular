package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.UNDO_WINDOW_MS
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.components.ZkToastHold
import com.uesteibar.zirkular.ui.components.ZkToastPhase
import com.uesteibar.zirkular.ui.components.ZkToastState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DecisionToastsTest {
    private var slept = 0L
    private var undone = 0

    private fun toasts(test: suspend TestScope.(ZkToastState) -> Unit) = runTest {
        test(ZkToastState(backgroundScope) { testScheduler.currentTime + slept })
    }

    private fun answer() = CompletableDeferred<WriteResult<AgentRequest>>()

    private fun TestScope.sent(
        state: ZkToastState,
        vararg answers: CompletableDeferred<WriteResult<AgentRequest>>,
        until: Long = UNDO_WINDOW_MS,
    ) {
        state.showSent("Sent to Tenex: Approved", until, answers.toList(), backgroundScope) { undone++ }
        runCurrent()
    }

    private fun ZkToastState.onScreen() = toasts.filter { it.phase == ZkToastPhase.Shown }

    @Test
    fun theUndoGoesWhenTheWindowFromTheAnswerCloses() = toasts { state ->
        advanceTimeBy(1_000)
        sent(state, answer(), until = UNDO_WINDOW_MS)
        advanceTimeBy(UNDO_WINDOW_MS - 1_001)
        runCurrent()
        assertEquals(1, state.onScreen().size)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(0, state.onScreen().size)
    }

    @Test
    fun aFingerDoesNotKeepTheUndoPastItsWindow() = toasts { state ->
        sent(state, answer())
        val id = state.toasts.single().id
        state.hold(ZkToastHold.Touch, true)
        advanceTimeBy(UNDO_WINDOW_MS + 1)
        runCurrent()
        assertEquals(0, state.onScreen().size)
        state.press(id)
        assertEquals(0, undone)
    }

    /** The timers stand still while the phone sleeps; the window does not. */
    @Test
    fun aPressAfterTheWindowDoesNothingWhenTheTimerIsLate() = toasts { state ->
        sent(state, answer())
        slept = UNDO_WINDOW_MS
        state.press(state.toasts.single().id)
        assertEquals(0, undone)
        assertEquals(0, state.onScreen().size)
    }

    @Test
    fun aPressInsideTheWindowTakesTheAnswerBack() = toasts { state ->
        sent(state, answer())
        advanceTimeBy(UNDO_WINDOW_MS - 1)
        state.press(state.toasts.single().id)
        assertEquals(1, undone)
    }

    @Test
    fun withTheWindowClosedItSaysWhatWentAndOffersNoUndo() = toasts { state ->
        advanceTimeBy(UNDO_WINDOW_MS)
        sent(state, answer(), until = UNDO_WINDOW_MS)
        assertEquals(listOf(null), state.onScreen().map { it.actionLabel })
    }

    @Test
    fun aRefusedAnswerTakesItsToastAway() = toasts { state ->
        val first = answer()
        val second = answer()
        sent(state, first, second)
        second.complete(WriteResult.Refused("Already answered"))
        runCurrent()
        assertEquals(0, state.onScreen().size)
    }

    @Test
    fun anAnswerRefusedAlreadySaysNothing() = toasts { state ->
        sent(state, answer().apply { complete(WriteResult.Refused("Offline")) })
        assertEquals(0, state.toasts.size)
    }

    @Test
    fun leavingTheWorkspaceTakesItsMentionsUndoAway() = toasts { state ->
        val mentions = MentionsToasts(state)
        state.show("Switched to Demo")
        mentions.offer("Archived") { undone++ }
        mentions.offer("Marked as unread") { undone++ }
        val ids = state.toasts.map { it.id }
        mentions.close()
        ids.drop(1).forEach(state::press)
        assertEquals(0, undone)
        assertEquals(listOf("Switched to Demo"), state.onScreen().map { it.message })
        // A mark that lands after the switch offers nothing.
        mentions.offer("Archived") { undone++ }
        assertEquals(listOf("Switched to Demo"), state.onScreen().map { it.message })
    }

    @Test
    fun theToastSaysWhoGotWhatInTheWebsWords() {
        assertEquals("Sent to Tenex: Approved", sentMessage("Tenex", "Approved"))
        val long = "a".repeat(48)
        assertEquals("Sent to Tenex: $long", sentMessage("Tenex", long))
        assertEquals("Sent to Tenex: ${"a".repeat(47)}…", sentMessage("Tenex", long + "b"))
        assertEquals("Sent to Tenex and Ada: 3 answers", sentMessage("Tenex and Ada", "3 answers"))
    }
}
