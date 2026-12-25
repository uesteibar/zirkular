package com.uesteibar.zirkular.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZkToastStateTest {
    private val heard = mutableListOf<String>()
    private val toasts = ZkToastState()

    private fun offer(name: String) =
        toasts.show(name, actionLabel = "Undo", onAction = { heard += "$name undone" }, onGone = { heard += "$name gone" })

    @Test
    fun `a toast that goes without its action says so, once`() {
        offer("first")
        offer("second")
        assertEquals(listOf("first gone"), heard)
        toasts.dismiss()
        toasts.dismiss()
        assertEquals(listOf("first gone", "second gone"), heard)
    }

    @Test
    fun `a toast whose action was taken is not gone`() {
        offer("first")
        toasts.act()
        assertNull(toasts.current)
        toasts.act()
        toasts.show("next")
        assertEquals(listOf("first undone"), heard)
    }
}
