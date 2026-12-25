package com.uesteibar.zirkular.ui.components

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ZkToastStackTest {
    private fun stack(test: suspend TestScope.(ZkToastState) -> Unit) = runTest { test(ZkToastState(backgroundScope)) }

    private fun TestScope.after(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    /** What shows, oldest (the foot of the stack) first. */
    private fun ZkToastState.onScreen() = toasts.filter { it.phase == ZkToastPhase.Shown }.map { it.message }

    private fun ZkToastState.offer(message: String) = showUndo(message) {}

    private fun ZkToastState.id(message: String) = toasts.first { it.message == message }.id

    @Test
    fun `the Undo of a delete stays when an issue is created right after`() = stack { toasts ->
        toasts.offer("ACME-1 deleted")
        after(1_000)
        toasts.show("ACME-2 created")
        assertEquals(listOf("ACME-1 deleted", "ACME-2 created"), toasts.onScreen())
    }

    @Test
    fun `each message leaves on its own time`() = stack { toasts ->
        toasts.offer("one deleted")
        after(1_000)
        toasts.show("two created")
        after(2_600)
        assertEquals(listOf("one deleted"), toasts.onScreen())
        after(1_400)
        assertEquals(emptyList<String>(), toasts.onScreen())
    }

    @Test
    fun `two Undos never merge, even with equal words`() = stack { toasts ->
        toasts.offer("Epic archived")
        toasts.offer("Epic archived")
        assertEquals(2, toasts.toasts.size)
    }

    @Test
    fun `the oldest plain one goes first, and three with an action leave room for a plain fourth`() = stack { toasts ->
        toasts.show("a")
        toasts.offer("b")
        toasts.show("c")
        toasts.show("d")
        assertEquals(listOf("b", "c", "d"), toasts.onScreen())
        toasts.offer("e")
        toasts.offer("f")
        assertEquals(listOf("b", "e", "f"), toasts.onScreen())
        toasts.show("g")
        assertEquals(listOf("b", "e", "f", "g"), toasts.onScreen())
        toasts.offer("h")
        assertEquals(listOf("e", "f", "h"), toasts.onScreen())
    }

    @Test
    fun `the same words again renew a plain message, and the same key replaces one with an action`() = stack { toasts ->
        toasts.show("Link copied")
        after(2_000)
        toasts.show("Link copied")
        after(2_000)
        assertEquals(listOf("Link copied"), toasts.onScreen())
        toasts.show("Could not save", "Retry", {}, key = "title")
        toasts.show("Could not save", "Retry", {}, key = "title")
        toasts.show("Could not save", "Retry", {}, key = "description")
        assertEquals(listOf("Link copied", "Could not save", "Could not save"), toasts.onScreen())
    }

    @Test
    fun `nothing leaves while held, then each gets its full time again`() = stack { toasts ->
        toasts.offer("a")
        after(4_000)
        toasts.hold(ZkToastHold.Focus, true)
        toasts.show("b")
        after(60_000)
        assertEquals(listOf("a", "b"), toasts.onScreen())
        toasts.hold(ZkToastHold.Focus, false)
        after(2_599)
        assertEquals(listOf("a", "b"), toasts.onScreen())
        after(2_401)
        assertEquals(emptyList<String>(), toasts.onScreen())
    }

    @Test
    fun `one that goes under a finger keeps its place until the finger lifts`() = stack { toasts ->
        toasts.offer("a")
        toasts.offer("b")
        toasts.hold(ZkToastHold.Touch, true)
        toasts.dismiss(toasts.id("a"))
        after(1_000)
        assertEquals(listOf(ZkToastPhase.Gone, ZkToastPhase.Shown), toasts.toasts.map { it.phase })
        assertFalse(toasts.moving(toasts.id("b")))
        toasts.hold(ZkToastHold.Touch, false)
        assertTrue(toasts.moving(toasts.id("b")))
        after(TOAST_MOVE_MS)
        assertEquals(listOf("b"), toasts.toasts.map { it.message })
        assertFalse(toasts.moving(toasts.id("b")))
    }

    @Test
    fun `a change that failed takes its own message with it`() = stack { toasts ->
        toasts.offer("ACME-1 deleted")
        val withdraw = toasts.offer("ACME-2 deleted")
        toasts.show("This issue is claimed")
        withdraw()
        assertEquals(listOf("ACME-1 deleted", "This issue is claimed"), toasts.onScreen())
    }

    @Test
    fun `a message is said aloud the first time it shows only`() = stack { toasts ->
        toasts.offer("a")
        assertTrue(toasts.firstShowing(toasts.id("a")))
        assertFalse(toasts.firstShowing(toasts.id("a")))
    }
}
