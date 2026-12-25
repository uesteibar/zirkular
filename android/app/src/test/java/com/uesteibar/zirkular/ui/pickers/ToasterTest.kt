package com.uesteibar.zirkular.ui.pickers

import com.uesteibar.zirkular.ui.components.ZkToastState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test

class ToasterTest {
    /** A screen keys what it remembers on it: Daily's open date sheet and picker close when it changes. */
    @Test
    fun `a redraw of the same toasts gives the same toaster`() {
        val toasts = ZkToastState(CoroutineScope(Dispatchers.Unconfined))
        assertEquals(toasts.asToaster(), toasts.asToaster())
    }
}
