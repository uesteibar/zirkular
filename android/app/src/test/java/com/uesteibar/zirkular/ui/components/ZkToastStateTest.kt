package com.uesteibar.zirkular.ui.components

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** `onGone`: said once when a message leaves for any reason but the press of its button. */
@OptIn(ExperimentalCoroutinesApi::class)
class ZkToastStateTest {
    private val heard = mutableListOf<String>()

    private fun stack(test: suspend TestScope.(ZkToastState) -> Unit) = runTest { test(ZkToastState(backgroundScope)) }

    private fun TestScope.after(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun ZkToastState.offer(name: String, key: String? = null) = show(
        name,
        actionLabel = "Undo",
        onAction = { heard += "$name undone" },
        key = key,
        onGone = { heard += "$name gone" },
    )

    private fun ZkToastState.id(message: String) = toasts.first { it.message == message }.id

    @Test
    fun `it is not gone while it is up, and is once its time is over`() = stack { toasts ->
        toasts.offer("a")
        after(4_999)
        assertEquals(emptyList<String>(), heard)
        after(10_000)
        assertEquals(listOf("a gone"), heard)
    }

    @Test
    fun `another message does not end it, making room for newer offers does`() = stack { toasts ->
        toasts.offer("a")
        toasts.show("Link copied")
        toasts.offer("b")
        toasts.offer("c")
        assertEquals(emptyList<String>(), heard)
        toasts.offer("d")
        assertEquals(listOf("a gone"), heard)
    }

    @Test
    fun `a newer one with the same key ends it, and keeps its own`() = stack { toasts ->
        toasts.offer("a", key = "draft")
        toasts.offer("b", key = "draft")
        assertEquals(listOf("a gone"), heard)
        toasts.press(toasts.id("b"))
        after(10_000)
        assertEquals(listOf("a gone", "b undone"), heard)
    }

    @Test
    fun `the same plain words again end the one before`() = stack { toasts ->
        toasts.show("Saved", onGone = { heard += "first gone" })
        toasts.show("Saved", onGone = { heard += "second gone" })
        assertEquals(listOf("first gone"), heard)
        after(10_000)
        assertEquals(listOf("first gone", "second gone"), heard)
    }

    @Test
    fun `a swipe or Dismiss ends it once`() = stack { toasts ->
        toasts.offer("a")
        val id = toasts.id("a")
        toasts.dismiss(id)
        toasts.dismiss(id)
        after(10_000)
        assertEquals(listOf("a gone"), heard)
    }

    @Test
    fun `taking it away by its key, as on leaving the workspace, ends it once`() = stack { toasts ->
        toasts.offer("a", key = "draft")
        toasts.dismissKey("draft")
        toasts.dismissKey("draft")
        after(10_000)
        assertEquals(listOf("a gone"), heard)
    }

    @Test
    fun `withdrawing it ends it once`() = stack { toasts ->
        val withdraw = toasts.offer("a")
        withdraw()
        withdraw()
        assertEquals(listOf("a gone"), heard)
    }

    @Test
    fun `one whose action was taken is never gone`() = stack { toasts ->
        val withdraw = toasts.offer("a")
        val id = toasts.id("a")
        toasts.press(id)
        toasts.press(id)
        withdraw()
        after(10_000)
        assertEquals(listOf("a undone"), heard)
    }

    @Test
    fun `a held stack keeps it`() = stack { toasts ->
        toasts.offer("a")
        toasts.hold(ZkToastHold.Touch, true)
        after(60_000)
        assertEquals(emptyList<String>(), heard)
        toasts.hold(ZkToastHold.Touch, false)
        after(5_000)
        assertEquals(listOf("a gone"), heard)
    }
}
